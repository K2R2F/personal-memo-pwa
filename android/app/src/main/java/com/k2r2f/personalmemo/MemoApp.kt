package com.k2r2f.personalmemo

import android.app.Application
import com.k2r2f.personalmemo.data.local.AppDatabase
import com.k2r2f.personalmemo.data.local.AppPreferences
import com.k2r2f.personalmemo.data.remote.GasApiClient
import com.k2r2f.personalmemo.data.sync.MemoSyncEngine
import com.k2r2f.personalmemo.data.sync.RoomLocalSyncStore
import com.k2r2f.personalmemo.data.sync.SyncScheduler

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

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        database = AppDatabase.getInstance(this)
        apiClient = GasApiClient { prefs.gasApiUrl }
        syncEngine = MemoSyncEngine(
            api = apiClient,
            store = RoomLocalSyncStore(database)
        )
        syncScheduler = SyncScheduler(this, prefs)
        syncScheduler.updatePeriodicSync()
    }
}
