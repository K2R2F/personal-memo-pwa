package com.k2r2f.personalmemo.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.k2r2f.personalmemo.data.local.AppPreferences
import java.util.concurrent.TimeUnit

class SyncScheduler(
    private val context: Context,
    private val prefs: AppPreferences
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    private fun buildConstraints(): Constraints {
        val netType = if (prefs.wifiOnlySync) NetworkType.UNMETERED else NetworkType.CONNECTED
        return Constraints.Builder()
            .setRequiredNetworkType(netType)
            .build()
    }

    /**
     * オフライン失敗時・アプリ終了時専用：インターネット接続復帰と同時に自動同期を実行する。
     * ExistingWorkPolicy.KEEP により重複予約・二重起動を防ぐ。
     */
    fun scheduleOnNetworkReconnect() {
        if (!prefs.autoSyncEnabled) return
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(buildConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniqueWork(
            UNIQUE_ONE_TIME_SYNC,
            ExistingWorkPolicy.KEEP,
            req
        )
    }

    /**
     * 定期バックグラウンド同期（30分ごと）を設定に応じてON/OFFする。
     */
    fun updatePeriodicSync() {
        if (!prefs.autoSyncEnabled) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_SYNC)
            return
        }
        val req = PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES)
            .setConstraints(buildConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_SYNC,
            ExistingPeriodicWorkPolicy.UPDATE,
            req
        )
    }

    companion object {
        private const val UNIQUE_ONE_TIME_SYNC = "personal_memo_reconnect_sync"
        private const val UNIQUE_PERIODIC_SYNC = "personal_memo_periodic_sync"
    }
}
