package com.k2r2f.personalmemo.data.sync

import com.k2r2f.personalmemo.data.local.AppDatabase
import com.k2r2f.personalmemo.data.local.MemoEntity
import com.k2r2f.personalmemo.data.local.SyncState
import com.k2r2f.personalmemo.data.local.UserEntity
import com.k2r2f.personalmemo.data.remote.LastMemoPayload
import com.k2r2f.personalmemo.data.remote.MemoApi
import com.k2r2f.personalmemo.data.remote.RemoteMemo
import com.k2r2f.personalmemo.data.remote.SyncBatchRequest
import com.k2r2f.personalmemo.data.remote.SyncOperation
import com.k2r2f.personalmemo.data.remote.SyncOperationMemo
import java.time.Instant

/**
 * 同期エンジンが使うローカルストレージ抽象（Room実装とJVMユニットテスト用インメモリ実装で共用）
 */
interface LocalSyncStore {
    suspend fun getUser(userId: String): UserEntity?
    suspend fun upsertUser(user: UserEntity)
    suspend fun getPendingMemos(): List<MemoEntity>
    suspend fun getAllLocalMemos(): List<MemoEntity>
    suspend fun updateLocalMemo(memo: MemoEntity)
    suspend fun applySyncSnapshot(
        updatedLocalMemos: List<MemoEntity>,
        deletedIds: List<String>,
        remoteMemosToPull: List<MemoEntity>,
        allRemoteKeepIds: List<String>
    )
}

class RoomLocalSyncStore(private val db: AppDatabase) : LocalSyncStore {
    override suspend fun getUser(userId: String): UserEntity? = db.userDao().getById(userId)
    override suspend fun upsertUser(user: UserEntity) = db.userDao().upsert(user)
    override suspend fun getPendingMemos(): List<MemoEntity> = db.memoDao().getPendingOperations()
    override suspend fun getAllLocalMemos(): List<MemoEntity> = db.memoDao().getAllSnapshot()
    override suspend fun updateLocalMemo(memo: MemoEntity) = db.memoDao().upsert(memo)

    override suspend fun applySyncSnapshot(
        updatedLocalMemos: List<MemoEntity>,
        deletedIds: List<String>,
        remoteMemosToPull: List<MemoEntity>,
        allRemoteKeepIds: List<String>
    ) {
        db.memoDao().applySyncSnapshot(
            updatedLocalMemos = updatedLocalMemos,
            deletedIds = deletedIds,
            remoteMemosToPull = remoteMemosToPull,
            allRemoteKeepIds = allRemoteKeepIds
        )
    }
}

data class NumberReassignment(
    val memoId: String,
    val originalNo: String,
    val assignedBranchNo: String
)

data class SyncOutcome(
    val success: Boolean,
    val message: String,
    val pushedCount: Int = 0,
    val pulledCount: Int = 0,
    val reassignments: List<NumberReassignment> = emptyList(),
    val syncedLastMemoId: String = ""
)

/**
 * 枝番競合管理付き 同期エンジン
 *
 * 【同期フロー】
 * 1. Googleスプシを読む（bootstrap）→ 既存メモ一覧と使用済み番号を把握
 * 2. アプリ側の未同期メモと番号の競合をチェック
 *    - 競合なし：そのままの番号で送信
 *    - 競合あり：既存番号は絶対上書きせず、空き枝番（5 -> 5-1, 5-2...）を決定し、
 *      本文末尾に「※競合元番号: 5」を追記、アプリ側の番号も先に枝番へ更新（5の席を空ける）
 * 3. スプシへ一括保存（syncBatch）
 * 4. スプシ側の原本（例: 5）を含む最新全メモを Android ローカルDBへ取り込む（Pull）
 */
