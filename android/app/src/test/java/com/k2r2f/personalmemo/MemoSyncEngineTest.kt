package com.k2r2f.personalmemo

import com.k2r2f.personalmemo.data.local.MemoEntity
import com.k2r2f.personalmemo.data.local.SyncState
import com.k2r2f.personalmemo.data.local.UserEntity
import com.k2r2f.personalmemo.data.remote.BootstrapResponse
import com.k2r2f.personalmemo.data.remote.ListUsersResponse
import com.k2r2f.personalmemo.data.remote.MemoApi
import com.k2r2f.personalmemo.data.remote.RemoteMemo
import com.k2r2f.personalmemo.data.remote.RemoteUser
import com.k2r2f.personalmemo.data.remote.SyncBatchRequest
import com.k2r2f.personalmemo.data.remote.SyncBatchResponse
import com.k2r2f.personalmemo.data.remote.SyncOpResult
import com.k2r2f.personalmemo.data.sync.BranchNumberResolver
import com.k2r2f.personalmemo.data.sync.LocalSyncStore
import com.k2r2f.personalmemo.data.sync.MemoSyncEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 枝番競合管理・既存番号非上書き・スプシ原本取り込みを検証する結合ユニットテスト
 */
class MemoSyncEngineTest {

    private class FakeLocalStore : LocalSyncStore {
        val users = mutableMapOf<String, UserEntity>()
        val memos = mutableMapOf<String, MemoEntity>()

        override suspend fun getUser(userId: String): UserEntity? = users[userId]
        override suspend fun upsertUser(user: UserEntity) {
            users[user.userId] = user
        }

        override suspend fun getPendingMemos(): List<MemoEntity> =
            memos.values.filter { it.syncState != SyncState.SYNCED }.sortedBy { it.createdAt }

        override suspend fun getAllLocalMemos(): List<MemoEntity> = memos.values.toList()

        override suspend fun updateLocalMemo(memo: MemoEntity) {
            memos[memo.memoId] = memo
        }

        override suspend fun applySyncSnapshot(
            updatedLocalMemos: List<MemoEntity>,
            deletedIds: List<String>,
            remoteMemosToPull: List<MemoEntity>,
            allRemoteKeepIds: List<String>
        ) {
            deletedIds.forEach { memos.remove(it) }
            // UNIQUE(owner_id, user_memo_no) 制約をテスト内でも厳格に模擬検証
            fun safePut(entity: MemoEntity) {
                val duplicate = memos.values.firstOrNull {
                    it.memoId != entity.memoId &&
                        it.ownerId == entity.ownerId &&
                        it.userMemoNo == entity.userMemoNo
                }
                if (duplicate != null) {
                    throw IllegalStateException(
                        "UNIQUE(owner_id, user_memo_no) violation: (${entity.ownerId}, ${entity.userMemoNo}) collides with ${duplicate.memoId}"
                    )
                }
                memos[entity.memoId] = entity
            }
            updatedLocalMemos.forEach { safePut(it) }
            remoteMemosToPull.forEach { safePut(it) }
            val keepSet = allRemoteKeepIds.toSet()
            memos.entries.removeIf { it.value.syncState == SyncState.SYNCED && it.key !in keepSet }
        }
    }

    private class FakeGasServer : MemoApi {
        val users = mutableMapOf<String, RemoteUser>()
        val memos = mutableMapOf<String, RemoteMemo>()

        override suspend fun listUsers() = ListUsersResponse(ok = true, users = users.values.toList())

        override suspend fun registerUser(displayName: String, avatarColor: String) =
            BootstrapResponse(ok = false, error = "NOT_IMPLEMENTED")

        override suspend fun bootstrap(userId: String): BootstrapResponse {
            val user = users[userId] ?: return BootstrapResponse(ok = false, error = "USER_NOT_FOUND")
            val visible = memos.values.filter { !it.isPrivate || it.ownerId == userId }
            return BootstrapResponse(ok = true, user = user, memos = visible)
        }

