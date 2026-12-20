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
import kotlinx.coroutines.sync.Mutex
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
    val syncedLastMemoId: String = "",
    val skippedBusy: Boolean = false,
    val skippedEditing: Boolean = false
)

/**
 * 枝番競合管理付き 同期エンジン（Mutex排他制御＋編集中ブロック＋追い打ち編集・削除保護）
 */
class MemoSyncEngine(
    private val api: MemoApi,
    private val store: LocalSyncStore,
    private val isEditingProvider: () -> Boolean = { false },
    private val idGenerator: () -> String = { BranchNumberResolver.generateMemoId() }
) {
    private val syncMutex = Mutex()

    suspend fun sync(
        userId: String,
        waitIfBusy: Boolean = false,
        isManual: Boolean = false
    ): SyncOutcome {
        if (userId.isBlank()) {
            return SyncOutcome(success = false, message = "ユーザーが選択されていません")
        }

        // エディタ編集中は自動同期（WorkManager 含む）を完全ブロック（手動同期のみ許可）
        if (!isManual && isEditingProvider()) {
            return SyncOutcome(
                success = true,
                message = "編集中のため自動同期をスキップしました",
                skippedEditing = true
            )
        }

        val acquired = if (waitIfBusy) {
            syncMutex.lock()
            true
        } else {
            syncMutex.tryLock()
        }
        if (!acquired) {
            return SyncOutcome(
                success = true,
                message = "別の同期処理を実行中です",
                skippedBusy = true
            )
        }

        return try {
            if (!isManual && isEditingProvider()) {
                SyncOutcome(
                    success = true,
                    message = "編集中のため自動同期をスキップしました",
                    skippedEditing = true
                )
            } else {
                syncLocked(userId)
            }
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun syncLocked(userId: String): SyncOutcome {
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
        // 送信開始時点の updatedAt を記録（同期通信中の追い打ち編集を検知するため）
        val sentSnapshotUpdatedAt = pendingMemos.associate { it.memoId to it.updatedAt }

        val operations = mutableListOf<SyncOperation>()
        val reassignments = mutableListOf<NumberReassignment>()
        val preMovedLocals = mutableListOf<MemoEntity>()
        val localOnlyRemovals = mutableSetOf<String>()

        // ---- Step 2: アプリ側の未同期メモと番号競合・同時編集競合をチェック ----
        for (local in pendingMemos) {
            when (local.syncState) {
                SyncState.PENDING_DELETE -> {
                    operations.add(SyncOperation(op = "DELETE", memoId = local.memoId))
                }

                SyncState.PENDING_CREATE -> {
                    // 通信切断後の再送対策：同じ memo_id が既にスプシにあれば二重登録しない
                    if (remoteById.containsKey(local.memoId)) {
                        continue
                    }

                    val ownerUsed = usedNosByOwner.getOrPut(local.ownerId) { mutableSetOf() }
                    val desiredNo = local.userMemoNo.trim()
                    val resolvedMemo = if (desiredNo.isNotBlank() && !ownerUsed.contains(desiredNo)) {
                        ownerUsed.add(desiredNo)
                        local
                    } else {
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
                        // Web等ですでに完全削除されているメモがローカルでもゴミ箱だった場合は再作成せずローカル消去
                        if (local.archived) {
                            localOnlyRemovals.add(local.memoId)
                            continue
                        }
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
        val confirmedDeletedIds = mutableSetOf<String>()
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
            batchResp.results.forEach { res ->
                if (res.op == "DELETE" && res.status == "DELETED") {
                    confirmedDeletedIds.add(res.memoId)
                }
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

        // ---- Step 4: 同期中の削除・追い打ち編集を保護しつつ、スプシ原本を含む最新全メモを取り込む ----
        val currentLocalsById = store.getAllLocalMemos().associateBy { it.memoId }

        val mergedEntities = finalRemoteMemos
            .filterNot { it.memoId in confirmedDeletedIds }
            .map { remote ->
                val remoteEntity = remote.toSyncedEntity()
                val liveLocal = currentLocalsById[remote.memoId]
                val sentAt = sentSnapshotUpdatedAt[remote.memoId]

                // 最優先ガード: ローカルで完全削除待ち（PENDING_DELETE）のメモは絶対に復活させない
                if (liveLocal != null && liveLocal.syncState == SyncState.PENDING_DELETE) {
                    return@map liveLocal
                }

                // ケースA: 送信したメモが、通信中にローカルでさらに追い打ち編集（またはゴミ箱移動）された
                val editedDuringFlight = liveLocal != null &&
                    sentAt != null &&
                    liveLocal.updatedAt != sentAt

                // ケースB: 今回の送信対象外だったメモが、通信中にローカルで編集開始された
                val newlyDirtiedDuringFlight = liveLocal != null &&
                    sentAt == null &&
                    liveLocal.syncState != SyncState.SYNCED

                when {
                    editedDuringFlight && liveLocal != null -> {
                        // ローカルの新しい文字・ゴミ箱状態を絶対に消さず、サーバー確定済みの revision と userMemoNo だけ引き継ぐ
                        liveLocal.copy(
                            userMemoNo = remoteEntity.userMemoNo,
                            revision = remoteEntity.revision,
                            baseRevision = remoteEntity.revision,
                            syncState = SyncState.PENDING_UPDATE
                        )
                    }
                    newlyDirtiedDuringFlight && liveLocal != null -> {
                        liveLocal
                    }
                    else -> remoteEntity
                }
            }

        val keepIds = mergedEntities.map { it.memoId }

        // 先に退避・更新済みのメモを確定させ、続いてスプシ原本（例: 5）を含め全件反映
        val prioritizedUpdated = mergedEntities.filter { rm ->
            preMovedLocals.any { it.memoId == rm.memoId } ||
                operations.any { it.memoId == rm.memoId }
        }
        val prioritizedIds = prioritizedUpdated.map { it.memoId }.toSet()
        val remainingPulls = mergedEntities.filterNot { it.memoId in prioritizedIds }

        store.applySyncSnapshot(
            updatedLocalMemos = prioritizedUpdated,
            deletedIds = (confirmedDeletedIds + localOnlyRemovals).toList(),
            remoteMemosToPull = remainingPulls,
            allRemoteKeepIds = keepIds
        )

        // ---- Step 5: ユーザー情報＆最後に開いたメモの同期 ----
        val latestLocalUser = store.getUser(userId)
        val syncedLastMemoId = resolveSyncedLastMemoId(latestLocalUser, finalRemoteUser)
        if (finalRemoteUser != null) {
            val userChangedDuringFlight = latestLocalUser != null &&
                localUser != null &&
                latestLocalUser.lastOpenedAt != localUser.lastOpenedAt
            val mergedOpenedAt = pickNewerTimestamp(
                latestLocalUser?.lastOpenedAt.orEmpty(),
                finalRemoteUser.lastOpenedAt
            )
            store.upsertUser(
                UserEntity(
                    userId = finalRemoteUser.userId,
                    displayName = finalRemoteUser.displayName,
                    avatarColor = finalRemoteUser.avatarColor,
                    lastMemoId = syncedLastMemoId,
                    lastOpenedAt = mergedOpenedAt,
                    lastMemoDirty = userChangedDuringFlight
                )
            )
        }

        val summaryMsg = when {
            reassignments.isNotEmpty() -> {
                val detail = reassignments.joinToString(", ") { "#${it.originalNo}→#${it.assignedBranchNo}" }
                "同期完了（番号競合を枝番保存: $detail / スプシ原本も取得済）"
            }
            operations.isNotEmpty() -> "同期完了（${operations.size}件を反映・全${mergedEntities.size}件同期済）"
            else -> "同期完了（最新 ${mergedEntities.size}件）"
        }

        return SyncOutcome(
            success = true,
            message = summaryMsg,
            pushedCount = operations.size,
            pulledCount = mergedEntities.size,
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
