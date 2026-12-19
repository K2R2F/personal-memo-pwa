package com.k2r2f.personalmemo.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

interface MemoApi {
    suspend fun listUsers(): ListUsersResponse
    suspend fun registerUser(displayName: String, avatarColor: String): BootstrapResponse
    suspend fun bootstrap(userId: String): BootstrapResponse
    suspend fun syncBatch(request: SyncBatchRequest): SyncBatchResponse
}

class GasApiClient(
    private val urlProvider: () -> String
) : MemoApi {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val plainTextMediaType = "text/plain; charset=utf-8".toMediaType()

    @Serializable
    private data class SimpleActionRequest(
        val action: String,
        val user_id: String? = null,
        val display_name: String? = null,
        val avatar_color: String? = null
    )

    override suspend fun listUsers(): ListUsersResponse {
        val body = json.encodeToString(SimpleActionRequest(action = "listUsers"))
        val raw = postJson(body)
        return json.decodeFromString(raw)
    }

    override suspend fun registerUser(displayName: String, avatarColor: String): BootstrapResponse {
        val body = json.encodeToString(
            SimpleActionRequest(
                action = "registerUser",
                display_name = displayName,
                avatar_color = avatarColor
            )
        )
        val raw = postJson(body)
        return json.decodeFromString(raw)
    }

    override suspend fun bootstrap(userId: String): BootstrapResponse {
        val body = json.encodeToString(SimpleActionRequest(action = "bootstrap", user_id = userId))
        val raw = postJson(body)
        return json.decodeFromString(raw)
    }

    override suspend fun syncBatch(request: SyncBatchRequest): SyncBatchResponse {
        val body = json.encodeToString(request)
        val raw = postJson(body)
        return json.decodeFromString(raw)
    }

    private suspend fun postJson(jsonBody: String): String = withContext(Dispatchers.IO) {
        val url = urlProvider().trim()
        require(url.startsWith("https://")) { "GAS URLが未設定です" }

        val req = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(plainTextMediaType))
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val text = resp.body?.string().orEmpty()
            if (!text.trimStart().startsWith("{")) {
                throw IOException("GASからJSON以外の応答が返りました（デプロイ設定を確認してください）")
            }
            text
        }
    }
}
