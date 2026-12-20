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
        val lastSyncTrigger: String = "",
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
            lastSyncTrigger = app.prefs.lastSyncTrigger,
            syncStatusText = app.prefs.lastSyncMessage
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var initialRestoreDone = false
    private var cooldownSyncJob: Job? = null
    private var activeDraftProvider: (() -> Triple<String, String, String>?)? = null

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
                            app.isEditingInEditor = true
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
            } else if (app.prefs.autoSyncEnabled && !app.isEditingInEditor) {
                syncNow(manual = false, trigger = "自動（起動時）")
            }
        }
    }

    /**
     * エディタ画面が表示中に現在の入力下書きを取得するためのプロバイダを登録（ON_PAUSE フラッシュ用）
     */
    fun registerDraftProvider(provider: (() -> Triple<String, String, String>?)?) {
        activeDraftProvider = provider
    }

    fun onAppForegrounded() {
        val state = _uiState.value
        val inEditor = state.screen == Screen.EDITOR && state.activeMemo != null
        app.isEditingInEditor = inEditor
        if (inEditor) {
            cooldownSyncJob?.cancel()
            return
        }
        if (app.prefs.activeUserId.isNotBlank() && app.prefs.autoSyncEnabled) {
            syncNow(manual = false, trigger = "自動（起動・復帰）")
        }
    }

    /**
     * ON_PAUSE：2秒デバウンスを待たずに現在の編集中下書きを即座に端末 Room DB へ保存（通信ゼロ）
     */
    fun onAppPaused() {
        val draft = activeDraftProvider?.invoke() ?: return
        viewModelScope.launch {
            persistDraftInternal(draft.first, draft.second, draft.third)
        }
    }

    /**
     * ON_STOP：アプリが背景に回った時。下書きを確実に保存し、未同期があれば WorkManager へ安全引き継ぎ
     */
    fun onAppBackgrounded() {
        cooldownSyncJob?.cancel()
        app.isEditingInEditor = false
        val userId = app.prefs.activeUserId
        if (userId.isBlank()) return
        val draft = activeDraftProvider?.invoke()
        viewModelScope.launch {
            if (draft != null) {
                persistDraftInternal(draft.first, draft.second, draft.third)
            }
            if (!app.prefs.autoSyncEnabled) return@launch
            val hasPendingMemos = app.database.memoDao().getPendingOperations().isNotEmpty()
            val userDirty = app.database.userDao().getById(userId)?.lastMemoDirty == true
            if (hasPendingMemos || userDirty) {
                app.syncScheduler.scheduleOnNetworkReconnect()
            }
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
            cooldownSyncJob?.cancel()
            app.prefs.activeUserId = user.userId
            initialRestoreDone = false
            app.isEditingInEditor = false
            _uiState.update {
                it.copy(
                    activeUser = user,
                    activeMemoId = null,
                    screen = Screen.LIST,
                    filter = Filter.MINE
                )
            }
            val localMemos = app.database.memoDao().getAllSnapshot()
            val resolved = resolveDefaultMemo(user.lastMemoId, localMemos, user.userId)
            if (resolved != null) {
                initialRestoreDone = true
                app.isEditingInEditor = true
                _uiState.update {
                    it.copy(
                        activeMemoId = resolved.memoId,
                        screen = Screen.EDITOR,
                        filter = if (resolved.ownerId == user.userId) Filter.MINE else Filter.ALL
                    )
                }
            } else if (app.prefs.autoSyncEnabled) {
                syncNow(manual = false, trigger = "自動（ユーザー選択）")
            }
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
                    app.isEditingInEditor = false
                    _uiState.update { it.copy(activeUser = u, snackbarMessage = "${u.displayName}を作成しました") }
                    syncNow(manual = false, trigger = "自動（初回作成）")
                } else {
                    _uiState.update { it.copy(snackbarMessage = "作成エラー: ${res.error}") }
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(snackbarMessage = "新規ユーザー追加にはネット接続が必要です") }
            } finally {
                _uiState.update { it.copy(isLoadingUsers = false) }
            }
        }
    }

    fun switchUser() {
        cooldownSyncJob?.cancel()
        app.isEditingInEditor = false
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

    /**
     * エディタから「← 戻る」：最新下書きを Room 保存し、5秒クールダウン後に自動同期
     * （5秒以内に別メモを開いて編集を再開したらクールダウンは自動キャンセルされる）
     */
    fun leaveEditorToList(memoId: String, title: String, content: String) {
        viewModelScope.launch {
            persistDraftInternal(memoId, title, content)
            app.isEditingInEditor = false
            _uiState.update { it.copy(screen = Screen.LIST) }
            scheduleCooldownAutoSync(trigger = "自動（戻る後）", delayMs = RETURN_SYNC_COOLDOWN_MS)
        }
    }

    fun openMemo(memo: MemoEntity) {
        cooldownSyncJob?.cancel()
        app.isEditingInEditor = true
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
            }
        }
    }

    fun createNewMemo() {
        val user = _uiState.value.activeUser ?: return
        cooldownSyncJob?.cancel()
        app.isEditingInEditor = true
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
        }
    }

    /**
     * 入力中の下書きを端末内 Room DB だけに静かに保存（外部同期は一切発火しない）
     */
    fun saveDraftLocal(memoId: String, title: String, content: String) {
        viewModelScope.launch {
            persistDraftInternal(memoId, title, content)
        }
    }

    private suspend fun persistDraftInternal(memoId: String, title: String, content: String) {
        val current = app.database.memoDao().getById(memoId) ?: return
        if (current.archived) return
        if (current.title == title && current.content == content) return

        val nextSyncState = if (current.syncState == SyncState.PENDING_CREATE) {
            SyncState.PENDING_CREATE
        } else {
            SyncState.PENDING_UPDATE
        }
        val keepBaseRev = if (current.syncState == SyncState.SYNCED) {
            current.revision
        } else {
            current.baseRevision
        }
        app.database.memoDao().upsert(
            current.copy(
                title = title,
                content = content,
                updatedAt = Instant.now().toString(),
                syncState = nextSyncState,
                baseRevision = keepBaseRev
            )
        )
    }

    fun toggleActivePin(memoId: String, currentTitle: String, currentContent: String) {
        viewModelScope.launch {
            persistDraftInternal(memoId, currentTitle, currentContent)
            mutateMemoLocal(memoId) { it.copy(pinned = !it.pinned) }
        }
    }

    fun toggleActivePrivacy(memoId: String, currentTitle: String, currentContent: String) {
        val userId = _uiState.value.activeUser?.userId ?: return
        viewModelScope.launch {
            persistDraftInternal(memoId, currentTitle, currentContent)
            val current = app.database.memoDao().getById(memoId) ?: return@launch
            if (current.ownerId != userId || current.archived) return@launch
            val nextPrivate = !current.isPrivate
            mutateMemoLocal(memoId) { it.copy(isPrivate = nextPrivate) }
            _uiState.update {
                it.copy(
                    filter = if (nextPrivate && it.filter == Filter.ALL) Filter.MINE else it.filter,
                    snackbarMessage = if (nextPrivate) "自分のみの非公開にしました" else "全員に共有しました"
                )
            }
        }
    }

    fun archiveActiveMemo(memoId: String, currentTitle: String, currentContent: String) {
        viewModelScope.launch {
            persistDraftInternal(memoId, currentTitle, currentContent)
            mutateMemoLocal(memoId) { it.copy(archived = true, pinned = false) }
            app.isEditingInEditor = false
            _uiState.update {
                it.copy(
                    screen = Screen.LIST,
                    snackbarMessage = "ゴミ箱へ移動しました"
                )
            }
            scheduleCooldownAutoSync(trigger = "自動（ゴミ箱移動後）", delayMs = RETURN_SYNC_COOLDOWN_MS)
        }
    }

    fun restoreActiveMemo(memoId: String) {
        viewModelScope.launch {
            val current = app.database.memoDao().getById(memoId) ?: return@launch
            mutateMemoLocal(memoId) { it.copy(archived = false) }
            _uiState.update {
                it.copy(
                    filter = if (current.ownerId == it.activeUser?.userId) Filter.MINE else Filter.ALL,
                    snackbarMessage = "メモを元に戻しました"
                )
            }
        }
    }

    fun deleteActiveMemoForever(memoId: String) {
        viewModelScope.launch {
            val current = app.database.memoDao().getById(memoId) ?: return@launch
            if (current.syncState == SyncState.PENDING_CREATE) {
                app.database.memoDao().deleteById(current.memoId)
            } else {
                app.database.memoDao().upsert(
                    current.copy(
                        syncState = SyncState.PENDING_DELETE,
                        updatedAt = Instant.now().toString()
                    )
                )
            }
            app.isEditingInEditor = false
            _uiState.update {
                it.copy(
                    activeMemoId = null,
                    screen = Screen.LIST,
                    snackbarMessage = "完全に削除しました"
                )
            }
            scheduleCooldownAutoSync(trigger = "自動（削除後）", delayMs = 2000L)
        }
    }

    private suspend fun mutateMemoLocal(
        memoId: String,
        transform: (MemoEntity) -> MemoEntity
    ) {
        val current = app.database.memoDao().getById(memoId) ?: return
        val transformed = transform(current)
        if (transformed == current) return

        val nextSyncState = if (current.syncState == SyncState.PENDING_CREATE) {
            SyncState.PENDING_CREATE
        } else {
            SyncState.PENDING_UPDATE
        }
        val keepBaseRev = if (current.syncState == SyncState.SYNCED) {
            current.revision
        } else {
            current.baseRevision
        }
        app.database.memoDao().upsert(
            transformed.copy(
                updatedAt = Instant.now().toString(),
                syncState = nextSyncState,
                baseRevision = keepBaseRev
            )
        )
    }

    private fun scheduleCooldownAutoSync(trigger: String, delayMs: Long) {
        if (!app.prefs.autoSyncEnabled) return
        cooldownSyncJob?.cancel()
        cooldownSyncJob = viewModelScope.launch {
            delay(delayMs)
            if (!app.isEditingInEditor) {
                syncNow(manual = false, trigger = trigger)
            }
        }
    }

    /**
     * エディタ画面から手動同期ボタンを押したとき：入力中テキストを保存してから即時同期
     */
    fun flushAndSyncManual(memoId: String, title: String, content: String) {
        viewModelScope.launch {
            persistDraftInternal(memoId, title, content)
            syncNow(manual = true, trigger = "手動")
        }
    }

    fun syncNow(manual: Boolean, trigger: String = if (manual) "手動" else "自動") {
        val userId = app.prefs.activeUserId
        if (userId.isBlank()) return
        if (!manual && (_uiState.value.isSyncing || app.isEditingInEditor)) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, syncStatusText = "同期中...") }
            try {
                val outcome = app.syncEngine.sync(
                    userId = userId,
                    waitIfBusy = manual,
                    isManual = manual
                )
                if (outcome.skippedBusy || outcome.skippedEditing) return@launch

                val nowIso = Instant.now().toString()
                if (outcome.success) {
                    app.prefs.lastSyncAt = nowIso
                    app.prefs.lastSyncMessage = outcome.message
                    app.prefs.lastSyncTrigger = trigger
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
                            lastSyncTrigger = trigger,
                            syncStatusText = outcome.message,
                            snackbarMessage = if (shouldNotify) outcome.message else state.snackbarMessage
                        )
                    }
                } else {
                    app.prefs.lastSyncMessage = outcome.message
                    app.syncScheduler.scheduleOnNetworkReconnect()
                    _uiState.update {
                        it.copy(
                            syncStatusText = outcome.message,
                            snackbarMessage = if (manual) outcome.message else it.snackbarMessage
                        )
                    }
                }
            } catch (_: Exception) {
                val msg = "オフライン（端末保存済み・接続復帰時に自動同期）"
                app.prefs.lastSyncMessage = msg
                app.syncScheduler.scheduleOnNetworkReconnect()
                _uiState.update {
                    it.copy(
                        syncStatusText = msg,
                        snackbarMessage = if (manual) "オフラインのため同期できませんでした（接続復帰時に自動同期します）" else it.snackbarMessage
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
        private const val RETURN_SYNC_COOLDOWN_MS = 5000L

        fun factory(app: MemoApp): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MemoViewModel(app) as T
                }
            }
    }
}
