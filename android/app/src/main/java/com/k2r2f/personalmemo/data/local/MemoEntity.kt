package com.k2r2f.personalmemo.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object SyncState {
    const val SYNCED = "SYNCED"
    const val PENDING_CREATE = "PENDING_CREATE"
    const val PENDING_UPDATE = "PENDING_UPDATE"
    const val PENDING_DELETE = "PENDING_DELETE"
}

@Entity(
    tableName = "memos",
    indices = [
        Index(value = ["owner_id", "user_memo_no"], unique = true)
    ]
)
data class MemoEntity(
    @PrimaryKey
    @ColumnInfo(name = "memo_id")
    val memoId: String,

    @ColumnInfo(name = "owner_id")
    val ownerId: String,

    @ColumnInfo(name = "owner_name")
    val ownerName: String = "",

    /**
     * ユーザー別メモ番号（例: "1", "5", "5-1"）。
     * スプシと統一した文字列管理。UNIQUE(owner_id, user_memo_no) で重複を物理防止。
     */
    @ColumnInfo(name = "user_memo_no")
    val userMemoNo: String,

    @ColumnInfo(name = "title")
    val title: String = "",

    @ColumnInfo(name = "content")
    val content: String = "",

    @ColumnInfo(name = "pinned")
    val pinned: Boolean = false,

    @ColumnInfo(name = "archived")
    val archived: Boolean = false,

    @ColumnInfo(name = "is_private")
    val isPrivate: Boolean = false,

    @ColumnInfo(name = "revision")
    val revision: Int = 0,

    @ColumnInfo(name = "base_revision")
    val baseRevision: Int = 0,

    @ColumnInfo(name = "created_at")
    val createdAt: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: String,

    @ColumnInfo(name = "sync_state")
    val syncState: String = SyncState.SYNCED
)
