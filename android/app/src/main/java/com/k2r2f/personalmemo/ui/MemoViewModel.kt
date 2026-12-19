package com.k2r2f.personalmemo.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.k2r2f.personalmemo.MemoApp
import com.k2r2f.personalmemo.data.local.MemoEntity
import com.k2r2f.personalmemo.data.local.SyncState
import com.k2r2f.personalmemo.data.local.UserEntity
import com.k2r2f.personalmemo.data.sync.BranchNumberResolver
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

class MemoViewModel(private val app: MemoApp) : ViewModel() {

    enum class Filter { MINE, ALL, TRASH }
    enum class Screen { LIST, EDITOR }

    data class UiState(
        val users: List<UserEntity> = emptyList(),
        val activeUser: UserEntity? = null,
        val allMemos: List<MemoEntity> = emptyList(),
        val activeMemoId: String? = null,
        val screen: Screen = Screen.LIST,
        val filter: Filter = Filter.MINE,
        val searchQuery: String = "",
        val pendingCount: Int = 0,
        val isSyncing: Boolean = false,
        val isLoadingUsers: Boolean = false,
        val syncStatusText: String = "",
        val lastSyncAt: String = "",
        val snackbarMessage: String? = null,
        val showSettings: Boolean = false,
        val gasApiUrl: String = "",
        val autoSyncEnabled: Boolean = true,
        val wifiOnlySync: Boolean = false,
        val darkThemeOverride: Boolean? = null
    ) {
        val activeMemo: MemoEntity?
            get() = allMemos.firstOrNull { it.memoId == activeMemoId }

        val mineCount: Int
            get() = allMemos.count { !it.archived && it.ownerId == activeUser?.userId }

        val allCount: Int
            get() = allMemos.count { !it.archived && !it.isPrivate }

        val trashCount: Int
            get() = allMemos.count { it.archived }

        val filteredMemos: List<MemoEntity>
            get() {
                val userId = activeUser?.userId.orEmpty()
                val pool = when (filter) {
                    Filter.MINE -> allMemos.filter { !it.archived && it.ownerId == userId }
                    Filter.ALL -> allMemos.filter { !it.archived && !it.isPrivate }
                    Filter.TRASH -> allMemos.filter { it.archived }
                }
                val q = searchQuery.trim().lowercase()
                if (q.isEmpty()) return pool
                return pool.filter { m ->
                    m.title.lowercase().contains(q) ||
                        m.content.lowercase().contains(q) ||
                        m.ownerName.lowercase().contains(q) ||
                        ("#" + m.userMemoNo).lowercase().contains(q)
                }
            }
    }

