package com.k2r2f.personalmemo.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoDao {

    @Query(
        """
        SELECT * FROM memos
        WHERE sync_state != 'PENDING_DELETE'
        ORDER BY pinned DESC, updated_at DESC
        """
    )
    fun observeAllVisible(): Flow<List<MemoEntity>>

    @Query("SELECT * FROM memos")
    suspend fun getAllSnapshot(): List<MemoEntity>

    @Query("SELECT * FROM memos WHERE memo_id = :memoId LIMIT 1")
    suspend fun getById(memoId: String): MemoEntity?

    @Query("SELECT * FROM memos WHERE owner_id = :ownerId")
    suspend fun getByOwner(ownerId: String): List<MemoEntity>

    @Query("SELECT * FROM memos WHERE sync_state != 'SYNCED' ORDER BY created_at ASC")
    suspend fun getPendingOperations(): List<MemoEntity>

    @Query("SELECT COUNT(*) FROM memos WHERE sync_state != 'SYNCED'")
    fun observePendingCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memo: MemoEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(memos: List<MemoEntity>)

    @Query("DELETE FROM memos WHERE memo_id = :memoId")
    suspend fun deleteById(memoId: String)

    @Query("DELETE FROM memos WHERE memo_id NOT IN (:keepIds) AND sync_state = 'SYNCED'")
    suspend fun deleteSyncedNotIn(keepIds: List<String>)

    @Query("DELETE FROM memos WHERE sync_state = 'SYNCED'")
    suspend fun deleteAllSynced()

    /**
     * 同期結果の原子的反映（順序が極めて重要）：
     * 1. 先にサーバーから完全削除された SYNCED 行と今回削除確定した行を消去（旧番号の席を空ける）
     * 2. 退避・更新済みメモ（例: 5 -> 5-1）を反映
     * 3. サーバー原本（例: 5）を含む最新メモを取り込む
     */
    @Transaction
    suspend fun applySyncSnapshot(
        updatedLocalMemos: List<MemoEntity>,
        deletedIds: List<String>,
        remoteMemosToPull: List<MemoEntity>,
        allRemoteKeepIds: List<String>
    ) {
        deletedIds.forEach { deleteById(it) }
        if (allRemoteKeepIds.isEmpty()) {
            deleteAllSynced()
        } else {
            deleteSyncedNotIn(allRemoteKeepIds)
        }
        updatedLocalMemos.forEach { upsert(it) }
        remoteMemosToPull.forEach { upsert(it) }
    }
}