        override suspend fun syncBatch(request: SyncBatchRequest): SyncBatchResponse {
            val user = users[request.userId] ?: return SyncBatchResponse(ok = false, error = "USER_NOT_FOUND")
            val results = mutableListOf<SyncOpResult>()

            for (op in request.operations) {
                if (op.op == "DELETE") {
                    memos.remove(op.memoId)
                    results.add(SyncOpResult(memoId = op.memoId, op = "DELETE", status = "DELETED"))
                    continue
                }
                val m = op.memo!!
                val existing = memos[m.memoId]
                if (existing != null) {
                    // 既存番号は絶対不変
                    val updated = existing.copy(
                        title = m.title,
                        content = m.content,
                        pinned = m.pinned,
                        archived = m.archived,
                        isPrivate = m.isPrivate,
                        revision = existing.revision + 1,
                        updatedAt = "2026-12-20T01:00:00Z"
                    )
                    memos[updated.memoId] = updated
                    results.add(
                        SyncOpResult(
                            memoId = updated.memoId,
                            op = op.op,
                            status = "UPDATED",
                            assignedUserMemoNo = updated.userMemoNo,
                            revision = updated.revision,
                            memo = updated
                        )
                    )
                } else {
                    val usedNos = memos.values
                        .filter { it.ownerId == request.userId }
                        .map { it.userMemoNo }
                        .toSet()
                    val assignedNo: String
                    val reassignedFrom: String
                    if (m.userMemoNo.isNotBlank() && !usedNos.contains(m.userMemoNo)) {
                        assignedNo = m.userMemoNo
                        reassignedFrom = ""
                    } else {
                        val base = m.userMemoNo.ifBlank { "1" }
                        assignedNo = BranchNumberResolver.allocateBranchNo(base, usedNos)
                        reassignedFrom = base
                    }
                    val created = RemoteMemo(
                        memoId = m.memoId,
                        ownerId = request.userId,
                        ownerName = user.displayName,
                        userMemoNo = assignedNo,
                        title = m.title,
                        content = m.content,
                        pinned = m.pinned,
                        archived = m.archived,
                        isPrivate = m.isPrivate,
                        revision = 1,
                        createdAt = m.createdAt.ifBlank { "2026-12-20T01:00:00Z" },
                        updatedAt = "2026-12-20T01:00:00Z"
                    )
                    memos[created.memoId] = created
                    results.add(
                        SyncOpResult(
                            memoId = created.memoId,
                            op = op.op,
                            status = "CREATED",
                            assignedUserMemoNo = assignedNo,
                            reassignedFrom = reassignedFrom,
                            revision = 1,
                            memo = created
                        )
                    )
                }
            }

            val visible = memos.values.filter { !it.isPrivate || it.ownerId == request.userId }
            return SyncBatchResponse(ok = true, results = results, user = user, memos = visible)
        }
    }

    @Test
    fun sync_whenNumber5Conflicts_preservesServer5AndSavesAndroidAs5_1AndPullsServer5() = runTest {
        val server = FakeGasServer()
        val local = FakeLocalStore()

        server.users["u_iwata"] = RemoteUser(userId = "u_iwata", displayName = "岩田")
        local.users["u_iwata"] = UserEntity(userId = "u_iwata", displayName = "岩田")

        // Google スプシ側に既に番号 5（原本メモA）が存在
        server.memos["memo_server_5"] = RemoteMemo(
            memoId = "memo_server_5",
            ownerId = "u_iwata",
            ownerName = "岩田",
            userMemoNo = "5",
            title = "スプシ原本メモ5",
            content = "PCで先に書いた原本",
            revision = 1,
            createdAt = "2026-12-20T00:00:00Z",
            updatedAt = "2026-12-20T00:00:00Z"
        )

        // Android オフライン側にも番号 5（未同期メモB）が存在
        local.memos["memo_android_5"] = MemoEntity(
            memoId = "memo_android_5",
            ownerId = "u_iwata",
            ownerName = "岩田",
            userMemoNo = "5",
            title = "オフラインメモ5",
            content = "圏外で書いた内容",
            createdAt = "2026-12-20T00:10:00Z",
            updatedAt = "2026-12-20T00:10:00Z",
            syncState = SyncState.PENDING_CREATE
        )

        val engine = MemoSyncEngine(api = server, store = local)
        val outcome = engine.sync("u_iwata")

        assertTrue(outcome.success)
        assertEquals(1, outcome.reassignments.size)
        assertEquals("5", outcome.reassignments.first().originalNo)
        assertEquals("5-1", outcome.reassignments.first().assignedBranchNo)

        // 1. スプシ側の原本 5 は絶対に上書きされていない
        val serverOriginal5 = server.memos["memo_server_5"]
        assertNotNull(serverOriginal5)
        assertEquals("5", serverOriginal5!!.userMemoNo)
        assertEquals("スプシ原本メモ5", serverOriginal5.title)
        assertEquals("PCで先に書いた原本", serverOriginal5.content)

        // 2. Android の未同期メモは 5-1 に変更され、本文末尾に元番号 5 が記録されてスプシへ保存された
        val serverBranch = server.memos["memo_android_5"]
        assertNotNull(serverBranch)
        assertEquals("5-1", serverBranch!!.userMemoNo)
        assertEquals("圏外で書いた内容\n※競合元番号: 5", serverBranch.content)

        // 3. スプシ側の原本 5 も Android ローカルDBへ取り込まれ、両方揃っている
        assertEquals(2, local.memos.size)
        val localPulled5 = local.memos["memo_server_5"]
        assertNotNull(localPulled5)
        assertEquals("5", localPulled5!!.userMemoNo)
        assertEquals("スプシ原本メモ5", localPulled5.title)
        assertEquals(SyncState.SYNCED, localPulled5.syncState)

        val localUpdatedBranch = local.memos["memo_android_5"]
        assertNotNull(localUpdatedBranch)
        assertEquals("5-1", localUpdatedBranch!!.userMemoNo)
        assertEquals("圏外で書いた内容\n※競合元番号: 5", localUpdatedBranch.content)
        assertEquals(SyncState.SYNCED, localUpdatedBranch.syncState)
    }

