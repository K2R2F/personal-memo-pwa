package com.k2r2f.personalmemo

import android.app.Application
import com.k2r2f.personalmemo.data.local.AppDatabase
import com.k2r2f.personalmemo.data.local.AppPreferences
import com.k2r2f.personalmemo.data.remote.GasApiClient
import com.k2r2f.personalmemo.data.sync.MemoSyncEngine
import com.k2r2f.personalmemo.data.sync.RoomLocalSyncStore
import com.k2r2f.personalmemo.data.sync.SyncScheduler
import java.util.concurrent.atomic.AtomicBoolean

class MemoApp : Application() {

    lateinit var prefs: AppPreferences
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var apiClient: GasApiClient
        private set
    lateinit var syncEngine: MemoSyncEngine
        private set
    lateinit var syncScheduler: SyncScheduler
        private set

    /**
     * エディタ画面を開いて編集中かどうかをアプリ全体（WorkManager含む）で共有するゲート。
     * true の間はすべての自動同期をブロックし、入力とカーソルを完全に守る。
     */
    private val editingFlag = AtomicBoolean(false)

    var isEditingInEditor: Boolean
        get() = editingFlag.get()
        set(value) = editingFlag.set(value)

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        database = AppDatabase.getInstance(this)
        apiClient = GasApiClient { prefs.gasApiUrl }
        syncEngine = MemoSyncEngine(
            api = apiClient,
            store = RoomLocalSyncStore(database),
            isEditingProvider = { isEditingInEditor }
        )
        syncScheduler = SyncScheduler(this, prefs)
        syncScheduler.updatePeriodicSync()
    }
}
