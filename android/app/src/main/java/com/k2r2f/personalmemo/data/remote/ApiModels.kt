package com.k2r2f.personalmemo.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RemoteUser(
    @SerialName("user_id") val userId: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("avatar_color") val avatarColor: String = "#0f766e",
    @SerialName("last_memo_id") val lastMemoId: String = "",
    @SerialName("last_opened_at") val lastOpenedAt: String = ""
)

@Serializable
data class RemoteMemo(
    @SerialName("memo_id") val memoId: String = "",
    @SerialName("owner_id") val ownerId: String = "",
    @SerialName("owner_name") val ownerName: String = "",
    @SerialName("user_memo_no") val userMemoNo: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("content") val content: String = "",
    @SerialName("pinned") val pinned: Boolean = false,
    @SerialName("archived") val archived: Boolean = false,
    @SerialName("is_private") val isPrivate: Boolean = false,
    @SerialName("revision") val revision: Int = 1,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = ""
)

@Serializable
data class ListUsersResponse(
    val ok: Boolean = false,
    val users: List<RemoteUser> = emptyList(),
    val error: String? = null
)

@Serializable
data class BootstrapResponse(
    val ok: Boolean = false,
    val user: RemoteUser? = null,
    val memos: List<RemoteMemo> = emptyList(),
    @SerialName("server_time") val serverTime: String = "",
    val error: String? = null
)

@Serializable
data class SyncOperationMemo(
    @SerialName("memo_id") val memoId: String,
    @SerialName("user_memo_no") val userMemoNo: String,
    val title: String,
    val content: String,
    val pinned: Boolean,
    val archived: Boolean,
    @SerialName("is_private") val isPrivate: Boolean,
    @SerialName("base_revision") val baseRevision: Int = 0,
    @SerialName("base_updated_at") val baseUpdatedAt: String = "",
    @SerialName("created_at") val createdAt: String = "",
    val force: Boolean = false
)

@Serializable
data class SyncOperation(
    val op: String, // "CREATE" | "UPDATE" | "DELETE"
    @SerialName("memo_id") val memoId: String,
    val memo: SyncOperationMemo? = null
)

@Serializable
data class LastMemoPayload(
    @SerialName("last_memo_id") val lastMemoId: String,
    @SerialName("last_opened_at") val lastOpenedAt: String
)

@Serializable
data class SyncBatchRequest(
    val action: String = "syncBatch",
    @SerialName("user_id") val userId: String,
    val operations: List<SyncOperation>,
    @SerialName("last_memo") val lastMemo: LastMemoPayload? = null
)

@Serializable
data class SyncOpResult(
    @SerialName("memo_id") val memoId: String = "",
    val op: String = "",
    val status: String = "", // CREATED / UPDATED / NO_OP / DELETED / CONFLICT / FORBIDDEN
    @SerialName("assigned_user_memo_no") val assignedUserMemoNo: String = "",
    @SerialName("reassigned_from") val reassignedFrom: String = "",
    val revision: Int = 1,
    val memo: RemoteMemo? = null,
    @SerialName("server_memo") val serverMemo: RemoteMemo? = null
)

@Serializable
data class SyncBatchResponse(
    val ok: Boolean = false,
    val results: List<SyncOpResult> = emptyList(),
    val user: RemoteUser? = null,
    val memos: List<RemoteMemo> = emptyList(),
    @SerialName("server_time") val serverTime: String = "",
    val error: String? = null
)
