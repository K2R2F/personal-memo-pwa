package com.k2r2f.personalmemo.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey
    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "avatar_color")
    val avatarColor: String = "#0f766e",

    @ColumnInfo(name = "last_memo_id")
    val lastMemoId: String = "",

    @ColumnInfo(name = "last_opened_at")
    val lastOpenedAt: String = "",

    @ColumnInfo(name = "last_memo_dirty")
    val lastMemoDirty: Boolean = false
)