    @Test
    fun sync_when5And5_1AlreadyExist_assigns5_2AndPullsBothOriginals() = runTest {
        val server = FakeGasServer()
        val local = FakeLocalStore()
        server.users["u_iwata"] = RemoteUser(userId = "u_iwata", displayName = "岩田")
        local.users["u_iwata"] = UserEntity(userId = "u_iwata", displayName = "岩田")

        server.memos["m5"] = RemoteMemo(memoId = "m5", ownerId = "u_iwata", ownerName = "岩田", userMemoNo = "5", title = "原本5")
        server.memos["m5_1"] = RemoteMemo(memoId = "m5_1", ownerId = "u_iwata", ownerName = "岩田", userMemoNo = "5-1", title = "既存枝番5-1")

        local.memos["m_off"] = MemoEntity(
            memoId = "m_off",
            ownerId = "u_iwata",
            ownerName = "岩田",
            userMemoNo = "5",
            title = "さらにオフライン作成",
            content = "本文",
            createdAt = "2026-12-20T00:10:00Z",
            updatedAt = "2026-12-20T00:10:00Z",
            syncState = SyncState.PENDING_CREATE
        )

        val outcome = MemoSyncEngine(api = server, store = local).sync("u_iwata")
        assertTrue(outcome.success)
        assertEquals("5-2", local.memos["m_off"]?.userMemoNo)
        assertEquals("本文\n※競合元番号: 5", local.memos["m_off"]?.content)
        assertEquals("5", local.memos["m5"]?.userMemoNo)
        assertEquals("5-1", local.memos["m5_1"]?.userMemoNo)
        assertEquals(3, local.memos.size)
    }

    @Test
    fun sync_whenNoConflict_keepsOriginalNumberWithoutNote() = runTest {
        val server = FakeGasServer()
        val local = FakeLocalStore()
        server.users["u_iwata"] = RemoteUser(userId = "u_iwata", displayName = "岩田")
        local.users["u_iwata"] = UserEntity(userId = "u_iwata", displayName = "岩田")

        server.memos["m5"] = RemoteMemo(memoId = "m5", ownerId = "u_iwata", ownerName = "岩田", userMemoNo = "5", title = "既存5")
        local.memos["m6"] = MemoEntity(
            memoId = "m6",
            ownerId = "u_iwata",
            ownerName = "岩田",
            userMemoNo = "6",
            title = "新規6",
            content = "通常メモ",
            createdAt = "2026-12-20T00:10:00Z",
            updatedAt = "2026-12-20T00:10:00Z",
            syncState = SyncState.PENDING_CREATE
        )

        val outcome = MemoSyncEngine(api = server, store = local).sync("u_iwata")
        assertTrue(outcome.success)
        assertTrue(outcome.reassignments.isEmpty())
        assertEquals("6", server.memos["m6"]?.userMemoNo)
        assertFalse(server.memos["m6"]!!.content.contains("競合元番号"))
        assertEquals(2, local.memos.size)
    }

    @Test
    fun sync_whenSameMemoIdEditedConcurrently_keepsServer5AndSavesLocalEditAsBranch5_1() = runTest {
        val server = FakeGasServer()
        val local = FakeLocalStore()
        server.users["u_iwata"] = RemoteUser(userId = "u_iwata", displayName = "岩田")
        local.users["u_iwata"] = UserEntity(userId = "u_iwata", displayName = "岩田")

        // サーバー側は既に revision=2 へ更新済み
        server.memos["m5"] = RemoteMemo(
            memoId = "m5",
            ownerId = "u_iwata",
            ownerName = "岩田",
            userMemoNo = "5",
            title = "メモ5",
            content = "Web側の最新追記",
            revision = 2
        )

        // Android 側は古い revision=1 を元にオフライン編集していた
        local.memos["m5"] = MemoEntity(
            memoId = "m5",
            ownerId = "u_iwata",
            ownerName = "岩田",
            userMemoNo = "5",
            title = "メモ5",
            content = "Androidオフライン追記",
            revision = 1,
            baseRevision = 1,
            createdAt = "2026-12-20T00:00:00Z",
            updatedAt = "2026-12-20T00:20:00Z",
            syncState = SyncState.PENDING_UPDATE
        )

        val engine = MemoSyncEngine(api = server, store = local, idGenerator = { "memo_copy_5_1" })
        val outcome = engine.sync("u_iwata")

        assertTrue(outcome.success)
        // 原本 5 は Web 最新を維持
        assertEquals("Web側の最新追記", server.memos["m5"]?.content)
        assertEquals("Web側の最新追記", local.memos["m5"]?.content)
        // Android 編集分は枝番 5-1 で安全に退避保存
        assertEquals("5-1", server.memos["memo_copy_5_1"]?.userMemoNo)
        assertEquals("Androidオフライン追記\n※競合元番号: 5", local.memos["memo_copy_5_1"]?.content)
    }
}