class MemoSyncEngine(
    private val api: MemoApi,
    private val store: LocalSyncStore,
    private val idGenerator: () -> String = { BranchNumberResolver.generateMemoId() }
) {

    suspend fun sync(userId: String): SyncOutcome {
        if (userId.isBlank()) {
            return SyncOutcome(success = false, message = "ユーザーが選択されていません")
        }

        // ---- Step 1: Google スプシを読む（現在の既存メモ・番号台帳を取得） ----
        val initialBootstrap = api.bootstrap(userId)
        if (!initialBootstrap.ok) {
            return SyncOutcome(
                success = false,
                message = "スプシ読み込みエラー: ${initialBootstrap.error ?: "不明なエラー"}"
            )
        }

        val remoteById = initialBootstrap.memos.associateBy { it.memoId }
        val usedNosByOwner = mutableMapOf<String, MutableSet<String>>()
        initialBootstrap.memos.forEach { rm ->
            if (rm.userMemoNo.isNotBlank()) {
                usedNosByOwner.getOrPut(rm.ownerId) { mutableSetOf() }.add(rm.userMemoNo)
            }
        }

        val pendingMemos = store.getPendingMemos()
        val operations = mutableListOf<SyncOperation>()
        val reassignments = mutableListOf<NumberReassignment>()
        val preMovedLocals = mutableListOf<MemoEntity>()
        val deletedIds = mutableListOf<String>()

        // ---- Step 2: アプリ側の未同期メモと番号競合・同時編集競合をチェック ----
        for (local in pendingMemos) {
            when (local.syncState) {
                SyncState.PENDING_DELETE -> {
                    operations.add(SyncOperation(op = "DELETE", memoId = local.memoId))
                    deletedIds.add(local.memoId)
                }

                SyncState.PENDING_CREATE -> {
                    // 通信切断後の再送対策：同じ memo_id が既にスプシにあれば二重登録しない
                    if (remoteById.containsKey(local.memoId)) {
                        continue
                    }

                    val ownerUsed = usedNosByOwner.getOrPut(local.ownerId) { mutableSetOf() }
                    val desiredNo = local.userMemoNo.trim()
                    val resolvedMemo = if (desiredNo.isNotBlank() && !ownerUsed.contains(desiredNo)) {
                        // 競合なし：そのままの番号で保存
                        ownerUsed.add(desiredNo)
                        local
                    } else {
                        // 競合あり：既存番号（例: 5）は絶対上書きせず枝番（例: 5-1）へ退避
                        val originNo = desiredNo.ifBlank { "1" }
                        val branchNo = BranchNumberResolver.allocateBranchNo(originNo, ownerUsed)
                        ownerUsed.add(branchNo)

                        val notedContent = BranchNumberResolver.appendConflictOriginNote(
                            local.content,
                            originNo
                        )
                        reassignments.add(
                            NumberReassignment(
                                memoId = local.memoId,
                                originalNo = originNo,
                                assignedBranchNo = branchNo
                            )
                        )
                        local.copy(
                            userMemoNo = branchNo,
                            content = notedContent
                        )
                    }

                    // アプリ側の番号も先に枝番へ更新（元の 5 の席を空ける）
                    if (resolvedMemo.userMemoNo != local.userMemoNo || resolvedMemo.content != local.content) {
                        store.updateLocalMemo(resolvedMemo)
                        preMovedLocals.add(resolvedMemo)
                    }

                    operations.add(
                        SyncOperation(
                            op = "CREATE",
                            memoId = resolvedMemo.memoId,
                            memo = resolvedMemo.toSyncOperationMemo()
                        )
                    )
                }

                SyncState.PENDING_UPDATE -> {
                    val serverMemo = remoteById[local.memoId]
                    if (serverMemo == null) {
                        // サーバー側で見つからない場合は新規として安全に再登録（既存番号と被れば枝番）
                        val ownerUsed = usedNosByOwner.getOrPut(local.ownerId) { mutableSetOf() }
                        val targetNo = if (!ownerUsed.contains(local.userMemoNo)) {
                            ownerUsed.add(local.userMemoNo)
                            local.userMemoNo
                        } else {
                            val branchNo = BranchNumberResolver.allocateBranchNo(local.userMemoNo, ownerUsed)
                            ownerUsed.add(branchNo)
                            reassignments.add(NumberReassignment(local.memoId, local.userMemoNo, branchNo))
                            branchNo
                        }
                        val adjusted = if (targetNo != local.userMemoNo) {
                            local.copy(
                                userMemoNo = targetNo,
                                content = BranchNumberResolver.appendConflictOriginNote(local.content, local.userMemoNo)
                            )
                        } else {
                            local
                        }
                        operations.add(
                            SyncOperation(
                                op = "CREATE",
                                memoId = adjusted.memoId,
                                memo = adjusted.toSyncOperationMemo()
                            )
                        )
                    } else if (
                        local.baseRevision > 0 &&
                        serverMemo.revision != local.baseRevision &&
                        !isSameContent(local, serverMemo)
                    ) {
                        // 同じ memo_id を別端末と同時編集：原本番号（例: 5）はスプシ最新版を維持し、
                        // アプリ側編集分を新しい memo_id + 枝番（5-1）+ 元番号追記で新規保存
                        val ownerUsed = usedNosByOwner.getOrPut(local.ownerId) { mutableSetOf() }
                        val originNo = serverMemo.userMemoNo.ifBlank { local.userMemoNo }
                        val branchNo = BranchNumberResolver.allocateBranchNo(originNo, ownerUsed)
                        ownerUsed.add(branchNo)

                        val copyId = idGenerator()
                        val copyMemo = local.copy(
                            memoId = copyId,
                            userMemoNo = branchNo,
                            content = BranchNumberResolver.appendConflictOriginNote(local.content, originNo),
                            revision = 0,
                            baseRevision = 0,
                            syncState = SyncState.PENDING_CREATE
                        )
                        reassignments.add(
                            NumberReassignment(
                                memoId = copyId,
                                originalNo = originNo,
                                assignedBranchNo = branchNo
                            )
                        )
                        operations.add(
                            SyncOperation(
                                op = "CREATE",
                                memoId = copyMemo.memoId,
                                memo = copyMemo.toSyncOperationMemo()
                            )
                        )
                    } else {
                        operations.add(
                            SyncOperation(
                                op = "UPDATE",
                                memoId = local.memoId,
                                memo = local.toSyncOperationMemo()
                            )
                        )
                    }
                }
            }
        }

        val localUser = store.getUser(userId)
        val lastMemoPayload = if (localUser != null && localUser.lastMemoDirty && localUser.lastMemoId.isNotBlank()) {
            LastMemoPayload(
                lastMemoId = localUser.lastMemoId,
                lastOpenedAt = localUser.lastOpenedAt
            )
        } else {
            null
        }

        // ---- Step 3: 変更があればスプシへ一括保存（syncBatch） ----
        val finalRemoteMemos: List<RemoteMemo>
        val finalRemoteUser = if (operations.isNotEmpty() || lastMemoPayload != null) {
            val batchResp = api.syncBatch(
                SyncBatchRequest(
                    userId = userId,
                    operations = operations,
                    lastMemo = lastMemoPayload
                )
            )
            if (!batchResp.ok) {
                return SyncOutcome(
                    success = false,
                    message = "スプシ保存エラー: ${batchResp.error ?: "不明なエラー"}"
                )
            }
            // 万一 Step 1〜3 の間にサーバー側で追加の枝番退避が起きた場合も反映
            batchResp.results.forEach { res ->
                if (res.reassignedFrom.isNotBlank() && res.assignedUserMemoNo.isNotBlank()) {
                    val alreadyRecorded = reassignments.any { it.memoId == res.memoId }
                    if (!alreadyRecorded) {
                        reassignments.add(
                            NumberReassignment(
                                memoId = res.memoId,
                                originalNo = res.reassignedFrom,
                                assignedBranchNo = res.assignedUserMemoNo
                            )
                        )
                    }
                }
            }
            finalRemoteMemos = batchResp.memos
            batchResp.user
        } else {
            finalRemoteMemos = initialBootstrap.memos
            initialBootstrap.user
        }

        // ---- Step 4: スプシ原本（例: 5）を含む最新全メモを Android DB へ原子取り込み ----
        val remoteEntities = finalRemoteMemos.map { it.toSyncedEntity() }
        val keepIds = remoteEntities.map { it.memoId }

        // 先に退避・更新済みのメモを確定させ、続いてスプシ原本（例: 5）を含め全件反映
        val prioritizedUpdated = remoteEntities.filter { rm ->
            preMovedLocals.any { it.memoId == rm.memoId } ||
                operations.any { it.memoId == rm.memoId }
        }
        val prioritizedIds = prioritizedUpdated.map { it.memoId }.toSet()
        val remainingPulls = remoteEntities.filterNot { it.memoId in prioritizedIds }

        store.applySyncSnapshot(
            updatedLocalMemos = prioritizedUpdated,
            deletedIds = deletedIds,
            remoteMemosToPull = remainingPulls,
            allRemoteKeepIds = keepIds
        )

        // ---- Step 5: ユーザー情報＆最後に開いたメモの同期 ----
        val syncedLastMemoId = resolveSyncedLastMemoId(localUser, finalRemoteUser)
        if (finalRemoteUser != null) {
            val mergedOpenedAt = pickNewerTimestamp(
                localUser?.lastOpenedAt.orEmpty(),
                finalRemoteUser.lastOpenedAt
            )
            store.upsertUser(
                UserEntity(
                    userId = finalRemoteUser.userId,
                    displayName = finalRemoteUser.displayName,
                    avatarColor = finalRemoteUser.avatarColor,
                    lastMemoId = syncedLastMemoId,
                    lastOpenedAt = mergedOpenedAt,
                    lastMemoDirty = false
                )
            )
        }

        val summaryMsg = when {
            reassignments.isNotEmpty() -> {
                val detail = reassignments.joinToString(", ") { "#${it.originalNo}→#${it.assignedBranchNo}" }
                "同期完了（番号競合を枝番保存: $detail / スプシ原本も取得済）"
            }
            operations.isNotEmpty() -> "同期完了（${operations.size}件を反映・全${remoteEntities.size}件同期済）"
            else -> "同期完了（最新 ${remoteEntities.size}件）"
        }

        return SyncOutcome(
            success = true,
            message = summaryMsg,
            pushedCount = operations.size,
            pulledCount = remoteEntities.size,
            reassignments = reassignments,
            syncedLastMemoId = syncedLastMemoId
        )
    }

    private fun isSameContent(local: MemoEntity, remote: RemoteMemo): Boolean {
        return local.title == remote.title &&
            local.content == remote.content &&
            local.pinned == remote.pinned &&
            local.archived == remote.archived &&
            local.isPrivate == remote.isPrivate
    }

    private fun resolveSyncedLastMemoId(
        localUser: UserEntity?,
        remoteUser: com.k2r2f.personalmemo.data.remote.RemoteUser?
    ): String {
        if (remoteUser == null) return localUser?.lastMemoId.orEmpty()
        if (localUser == null) return remoteUser.lastMemoId
        val localTime = parseIsoMillis(localUser.lastOpenedAt)
        val remoteTime = parseIsoMillis(remoteUser.lastOpenedAt)
        return if (remoteTime >= localTime && remoteUser.lastMemoId.isNotBlank()) {
            remoteUser.lastMemoId
        } else {
            localUser.lastMemoId.ifBlank { remoteUser.lastMemoId }
        }
    }

    private fun pickNewerTimestamp(a: String, b: String): String {
        return if (parseIsoMillis(b) >= parseIsoMillis(a)) b.ifBlank { a } else a
    }

    private fun parseIsoMillis(iso: String): Long {
        return try {
            if (iso.isBlank()) 0L else Instant.parse(iso).toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }

    private fun MemoEntity.toSyncOperationMemo(): SyncOperationMemo = SyncOperationMemo(
        memoId = memoId,
        userMemoNo = userMemoNo,
        title = title,
        content = content,
        pinned = pinned,
        archived = archived,
        isPrivate = isPrivate,
        baseRevision = baseRevision,
        baseUpdatedAt = updatedAt,
        createdAt = createdAt,
        force = false
    )

    private fun RemoteMemo.toSyncedEntity(): MemoEntity = MemoEntity(
        memoId = memoId,
        ownerId = ownerId,
        ownerName = ownerName,
        userMemoNo = userMemoNo.ifBlank { "1" },
        title = title,
        content = content,
        pinned = pinned,
        archived = archived,
        isPrivate = isPrivate,
        revision = revision.coerceAtLeast(1),
        baseRevision = revision.coerceAtLeast(1),
        createdAt = createdAt,
        updatedAt = updatedAt,
        syncState = SyncState.SYNCED
    )
}
