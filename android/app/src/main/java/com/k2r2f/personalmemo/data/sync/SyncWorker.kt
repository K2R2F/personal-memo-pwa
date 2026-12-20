package com.k2r2f.personalmemo.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.k2r2f.personalmemo.MemoApp
import java.time.Instant

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? MemoApp ?: return Result.failure()
        val prefs = app.prefs
        val userId = prefs.activeUserId
        if (userId.isBlank()) return Result.success()

        // 編集中は裏からの自動同期を絶対に割り込ませない
        if (app.isEditingInEditor) {
            return Result.success()
        }

        return try {
            val outcome = app.syncEngine.sync(
                userId = userId,
                waitIfBusy = false,
                isManual = false
            )
            if (outcome.skippedBusy || outcome.skippedEditing) {
                return Result.success()
            }
            if (outcome.success) {
                prefs.lastSyncAt = Instant.now().toString()
                prefs.lastSyncMessage = outcome.message
                prefs.lastSyncTrigger = "自動（バックグラウンド）"
                Result.success()
            } else {
                prefs.lastSyncMessage = outcome.message
                Result.retry()
            }
        } catch (e: Exception) {
            prefs.lastSyncMessage = "自動同期待機中: ${e.message ?: "オフライン"}"
            Result.retry()
        }
    }
}