    private val _uiState = MutableStateFlow(
        UiState(
            gasApiUrl = app.prefs.gasApiUrl,
            autoSyncEnabled = app.prefs.autoSyncEnabled,
            wifiOnlySync = app.prefs.wifiOnlySync,
            darkThemeOverride = app.prefs.darkTheme,
            lastSyncAt = app.prefs.lastSyncAt,
            syncStatusText = app.prefs.lastSyncMessage
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var autoSyncDebounceJob: Job? = null
    private var initialRestoreDone = false

    init {
        observeDatabase()
        bootstrapFromLocal()
    }

    private fun observeDatabase() {
        val memoDao = app.database.memoDao()
        val userDao = app.database.userDao()
        viewModelScope.launch {
            combine(
                userDao.observeUsers(),
                memoDao.observeAllVisible(),
                memoDao.observePendingCount()
            ) { users, memos, pendingCount ->
                Triple(users, memos, pendingCount)
            }.collect { (users, memos, pendingCount) ->
                val activeId = app.prefs.activeUserId
                val activeUser = users.firstOrNull { it.userId == activeId }

                _uiState.update { state ->
                    var nextActiveMemoId = state.activeMemoId
                    var nextScreen = state.screen
                    var nextFilter = state.filter

                    // 初回起動時：最後に開いていたメモを 0ms で自動復元
                    if (!initialRestoreDone && activeUser != null && memos.isNotEmpty()) {
                        initialRestoreDone = true
                        val resolved = resolveDefaultMemo(activeUser.lastMemoId, memos, activeUser.userId)
                        if (resolved != null) {
                            nextActiveMemoId = resolved.memoId
                            nextFilter = if (resolved.archived) Filter.TRASH
                            else if (resolved.ownerId == activeUser.userId) Filter.MINE
                            else Filter.ALL
                            nextScreen = Screen.EDITOR
                        }
                    }

                    state.copy(
                        users = users,
                        activeUser = activeUser,
                        allMemos = memos,
                        pendingCount = pendingCount,
                        activeMemoId = nextActiveMemoId,
                        screen = nextScreen,
                        filter = nextFilter
                    )
                }
            }
        }
    }

    private fun bootstrapFromLocal() {
        viewModelScope.launch {
            if (app.prefs.activeUserId.isBlank()) {
                refreshUserList()
            } else if (app.prefs.autoSyncEnabled) {
                syncNow(manual = false)
            }
        }
    }

    fun onAppForegrounded() {
        if (app.prefs.activeUserId.isNotBlank() && app.prefs.autoSyncEnabled) {
            syncNow(manual = false)
        }
    }

    fun refreshUserList() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingUsers = true) }
            try {
                val res = app.apiClient.listUsers()
                if (res.ok) {
                    val existing = app.database.userDao().getAll().associateBy { it.userId }
                    val entities = res.users.map { ru ->
                        val prev = existing[ru.userId]
                        UserEntity(
                            userId = ru.userId,
                            displayName = ru.displayName,
                            avatarColor = ru.avatarColor,
                            lastMemoId = prev?.lastMemoId.orEmpty(),
                            lastOpenedAt = prev?.lastOpenedAt.orEmpty(),
                            lastMemoDirty = prev?.lastMemoDirty ?: false
                        )
                    }
                    app.database.userDao().upsertAll(entities)
                } else {
                    _uiState.update { it.copy(snackbarMessage = "ユーザー取得失敗: ${res.error}") }
                }
            } catch (e: Exception) {
                // オフラインでもキャッシュ済みユーザーがいれば選択可能
                val cachedCount = app.database.userDao().getAll().size
                val msg = if (cachedCount > 0) {
                    "オフライン：保存済みユーザーから選択できます"
                } else {
                    "接続できませんでした（オフライン）: ${e.message}"
                }
                _uiState.update { it.copy(snackbarMessage = msg) }
            } finally {
                _uiState.update { it.copy(isLoadingUsers = false) }
            }
        }
    }

    fun selectUser(user: UserEntity) {
        viewModelScope.launch {
            app.prefs.activeUserId = user.userId
            initialRestoreDone = false
            _uiState.update {
                it.copy(
                    activeUser = user,
                    activeMemoId = null,
                    screen = Screen.LIST,
                    filter = Filter.MINE
                )
            }
            // ローカルに既にあるメモから即復元を試みつつ、裏で同期
            val localMemos = app.database.memoDao().getAllSnapshot()
            val resolved = resolveDefaultMemo(user.lastMemoId, localMemos, user.userId)
            if (resolved != null) {
                initialRestoreDone = true
                _uiState.update {
                    it.copy(
                        activeMemoId = resolved.memoId,
                        screen = Screen.EDITOR,
                        filter = if (resolved.ownerId == user.userId) Filter.MINE else Filter.ALL
                    )
                }
            }
            syncNow(manual = false)
        }
    }

    fun registerUser(displayName: String, avatarColor: String) {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "表示名を入力してください") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingUsers = true) }
            try {
                val res = app.apiClient.registerUser(trimmed, avatarColor)
                if (res.ok && res.user != null) {
                    val u = UserEntity(
                        userId = res.user.userId,
                        displayName = res.user.displayName,
                        avatarColor = res.user.avatarColor,
                        lastMemoId = res.user.lastMemoId,
                        lastOpenedAt = res.user.lastOpenedAt,
                        lastMemoDirty = false
                    )
                    app.database.userDao().upsert(u)
                    app.prefs.activeUserId = u.userId
                    initialRestoreDone = false
                    _uiState.update { it.copy(activeUser = u, snackbarMessage = "${u.displayName}を作成しました") }
                    syncNow(manual = false)
                } else {
                    _uiState.update { it.copy(snackbarMessage = "作成エラー: ${res.error}") }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(snackbarMessage = "新規ユーザー追加にはネット接続が必要です") }
            } finally {
                _uiState.update { it.copy(isLoadingUsers = false) }
            }
        }
    }

    fun switchUser() {
        app.prefs.activeUserId = ""
        initialRestoreDone = false
        _uiState.update {
            it.copy(
                activeUser = null,
                activeMemoId = null,
                screen = Screen.LIST
            )
        }
        refreshUserList()
    }

    fun setFilter(filter: Filter) {
        _uiState.update { it.copy(filter = filter) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun navigateToList() {
        _uiState.update { it.copy(screen = Screen.LIST) }
    }

    fun openMemo(memo: MemoEntity) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeMemoId = memo.memoId,
                    screen = Screen.EDITOR
                )
            }
            val userId = app.prefs.activeUserId
            if (!memo.archived && userId.isNotBlank()) {
                val now = Instant.now().toString()
                app.database.userDao().updateLastMemo(
                    userId = userId,
                    memoId = memo.memoId,
                    openedAt = now,
                    dirty = true
                )
                scheduleAutoSyncDebounced()
            }
        }
    }

    fun createNewMemo() {
        val user = _uiState.value.activeUser ?: return
        viewModelScope.launch {
            val existingOwnerMemos = app.database.memoDao().getByOwner(user.userId)
            val usedNos = existingOwnerMemos.map { it.userMemoNo }.toSet()
            val nextNo = BranchNumberResolver.allocateNextSimpleNo(usedNos)
            val now = Instant.now().toString()
            val memoId = BranchNumberResolver.generateMemoId()

            val newMemo = MemoEntity(
                memoId = memoId,
                ownerId = user.userId,
                ownerName = user.displayName,
                userMemoNo = nextNo,
                title = "",
                content = "",
                pinned = false,
                archived = false,
                isPrivate = false,
                revision = 0,
                baseRevision = 0,
                createdAt = now,
                updatedAt = now,
                syncState = SyncState.PENDING_CREATE
            )
            app.database.memoDao().upsert(newMemo)
            app.database.userDao().updateLastMemo(user.userId, memoId, now, dirty = true)

            _uiState.update {
                it.copy(
                    filter = Filter.MINE,
                    searchQuery = "",
                    activeMemoId = memoId,
                    screen = Screen.EDITOR
                )
            }
            scheduleAutoSyncDebounced()
        }
    }

    fun updateActiveTitle(newTitle: String) {
        mutateActiveMemo { it.copy(title = newTitle) }
    }

    fun updateActiveContent(newContent: String) {
        mutateActiveMemo { it.copy(content = newContent) }
    }

    fun toggleActivePin() {
        mutateActiveMemo(immediateSync = true) { it.copy(pinned = !it.pinned) }
    }

    fun toggleActivePrivacy() {
        val userId = _uiState.value.activeUser?.userId ?: return
        val current = _uiState.value.activeMemo ?: return
        if (current.ownerId != userId || current.archived) return
        val nextPrivate = !current.isPrivate
        mutateActiveMemo(immediateSync = true) { it.copy(isPrivate = nextPrivate) }
        _uiState.update {
            it.copy(
                filter = if (nextPrivate && it.filter == Filter.ALL) Filter.MINE else it.filter,
                snackbarMessage = if (nextPrivate) "自分のみの非公開にしました" else "全員に共有しました"
            )
        }
    }

    fun archiveActiveMemo() {
        mutateActiveMemo(immediateSync = true) { it.copy(archived = true, pinned = false) }
        _uiState.update {
            it.copy(
                screen = Screen.LIST,
                snackbarMessage = "ゴミ箱へ移動しました"
            )
        }
    }

    fun restoreActiveMemo() {
        val current = _uiState.value.activeMemo ?: return
        mutateActiveMemo(immediateSync = true) { it.copy(archived = false) }
        _uiState.update {
            it.copy(
                filter = if (current.ownerId == it.activeUser?.userId) Filter.MINE else Filter.ALL,
                snackbarMessage = "メモを元に戻しました"
            )
        }
    }

    fun deleteActiveMemoForever() {
        val current = _uiState.value.activeMemo ?: return
        viewModelScope.launch {
            if (current.syncState == SyncState.PENDING_CREATE) {
                // まだサーバー未登録ならローカルから即消去
                app.database.memoDao().deleteById(current.memoId)
            } else {
                app.database.memoDao().upsert(
                    current.copy(
                        syncState = SyncState.PENDING_DELETE,
                        updatedAt = Instant.now().toString()
                    )
                )
            }
            _uiState.update {
                it.copy(
                    activeMemoId = null,
                    screen = Screen.LIST,
                    snackbarMessage = "完全に削除しました（次回同期で反映）"
                )
            }
            scheduleAutoSyncDebounced(delayMs = 300L)
        }
    }

    private fun mutateActiveMemo(
        immediateSync: Boolean = false,
        transform: (MemoEntity) -> MemoEntity
    ) {
        val current = _uiState.value.activeMemo ?: return
        val transformed = transform(current)
        if (transformed == current) return

        val nextSyncState = if (current.syncState == SyncState.PENDING_CREATE) {
            SyncState.PENDING_CREATE
        } else {
            SyncState.PENDING_UPDATE
        }
        // 初回編集時の確定 revision を保持して競合判定に使う
        val keepBaseRev = if (current.syncState == SyncState.SYNCED) {
            current.revision
        } else {
            current.baseRevision
        }
        val updated = transformed.copy(
            updatedAt = Instant.now().toString(),
            syncState = nextSyncState,
            baseRevision = keepBaseRev
        )

        viewModelScope.launch {
            app.database.memoDao().upsert(updated)
            scheduleAutoSyncDebounced(delayMs = if (immediateSync) 400L else 1200L)
        }
    }

    private fun scheduleAutoSyncDebounced(delayMs: Long = 1200L) {
        // 圏外でも復帰時に確実に自動同期されるよう WorkManager にも予約
        app.syncScheduler.scheduleOnNetworkReconnect()

        if (!app.prefs.autoSyncEnabled) return
        autoSyncDebounceJob?.cancel()
        autoSyncDebounceJob = viewModelScope.launch {
            delay(delayMs)
            syncNow(manual = false)
        }
    }

    fun syncNow(manual: Boolean) {
        val userId = app.prefs.activeUserId
        if (userId.isBlank() || _uiState.value.isSyncing) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, syncStatusText = "同期中...") }
            try {
                val outcome = app.syncEngine.sync(userId)
                val nowIso = Instant.now().toString()
                if (outcome.success) {
                    app.prefs.lastSyncAt = nowIso
                    app.prefs.lastSyncMessage = outcome.message
                    val shouldNotify = manual || outcome.reassignments.isNotEmpty()
                    _uiState.update { state ->
                        val nextActive = if (state.activeMemoId == null && outcome.syncedLastMemoId.isNotBlank()) {
                            outcome.syncedLastMemoId
                        } else {
                            state.activeMemoId
                        }
                        state.copy(
                            activeMemoId = nextActive,
                            lastSyncAt = nowIso,
                            syncStatusText = outcome.message,
                            snackbarMessage = if (shouldNotify) outcome.message else state.snackbarMessage
                        )
                    }
                } else {
                    app.prefs.lastSyncMessage = outcome.message
                    _uiState.update {
                        it.copy(
                            syncStatusText = outcome.message,
                            snackbarMessage = if (manual) outcome.message else it.snackbarMessage
                        )
                    }
                }
            } catch (e: Exception) {
                val msg = "オフライン（ローカル保存済み・接続時に自動同期）"
                app.prefs.lastSyncMessage = msg
                app.syncScheduler.scheduleOnNetworkReconnect()
                _uiState.update {
                    it.copy(
                        syncStatusText = msg,
                        snackbarMessage = if (manual) "オフラインのため同期できませんでした（接続時に自動同期します）" else it.snackbarMessage
                    )
                }
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettings = false) }
    }

    fun updateSettings(
        gasUrl: String,
        autoSync: Boolean,
        wifiOnly: Boolean,
        darkTheme: Boolean?
    ) {
        app.prefs.gasApiUrl = gasUrl
        app.prefs.autoSyncEnabled = autoSync
        app.prefs.wifiOnlySync = wifiOnly
        app.prefs.darkTheme = darkTheme
        app.syncScheduler.updatePeriodicSync()

        _uiState.update {
            it.copy(
                gasApiUrl = app.prefs.gasApiUrl,
                autoSyncEnabled = autoSync,
                wifiOnlySync = wifiOnly,
                darkThemeOverride = darkTheme,
                showSettings = false,
                snackbarMessage = "設定を保存しました"
            )
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun resolveDefaultMemo(
        preferredId: String,
        memos: List<MemoEntity>,
        userId: String
    ): MemoEntity? {
        val active = memos.filter { !it.archived && it.syncState != SyncState.PENDING_DELETE }
        if (preferredId.isNotBlank()) {
            active.firstOrNull { it.memoId == preferredId }?.let { return it }
        }
        active.firstOrNull { it.ownerId == userId }?.let { return it }
        return active.firstOrNull()
    }

    companion object {
        fun factory(app: MemoApp): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MemoViewModel(app) as T
                }
            }
    }
}
