/**
 * 共有メモ帳・備忘録アプリ — 軽量PWAフロントエンド
 * （全メモ共有・パスコード不要・最後に開いたメモをユーザー別に記憶）
 *
 * 【別垢スプシのGAS API URL】
 * DEFAULT_API_URL にデプロイした GAS ウェブアプリURL を設定しています。
 * 空文字にするとデモモード（このブラウザ内保存）で動作します。
 */
const DEFAULT_API_URL = 'https://script.google.com/macros/s/AKfycbwQaqgUaebwzvpDjNkKcwwqFNskophfSB0UcVOq742wLaM3yqXtG2lAjg6MU7DKHIypFg/exec';

const STORAGE_KEYS = {
  API_URL: 'pmemo_api_url_v1',
  SESSION: 'pmemo_session_v1',
  THEME: 'pmemo_theme_v1',
  DEMO_DB: 'pmemo_demo_db_v2',
  USER_CACHE_PREFIX: 'pmemo_cache_v2_',
};

/* ============================================================================
 * 1. API クライアント（GAS Web API ＋ ローカルデモモード切替）
 * ============================================================================ */

function getConfiguredApiUrl() {
  if (new URLSearchParams(location.search).get('demo') === '1') return '';
  const saved = localStorage.getItem(STORAGE_KEYS.API_URL);
  if (saved !== null) return saved.trim();
  return DEFAULT_API_URL.trim();
}

function isDemoMode() {
  return !getConfiguredApiUrl();
}

async function callGasApi(apiUrl, payload) {
  const res = await fetch(apiUrl, {
    method: 'POST',
    redirect: 'follow',
    headers: { 'Content-Type': 'text/plain;charset=utf-8' },
    body: JSON.stringify(payload),
  });
  if (!res.ok) {
    throw new Error(`HTTP ${res.status}`);
  }
  const text = await res.text();
  try {
    return JSON.parse(text);
  } catch (_) {
    throw new Error('GASからの応答がJSONではありません。デプロイ設定（実行：自分／アクセス：全員）を確認してください。');
  }
}

/* ---------- ローカルデモ用モックDB（GAS未接続でも全機能を即時体験） ---------- */

function initDemoDbIfNeeded() {
  const raw = localStorage.getItem(STORAGE_KEYS.DEMO_DB);
  if (raw) {
    try {
      return JSON.parse(raw);
    } catch (_) {
      // 初期化へフォールバック
    }
  }
  const now = new Date().toISOString();
  const earlier = new Date(Date.now() - 3600 * 1000).toISOString();
  const db = {
    users: [
      {
        user_id: 'demo_main',
        display_name: 'メイン用',
        last_memo_id: 'demo_m1',
        last_opened_at: now,
        avatar_color: '#0f766e',
      },
      {
        user_id: 'demo_sub',
        display_name: 'サブ用',
        last_memo_id: 'demo_m3',
        last_opened_at: now,
        avatar_color: '#4f46e5',
      },
    ],
    memos: [
      {
        memo_id: 'demo_m1',
        owner_id: 'demo_main',
        user_memo_no: '1',
        revision: 1,
        title: 'はじめに（マイ備忘録の使い方）',
        content: [
          '基本は「自分」タブで自分のメモを見やすく管理し、業務連携したいときは「全員」タブから全メンバーのメモをパスコード無しで閲覧・追記できます。',
          '',
          '【チェックリストの例】',
          '- [x] 名前を1タップでメモ帳を開く',
          '- [ ] 右上の「チェック操作」ボタンでチェックを切り替え',
          '- [ ] 「全員」タブで他メンバーのメモを確認してみる',
        ].join('\n'),
        pinned: true,
        archived: false,
        is_private: false,
        created_at: earlier,
        updated_at: now,
      },
      {
        memo_id: 'demo_m2',
        owner_id: 'demo_main',
        user_memo_no: '2',
        revision: 1,
        title: '業務定型文・リンク集',
        content: [
          'よく使うリンクや定型文のメモです。',
          '',
          'https://docs.google.com/spreadsheets/',
          '',
          '- [ ] 週次レポートの提出',
          '- [ ] 定例ミーティングの議題メモ',
        ].join('\n'),
        pinned: false,
        archived: false,
        is_private: false,
        created_at: earlier,
        updated_at: earlier,
      },
      {
        memo_id: 'demo_m3',
        owner_id: 'demo_sub',
        user_memo_no: '1',
        revision: 1,
        title: 'サブ用：引き継ぎ確認メモ',
        content: [
          'サブ用のメモです。「全員」タブから誰でも閲覧・追記できます。',
          '',
          '- [ ] 顧客A様への連絡事項',
          '- [x] 見積書テンプレートの更新',
        ].join('\n'),
        pinned: true,
        archived: false,
        is_private: false,
        created_at: earlier,
        updated_at: now,
      },
    ],
  };
  localStorage.setItem(STORAGE_KEYS.DEMO_DB, JSON.stringify(db));
  return db;
}

function saveDemoDb(db) {
  localStorage.setItem(STORAGE_KEYS.DEMO_DB, JSON.stringify(db));
}

function attachDemoOwnerNames(db, memos, viewerUserId) {
  const map = {};
  db.users.forEach((u) => {
    map[u.user_id] = u.display_name;
  });
  return sortMemos(
    memos
      .filter((m) => !m.is_private || m.owner_id === viewerUserId)
      .map((m) => ({
        ...m,
        is_private: Boolean(m.is_private),
        owner_name: map[m.owner_id] || '',
      }))
  );
}

async function callDemoApi(payload) {
  const db = initDemoDbIfNeeded();
  const now = new Date().toISOString();

  switch (payload.action) {
    case 'ping':
      return { ok: true, service: 'demo-local-storage', version: '2.0.0' };

    case 'listUsers':
      return {
        ok: true,
        users: db.users.map((u) => ({
          user_id: u.user_id,
          display_name: u.display_name,
          avatar_color: u.avatar_color,
        })),
      };

    case 'registerUser': {
      const displayName = String(payload.display_name || '').trim();
      if (!displayName) return { ok: false, error: 'INVALID_DISPLAY_NAME' };
      if (db.users.some((u) => u.display_name.toLowerCase() === displayName.toLowerCase())) {
        return { ok: false, error: 'DUPLICATE_DISPLAY_NAME' };
      }
      const userId = 'usr_' + Math.random().toString(36).slice(2, 10);
      const memoId = 'memo_' + Math.random().toString(36).slice(2, 10);
      const user = {
        user_id: userId,
        display_name: displayName,
        last_memo_id: memoId,
        last_opened_at: now,
        avatar_color: payload.avatar_color || '#0f766e',
      };
      const memo = {
        memo_id: memoId,
        owner_id: userId,
        user_memo_no: '1',
        revision: 1,
        title: `${displayName}の最初のメモ`,
        content: `${displayName}さんのメモ帳です。\n\n- [ ] 最初の備忘録を書いてみる`,
        pinned: false,
        archived: false,
        is_private: false,
        created_at: now,
        updated_at: now,
      };
      db.users.push(user);
      db.memos.push(memo);
      saveDemoDb(db);
      return {
        ok: true,
        user,
        memos: attachDemoOwnerNames(db, db.memos, user.user_id),
      };
    }

    case 'selectUser':
    case 'login':
    case 'bootstrap': {
      const user = db.users.find((u) => u.user_id === payload.user_id);
      if (!user) return { ok: false, error: 'USER_NOT_FOUND' };
      return {
        ok: true,
        user: {
          user_id: user.user_id,
          display_name: user.display_name,
          avatar_color: user.avatar_color,
          last_memo_id: user.last_memo_id,
          last_opened_at: user.last_opened_at,
        },
        memos: attachDemoOwnerNames(db, db.memos, user.user_id),
      };
    }

    case 'saveMemo': {
      const user = db.users.find((u) => u.user_id === payload.user_id);
      if (!user) return { ok: false, error: 'USER_NOT_FOUND' };
      const m = payload.memo;
      const idx = db.memos.findIndex((x) => x.memo_id === m.memo_id);
      const userMap = {};
      db.users.forEach((u) => (userMap[u.user_id] = u.display_name));

      if (idx >= 0) {
        const originalOwnerId = db.memos[idx].owner_id || user.user_id;
        const existingPrivate = Boolean(db.memos[idx].is_private);
        if (existingPrivate && originalOwnerId !== user.user_id) {
          return { ok: false, error: 'FORBIDDEN' };
        }
        const nextPrivate =
          originalOwnerId === user.user_id ? Boolean(m.is_private) : existingPrivate;
        const updated = {
          ...db.memos[idx],
          owner_id: originalOwnerId,
          title: m.title,
          content: m.content,
          pinned: Boolean(m.pinned),
          archived: Boolean(m.archived),
          is_private: nextPrivate,
          revision: (Number(db.memos[idx].revision) || 1) + 1,
          updated_at: now,
        };
        db.memos[idx] = updated;
        saveDemoDb(db);
        return {
          ok: true,
          memo: { ...updated, owner_name: userMap[originalOwnerId] || '' },
        };
      }
      const usedNos = {};
      db.memos
        .filter((x) => x.owner_id === user.user_id && x.user_memo_no)
        .forEach((x) => (usedNos[String(x.user_memo_no)] = true));
      let nextNo = '';
      if (m.user_memo_no && !usedNos[String(m.user_memo_no)]) {
        nextNo = String(m.user_memo_no);
      } else if (m.user_memo_no && usedNos[String(m.user_memo_no)]) {
        let s = 1;
        while (usedNos[`${m.user_memo_no}-${s}`]) s += 1;
        nextNo = `${m.user_memo_no}-${s}`;
      } else {
        let maxInt = 0;
        Object.keys(usedNos).forEach((k) => {
          if (/^\d+$/.test(k)) maxInt = Math.max(maxInt, parseInt(k, 10));
        });
        nextNo = String(maxInt + 1);
      }
      const created = {
        memo_id: m.memo_id || 'memo_' + Math.random().toString(36).slice(2, 10),
        owner_id: user.user_id,
        user_memo_no: nextNo,
        revision: 1,
        title: m.title || '',
        content: m.content || '',
        pinned: Boolean(m.pinned),
        archived: Boolean(m.archived),
        is_private: Boolean(m.is_private),
        created_at: now,
        updated_at: now,
      };
      db.memos.push(created);
      saveDemoDb(db);
      return {
        ok: true,
        memo: { ...created, owner_name: user.display_name },
      };
    }

    case 'setLastMemo': {
      const user = db.users.find((u) => u.user_id === payload.user_id);
      if (!user) return { ok: false, error: 'USER_NOT_FOUND' };
      user.last_memo_id = payload.last_memo_id;
      user.last_opened_at = payload.last_opened_at || now;
      saveDemoDb(db);
      return { ok: true, last_memo_id: user.last_memo_id, last_opened_at: user.last_opened_at };
    }

    case 'deleteMemoPermanent': {
      const user = db.users.find((u) => u.user_id === payload.user_id);
      if (!user) return { ok: false, error: 'USER_NOT_FOUND' };
      db.memos = db.memos.filter((m) => m.memo_id !== payload.memo_id);
      saveDemoDb(db);
      return { ok: true, deleted: true, memo_id: payload.memo_id };
    }

    default:
      return { ok: false, error: 'UNKNOWN_ACTION' };
  }
}

async function apiRequest(payload) {
  const apiUrl = getConfiguredApiUrl();
  if (!apiUrl) {
    return callDemoApi(payload);
  }
  return callGasApi(apiUrl, payload);
}

/* ============================================================================
 * 2. アプリ状態管理 & ハイブリッドキャッシュ
 * ============================================================================ */

const state = {
  usersList: [],
  isOpeningUser: false,
  selectedRegColor: '#0f766e',
  session: null, // { user_id, display_name, avatar_color }
  memos: [],
  activeMemoId: null,
  lastOpenedAt: '',
  filter: 'mine', // 'mine' | 'all' | 'trash'
  searchQuery: '',
  viewMode: 'edit', // 'edit' | 'interactive'
  dirty: false,
  saveTimer: null,
  isSaving: false,
  savePromise: null,
  pendingForce: false,
  conflictContext: null,
  toastTimer: null,
};

function sortMemos(memos) {
  return [...memos].sort((a, b) => {
    if (Boolean(a.pinned) !== Boolean(b.pinned)) return a.pinned ? -1 : 1;
    return String(b.updated_at || '').localeCompare(String(a.updated_at || ''));
  });
}

function loadSession() {
  try {
    const raw = localStorage.getItem(STORAGE_KEYS.SESSION);
    return raw ? JSON.parse(raw) : null;
  } catch (_) {
    return null;
  }
}

function saveSession(session) {
  if (!session) {
    localStorage.removeItem(STORAGE_KEYS.SESSION);
  } else {
    localStorage.setItem(STORAGE_KEYS.SESSION, JSON.stringify(session));
  }
}

function loadUserCache(userId) {
  try {
    const raw = localStorage.getItem(STORAGE_KEYS.USER_CACHE_PREFIX + userId);
    return raw ? JSON.parse(raw) : null;
  } catch (_) {
    return null;
  }
}

function saveUserCache(userId) {
  if (!userId) return;
  const payload = {
    memos: state.memos,
    last_memo_id: state.activeMemoId || '',
    last_opened_at: state.lastOpenedAt || '',
    cached_at: new Date().toISOString(),
  };
  localStorage.setItem(STORAGE_KEYS.USER_CACHE_PREFIX + userId, JSON.stringify(payload));
}

function getActiveMemo() {
  return state.memos.find((m) => m.memo_id === state.activeMemoId) || null;
}

/* ============================================================================
 * 3. DOM参照
 * ============================================================================ */

const el = {
  authView: document.getElementById('auth-view'),
  appView: document.getElementById('app-view'),
  authConnDot: document.getElementById('auth-conn-dot'),
  authConnLabel: document.getElementById('auth-conn-label'),
  openApiConfigFromAuth: document.getElementById('open-api-config-from-auth'),
  authTabs: document.querySelectorAll('[data-auth-tab]'),
  loginForm: document.getElementById('login-form'),
  registerForm: document.getElementById('register-form'),
  userPicker: document.getElementById('user-picker'),
  loginDemoHint: document.getElementById('login-demo-hint'),
  loginError: document.getElementById('login-error'),
  regName: document.getElementById('reg-name'),
  regSwatches: document.querySelectorAll('#reg-color-swatches .swatch'),
  registerError: document.getElementById('register-error'),
  registerSubmitBtn: document.getElementById('register-submit-btn'),

  sidebar: document.getElementById('sidebar'),
  sidebarBackdrop: document.getElementById('sidebar-backdrop'),
  mobileMenuBtn: document.getElementById('mobile-menu-btn'),
  userBadgeBtn: document.getElementById('user-badge-btn'),
  userAvatar: document.getElementById('user-avatar'),
  userDisplayName: document.getElementById('user-display-name'),
  storageModeLabel: document.getElementById('storage-mode-label'),
  themeToggleBtn: document.getElementById('theme-toggle-btn'),
  settingsBtn: document.getElementById('settings-btn'),
  newMemoBtn: document.getElementById('new-memo-btn'),
  emptyNewMemoBtn: document.getElementById('empty-new-memo-btn'),
  searchInput: document.getElementById('search-input'),
  searchClearBtn: document.getElementById('search-clear-btn'),
  filterTabs: document.querySelectorAll('[data-filter]'),
  mineCount: document.getElementById('mine-count'),
  allCount: document.getElementById('all-count'),
  trashCount: document.getElementById('trash-count'),
  memoList: document.getElementById('memo-list'),
  syncNowBtn: document.getElementById('sync-now-btn'),
  switchUserBtn: document.getElementById('switch-user-btn'),

  saveStatus: document.getElementById('save-status'),
  editorActions: document.getElementById('editor-actions'),
  privacyBtn: document.getElementById('privacy-btn'),
  privacyLabel: document.getElementById('privacy-label'),
  privacyIconShared: document.getElementById('privacy-icon-shared'),
  privacyIconPrivate: document.getElementById('privacy-icon-private'),
  modeToggleBtn: document.getElementById('mode-toggle-btn'),
  modeToggleLabel: document.getElementById('mode-toggle-label'),
  checklistProgress: document.getElementById('checklist-progress'),
  insertCheckBtn: document.getElementById('insert-check-btn'),
  pinBtn: document.getElementById('pin-btn'),
  copyBtn: document.getElementById('copy-btn'),
  archiveBtn: document.getElementById('archive-btn'),
  trashBanner: document.getElementById('trash-banner'),
  restoreMemoBtn: document.getElementById('restore-memo-btn'),
  deleteForeverBtn: document.getElementById('delete-forever-btn'),
  editorContainer: document.getElementById('editor-container'),
  emptyEditorState: document.getElementById('empty-editor-state'),
  memoTitleInput: document.getElementById('memo-title-input'),
  memoNoBadge: document.getElementById('memo-no-badge'),
  memoOwnerBadge: document.getElementById('memo-owner-badge'),
  memoUpdatedAt: document.getElementById('memo-updated-at'),
  memoCharCount: document.getElementById('memo-char-count'),
  memoContentInput: document.getElementById('memo-content-input'),
  memoInteractiveView: document.getElementById('memo-interactive-view'),

  settingsModal: document.getElementById('settings-modal'),
  closeSettingsModal: document.getElementById('close-settings-modal'),
  apiUrlInput: document.getElementById('api-url-input'),
  apiTestResult: document.getElementById('api-test-result'),
  testApiBtn: document.getElementById('test-api-btn'),
  useDemoModeBtn: document.getElementById('use-demo-mode-btn'),
  saveApiUrlBtn: document.getElementById('save-api-url-btn'),

  conflictModal: document.getElementById('conflict-modal'),
  conflictServerPreview: document.getElementById('conflict-server-preview'),
  conflictKeepServer: document.getElementById('conflict-keep-server'),
  conflictForceLocal: document.getElementById('conflict-force-local'),

  toast: document.getElementById('toast'),
};

/* ============================================================================
 * 4. 起動フロー & ワンタップユーザー選択画面
 * ============================================================================ */

async function initApp() {
  applySavedTheme();
  registerServiceWorker();
  bindEvents();

  const savedSession = loadSession();
  if (savedSession && savedSession.user_id) {
    state.session = savedSession;
    openMainAppInstant();
  } else {
    await showAuthView();
  }
}

function registerServiceWorker() {
  if ('serviceWorker' in navigator && location.protocol !== 'file:') {
    navigator.serviceWorker.register('./sw.js').catch(() => {});
  }
}

function updateConnectionIndicators() {
  const demo = isDemoMode();
  const hasEmbeddedDefault = Boolean(DEFAULT_API_URL.trim());
  const connPill = document.getElementById('auth-connection-pill');
  if (connPill) {
    connPill.classList.toggle('hidden', !demo && hasEmbeddedDefault);
  }
  el.authConnDot.className = 'status-dot ' + (demo ? 'demo' : 'connected');
  el.authConnLabel.textContent = demo
    ? 'デモモード（このブラウザ内に保存）'
    : 'スプレッドシートAPI連携中';
  el.storageModeLabel.textContent = demo ? 'デモ保存中' : 'スプシ同期中';
  el.loginDemoHint.textContent =
    'パスコード不要です。名前をタップすると、そのユーザーが最後に開いていたメモからすぐ再開できます。';
}

async function showAuthView() {
  el.appView.classList.add('hidden');
  el.authView.classList.remove('hidden');
  el.loginError.classList.add('hidden');
  el.registerError.classList.add('hidden');
  state.isOpeningUser = false;
  updateConnectionIndicators();

  el.userPicker.innerHTML = '<div class="memo-list-empty">ユーザーを読み込み中...</div>';
  try {
    const res = await apiRequest({ action: 'listUsers' });
    if (!res.ok) throw new Error(res.error || 'ユーザー取得に失敗しました');
    state.usersList = res.users || [];
    renderUserPicker();
  } catch (err) {
    el.userPicker.innerHTML = '';
    showFormError(el.loginError, '接続エラー: ' + err.message);
  }
}

function renderUserPicker() {
  el.userPicker.innerHTML = '';
  if (state.usersList.length === 0) {
    el.userPicker.innerHTML =
      '<div class="memo-list-empty">ユーザーがまだいません。「新規ユーザー追加」タブから作成してください。</div>';
    return;
  }

  state.usersList.forEach((u) => {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'user-tile';
    btn.setAttribute('role', 'listitem');
    btn.disabled = state.isOpeningUser;

    const avatar = document.createElement('span');
    avatar.className = 'user-tile-avatar';
    avatar.style.background = u.avatar_color || '#0f766e';
    avatar.textContent = (u.display_name || '?').slice(0, 1);

    const name = document.createElement('span');
    name.className = 'user-tile-name';
    name.textContent = u.display_name;

    btn.appendChild(avatar);
    btn.appendChild(name);
    btn.addEventListener('click', () => handleSelectUser(u, btn));
    el.userPicker.appendChild(btn);
  });
}

async function handleSelectUser(userObj, tileBtn) {
  if (state.isOpeningUser) return;
  el.loginError.classList.add('hidden');
  state.isOpeningUser = true;
  renderUserPicker();
  if (tileBtn) tileBtn.classList.add('selected');

  try {
    const res = await apiRequest({
      action: 'selectUser',
      user_id: userObj.user_id,
    });
    if (!res.ok) {
      showFormError(el.loginError, translateError(res.error));
      return;
    }
    completeSignIn(res.user, res.memos || []);
  } catch (err) {
    showFormError(el.loginError, '通信エラー: ' + err.message);
  } finally {
    state.isOpeningUser = false;
    renderUserPicker();
  }
}

async function handleRegisterSubmit(e) {
  e.preventDefault();
  el.registerError.classList.add('hidden');
  const displayName = el.regName.value.trim();
  if (!displayName) {
    showFormError(el.registerError, '表示名を入力してください。');
    return;
  }

  el.registerSubmitBtn.disabled = true;
  el.registerSubmitBtn.textContent = '作成中...';
  try {
    const res = await apiRequest({
      action: 'registerUser',
      display_name: displayName,
      avatar_color: state.selectedRegColor,
    });
    if (!res.ok) {
      showFormError(el.registerError, translateError(res.error));
      return;
    }
    el.regName.value = '';
    showToast(`${res.user.display_name}さんのメモ帳を作成しました`);
    completeSignIn(res.user, res.memos || []);
  } catch (err) {
    showFormError(el.registerError, '通信エラー: ' + err.message);
  } finally {
    el.registerSubmitBtn.disabled = false;
    el.registerSubmitBtn.textContent = '作成して開く';
  }
}

function completeSignIn(user, memos) {
  state.session = {
    user_id: user.user_id,
    display_name: user.display_name,
    avatar_color: user.avatar_color || '#0f766e',
  };
  saveSession(state.session);

  state.memos = sortMemos(memos);
  state.searchQuery = '';
  el.searchInput.value = '';
  el.searchClearBtn.classList.add('hidden');
  state.dirty = false;

  const initialId = resolveDefaultMemoId(user.last_memo_id, state.memos, user.user_id);
  state.activeMemoId = initialId;
  state.lastOpenedAt = user.last_opened_at || new Date().toISOString();
  state.filter = resolveInitialFilter(initialId, state.memos, user.user_id);
  saveUserCache(user.user_id);

  enterAppView();
}

/* ============================================================================
 * 5. 0ms起動 ＋ バックグラウンド同期（最後に開いたメモのハイブリッド復元）
 * ============================================================================ */

function openMainAppInstant() {
  const userId = state.session.user_id;
  const cached = loadUserCache(userId);
  if (cached && Array.isArray(cached.memos)) {
    state.memos = sortMemos(cached.memos);
    state.activeMemoId = resolveDefaultMemoId(cached.last_memo_id, state.memos, userId);
    state.lastOpenedAt = cached.last_opened_at || '';
    state.filter = resolveInitialFilter(state.activeMemoId, state.memos, userId);
  } else {
    state.memos = [];
    state.activeMemoId = null;
    state.lastOpenedAt = '';
    state.filter = 'mine';
  }

  enterAppView();
  syncWithServer({ silent: false, isInitial: true });
}

function enterAppView() {
  el.authView.classList.add('hidden');
  el.appView.classList.remove('hidden');
  updateConnectionIndicators();

  el.userAvatar.style.background = state.session.avatar_color || '#0f766e';
  el.userAvatar.textContent = (state.session.display_name || '?').slice(0, 1);
  el.userDisplayName.textContent = state.session.display_name;

  renderFilterTabs();
  renderMemoList();
  renderEditor();
}

function resolveDefaultMemoId(preferredId, memos, userId) {
  const activeMemos = memos.filter((m) => !m.archived);
  // 1. 最後に開いたメモ（自分のメモでも他メンバーのメモでも優先復元）
  if (preferredId && activeMemos.some((m) => m.memo_id === preferredId)) {
    return preferredId;
  }
  // 2. 自分のメモの先頭
  const myMemos = activeMemos.filter((m) => m.owner_id === userId);
  if (myMemos.length > 0) return myMemos[0].memo_id;
  // 3. 全員のメモの先頭
  return activeMemos.length > 0 ? activeMemos[0].memo_id : null;
}

function resolveInitialFilter(activeMemoId, memos, userId) {
  if (!activeMemoId) return 'mine';
  const m = memos.find((x) => x.memo_id === activeMemoId);
  if (!m) return 'mine';
  if (m.archived) return 'trash';
  return m.owner_id === userId ? 'mine' : 'all';
}

async function syncWithServer({ silent = false, isInitial = false } = {}) {
  if (!state.session) return;
  if (state.dirty) {
    await flushSave();
  }
  setSaveStatus('同期中...', 'saving');
  try {
    const res = await apiRequest({
      action: 'bootstrap',
      user_id: state.session.user_id,
    });
    if (!res.ok) {
      if (res.error === 'USER_NOT_FOUND') {
        saveSession(null);
        state.session = null;
        showToast('ユーザーを再選択してください');
        await showAuthView();
        return;
      }
      throw new Error(res.error);
    }

    state.session.display_name = res.user.display_name;
    state.session.avatar_color = res.user.avatar_color || state.session.avatar_color;
    saveSession(state.session);
    el.userDisplayName.textContent = state.session.display_name;
    el.userAvatar.style.background = state.session.avatar_color;

    const prevActiveId = state.activeMemoId;
    state.memos = sortMemos(res.memos || []);

    const serverLastId = res.user.last_memo_id || '';
    const serverOpenedAt = res.user.last_opened_at || '';
    const serverIsNewer =
      serverOpenedAt &&
      (!state.lastOpenedAt || Date.parse(serverOpenedAt) > Date.parse(state.lastOpenedAt));

    if (!prevActiveId) {
      state.activeMemoId = resolveDefaultMemoId(serverLastId, state.memos, state.session.user_id);
      state.lastOpenedAt = serverOpenedAt || state.lastOpenedAt;
      state.filter = resolveInitialFilter(state.activeMemoId, state.memos, state.session.user_id);
    } else if (serverIsNewer && serverLastId && serverLastId !== prevActiveId) {
      const resolved = resolveDefaultMemoId(serverLastId, state.memos, state.session.user_id);
      if (resolved && resolved !== prevActiveId) {
        state.activeMemoId = resolved;
        state.lastOpenedAt = serverOpenedAt;
        state.filter = resolveInitialFilter(state.activeMemoId, state.memos, state.session.user_id);
        if (isInitial || !silent) {
          showToast('別端末で最後に開いていたメモに同期しました');
        }
      }
    } else if (!state.memos.some((m) => m.memo_id === state.activeMemoId)) {
      state.activeMemoId = resolveDefaultMemoId(serverLastId, state.memos, state.session.user_id);
    }

    saveUserCache(state.session.user_id);
    renderFilterTabs();
    renderMemoList();
    renderEditor();
    setSaveStatus('同期済み ✓', 'saved');
  } catch (err) {
    setSaveStatus('オフライン / 同期失敗', 'error');
    if (!silent) {
      showToast('同期できませんでした: ' + err.message);
    }
  }
}

/* ============================================================================
 * 6. メモ操作（選択・新規・自動保存・ピン留め・削除・コピー）
 * ============================================================================ */

async function selectMemo(memoId, { recordLastOpened = true } = {}) {
  if (state.dirty) {
    await flushSave();
  }
  state.activeMemoId = memoId;
  state.viewMode = 'edit';
  closeMobileSidebar();
  renderMemoList();
  renderEditor();

  const memo = getActiveMemo();
  if (recordLastOpened && memo && !memo.archived && state.session) {
    const now = new Date().toISOString();
    state.lastOpenedAt = now;
    saveUserCache(state.session.user_id);
    apiRequest({
      action: 'setLastMemo',
      user_id: state.session.user_id,
      last_memo_id: memoId,
      last_opened_at: now,
    }).catch(() => {});
  }
}

async function createNewMemo() {
  if (!state.session) return;
  if (state.dirty) {
    await flushSave();
  }

  state.filter = 'mine';
  state.searchQuery = '';
  el.searchInput.value = '';
  el.searchClearBtn.classList.add('hidden');
  renderFilterTabs();

  const now = new Date().toISOString();
  const tempId = 'memo_' + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
  const newMemo = {
    memo_id: tempId,
    owner_id: state.session.user_id,
    owner_name: state.session.display_name,
    user_memo_no: '',
    revision: 0,
    title: '',
    content: '',
    pinned: false,
    archived: false,
    is_private: false,
    created_at: now,
    updated_at: now,
  };

  state.memos = sortMemos([newMemo, ...state.memos]);
  state.activeMemoId = tempId;
  state.lastOpenedAt = now;
  state.viewMode = 'edit';
  saveUserCache(state.session.user_id);

  closeMobileSidebar();
  renderMemoList();
  renderEditor();
  el.memoTitleInput.focus();

  setSaveStatus('作成中...', 'saving');
  try {
    const res = await apiRequest({
      action: 'saveMemo',
      user_id: state.session.user_id,
      memo: newMemo,
    });
    if (res.ok && res.memo) {
      replaceMemoInState(res.memo);
      renderMemoList();
      renderEditor();
      apiRequest({
        action: 'setLastMemo',
        user_id: state.session.user_id,
        last_memo_id: res.memo.memo_id,
        last_opened_at: now,
      }).catch(() => {});
      setSaveStatus('保存済み ✓', 'saved');
    }
  } catch (_) {
    setSaveStatus('未同期（ローカル保持中）', 'error');
  }
}

function scheduleAutoSave() {
  const memo = getActiveMemo();
  if (!memo) return;

  memo.title = el.memoTitleInput.value;
  memo.content = el.memoContentInput.value;
  state.dirty = true;
  updateCharCountAndChecklistBadge(memo.content);
  renderMemoList();
  if (state.session) saveUserCache(state.session.user_id);

  setSaveStatus('未保存...', '');
  if (state.saveTimer) clearTimeout(state.saveTimer);
  state.saveTimer = setTimeout(() => {
    flushSave();
  }, 1100);
}

async function flushSave({ force = false } = {}) {
  if (state.saveTimer) {
    clearTimeout(state.saveTimer);
    state.saveTimer = null;
  }
  const memo = getActiveMemo();
  if (!memo || !state.session) return true;
  if (!state.dirty && !force) return true;

  // 保存実行中に新しい保存（ゴミ箱移動・追記等）が来た場合は捨てずに完了を待ってから連続実行する
  if (state.isSaving && state.savePromise) {
    state.dirty = true;
    if (force) state.pendingForce = true;
    return await state.savePromise;
  }

  state.isSaving = true;
  state.pendingForce = Boolean(force);

  const run = (async () => {
    let lastSucceeded = true;
    try {
      while (state.dirty || state.pendingForce) {
        const currentMemo = getActiveMemo();
        if (!currentMemo || !state.session) break;
        const useForce = state.pendingForce;
        state.dirty = false;
        state.pendingForce = false;

        setSaveStatus('保存中...', 'saving');
        const payloadMemo = {
          memo_id: currentMemo.memo_id,
          user_memo_no: currentMemo.user_memo_no || '',
          title: currentMemo.title,
          content: currentMemo.content,
          pinned: Boolean(currentMemo.pinned),
          archived: Boolean(currentMemo.archived),
          is_private: Boolean(currentMemo.is_private),
          base_revision: Number(currentMemo.revision) || 0,
          base_updated_at: currentMemo.updated_at || '',
          force: useForce,
        };

        lastSucceeded = false;
        try {
          const res = await apiRequest({
            action: 'saveMemo',
            user_id: state.session.user_id,
            memo: payloadMemo,
          });

          if (res.ok && res.memo) {
            lastSucceeded = true;
            const latest = getActiveMemo();
            if (latest && latest.memo_id === res.memo.memo_id) {
              latest.updated_at = res.memo.updated_at;
              latest.created_at = res.memo.created_at;
              latest.owner_id = res.memo.owner_id;
              latest.owner_name = res.memo.owner_name || latest.owner_name;
              latest.is_private = Boolean(res.memo.is_private);
              latest.user_memo_no = res.memo.user_memo_no || latest.user_memo_no || '';
              latest.revision = Number(res.memo.revision) || latest.revision || 1;
            } else {
              replaceMemoInState(res.memo);
            }
            state.memos = sortMemos(state.memos);
            saveUserCache(state.session.user_id);
            renderMemoList();
            if (latest && latest.memo_id === res.memo.memo_id) {
              el.memoUpdatedAt.textContent = '更新: ' + formatDateTime(res.memo.updated_at);
              if (latest.user_memo_no) {
                el.memoNoBadge.textContent = '#' + latest.user_memo_no;
                el.memoNoBadge.classList.remove('hidden');
              }
            }
            setSaveStatus(state.dirty ? '未保存...' : '保存済み ✓', state.dirty ? '' : 'saved');
          } else if (res.error === 'CONFLICT' && res.server_memo) {
            openConflictModal(currentMemo, res.server_memo);
            setSaveStatus('更新競合あり', 'error');
            break;
          } else {
            state.dirty = true;
            setSaveStatus('保存エラー', 'error');
            break;
          }
        } catch (_) {
          state.dirty = true;
          setSaveStatus('オフライン（ローカル保存済）', 'error');
          break;
        }
      }
    } finally {
      state.isSaving = false;
      state.savePromise = null;
      state.pendingForce = false;
    }
    return lastSucceeded;
  })();

  state.savePromise = run;
  return await run;
}

function replaceMemoInState(updatedMemo) {
  const idx = state.memos.findIndex((m) => m.memo_id === updatedMemo.memo_id);
  if (idx >= 0) {
    state.memos[idx] = updatedMemo;
  } else {
    state.memos.unshift(updatedMemo);
  }
  state.memos = sortMemos(state.memos);
  if (state.session) saveUserCache(state.session.user_id);
}

async function togglePin() {
  const memo = getActiveMemo();
  if (!memo || memo.archived) return;
  memo.pinned = !memo.pinned;
  state.dirty = true;
  state.memos = sortMemos(state.memos);
  renderMemoList();
  renderEditorToolbar(memo);
  showToast(memo.pinned ? '★ ピン留めしました' : 'ピン留めを解除しました');
  await flushSave();
}

async function togglePrivacy() {
  const memo = getActiveMemo();
  if (!memo || memo.archived || !state.session) return;
  if (memo.owner_id !== state.session.user_id) return;

  memo.is_private = !memo.is_private;
  state.dirty = true;

  // 「全員」タブ表示中に自分のみへ切り替えた場合は「自分」タブへ自動移動
  if (memo.is_private && state.filter === 'all') {
    state.filter = 'mine';
    renderFilterTabs();
  }

  renderMemoList();
  renderEditorToolbar(memo);
  showToast(memo.is_private ? '🔒 自分のみの非公開にしました' : '🌐 全員に共有しました');
  await flushSave();
}

async function archiveCurrentMemo() {
  const memo = getActiveMemo();
  if (!memo) return;
  const prevArchived = memo.archived;
  const prevPinned = memo.pinned;
  memo.archived = true;
  memo.pinned = false;
  state.dirty = true;
  // ゴミ箱移動は確実にスプシへ反映（直前の保存完了を待機して送信）
  const saved = await flushSave({ force: true });
  if (!saved) {
    memo.archived = prevArchived;
    memo.pinned = prevPinned;
    showToast('ゴミ箱移動の同期に失敗しました。通信状況を確認してください');
    return;
  }

  const nextId = resolveDefaultMemoId(null, state.memos, state.session ? state.session.user_id : '');
  state.activeMemoId = nextId;
  renderMemoList();
  renderEditor();
  showToast('ゴミ箱へ移動しました');

  if (nextId && state.session) {
    const now = new Date().toISOString();
    state.lastOpenedAt = now;
    saveUserCache(state.session.user_id);
    apiRequest({
      action: 'setLastMemo',
      user_id: state.session.user_id,
      last_memo_id: nextId,
      last_opened_at: now,
    }).catch(() => {});
  }
}

async function restoreCurrentMemo() {
  const memo = getActiveMemo();
  if (!memo) return;
  memo.archived = false;
  state.dirty = true;
  const saved = await flushSave({ force: true });
  if (!saved) {
    memo.archived = true;
    showToast('復元の同期に失敗しました。通信状況を確認してください');
    return;
  }

  state.filter =
    state.session && memo.owner_id === state.session.user_id ? 'mine' : 'all';
  renderFilterTabs();
  renderMemoList();
  renderEditor();
  showToast('メモを元に戻しました');
}

async function deleteCurrentMemoForever() {
  const memo = getActiveMemo();
  if (!memo || !state.session) return;
  if (!confirm(`「${memo.title || '無題のメモ'}」を完全に削除しますか？この操作は取り消せません。`)) {
    return;
  }

  setSaveStatus('削除中...', 'saving');
  try {
    const res = await apiRequest({
      action: 'deleteMemoPermanent',
      user_id: state.session.user_id,
      memo_id: memo.memo_id,
    });
    if (res.ok) {
      state.memos = state.memos.filter((m) => m.memo_id !== memo.memo_id);
      const trashList = state.memos.filter((m) => m.archived);
      state.activeMemoId = trashList.length > 0 ? trashList[0].memo_id : null;
      saveUserCache(state.session.user_id);
      renderMemoList();
      renderEditor();
      setSaveStatus('削除しました', 'saved');
      showToast('メモを完全に削除しました');
    }
  } catch (err) {
    setSaveStatus('削除エラー', 'error');
    showToast('削除に失敗しました: ' + err.message);
  }
}

async function copyFullMemo() {
  const memo = getActiveMemo();
  if (!memo) return;
  const text = [memo.title, memo.content].filter(Boolean).join('\n\n');
  await copyToClipboard(text, 'メモ全文をコピーしました');
}

async function copyToClipboard(text, message) {
  try {
    await navigator.clipboard.writeText(text);
    showToast(message);
  } catch (_) {
    const ta = document.createElement('textarea');
    ta.value = text;
    document.body.appendChild(ta);
    ta.select();
    document.execCommand('copy');
    document.body.removeChild(ta);
    showToast(message);
  }
}

/* ============================================================================
 * 7. チェックリスト編集＆インタラクティブチェック操作
 * ============================================================================ */

function insertChecklistLine() {
  const memo = getActiveMemo();
  if (!memo || memo.archived) return;
  if (state.viewMode !== 'edit') {
    state.viewMode = 'edit';
    renderEditor();
  }

  const ta = el.memoContentInput;
  const start = ta.selectionStart;
  const end = ta.selectionEnd;
  const val = ta.value;
  const needNewline = start > 0 && val[start - 1] !== '\n';
  const insertText = (needNewline ? '\n' : '') + '- [ ] ';

  ta.value = val.slice(0, start) + insertText + val.slice(end);
  const newPos = start + insertText.length;
  ta.setSelectionRange(newPos, newPos);
  ta.focus();
  scheduleAutoSave();
}

function handleTextareaKeydown(e) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    const ta = el.memoContentInput;
    const pos = ta.selectionStart;
    if (pos !== ta.selectionEnd) return;

    const lineStart = ta.value.lastIndexOf('\n', pos - 1) + 1;
    const currentLine = ta.value.slice(lineStart, pos);
    const match = currentLine.match(/^(\s*-\s+\[[ xX]\]\s+)(.*)$/);
    if (!match) return;

    e.preventDefault();
    if (match[2].trim() === '') {
      ta.value = ta.value.slice(0, lineStart) + ta.value.slice(pos);
      ta.setSelectionRange(lineStart, lineStart);
    } else {
      const nextPrefix = '\n' + match[1].replace(/\[[xX]\]/, '[ ]');
      ta.value = ta.value.slice(0, pos) + nextPrefix + ta.value.slice(pos);
      const newPos = pos + nextPrefix.length;
      ta.setSelectionRange(newPos, newPos);
    }
    scheduleAutoSave();
  }
}

function countChecklistStats(content) {
  const lines = String(content || '').split('\n');
  let total = 0;
  let done = 0;
  for (const line of lines) {
    const m = line.match(/^\s*-\s+\[([ xX])\]\s*/);
    if (m) {
      total++;
      if (m[1].toLowerCase() === 'x') done++;
    }
  }
  return { total, done };
}

function renderInteractiveView(memo) {
  el.memoInteractiveView.innerHTML = '';
  const lines = String(memo.content || '').split('\n');

  if (!memo.content.trim()) {
    el.memoInteractiveView.innerHTML =
      '<div class="memo-list-empty">本文がまだありません。「編集に戻る」から入力してください。</div>';
    return;
  }

  lines.forEach((rawLine, index) => {
    if (rawLine.trim() === '') {
      const blank = document.createElement('div');
      blank.className = 'iv-blank';
      el.memoInteractiveView.appendChild(blank);
      return;
    }

    const row = document.createElement('div');
    row.className = 'iv-line';

    const checkMatch = rawLine.match(/^(\s*-\s+\[)([ xX])(\]\s*)(.*)$/);
    if (checkMatch) {
      const isChecked = checkMatch[2].toLowerCase() === 'x';
      const label = document.createElement('label');
      label.className = 'iv-checkbox-wrap';

      const cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.className = 'iv-checkbox';
      cb.checked = isChecked;
      cb.disabled = Boolean(memo.archived);
      cb.addEventListener('change', () => {
        const updatedLines = String(memo.content || '').split('\n');
        updatedLines[index] = checkMatch[1] + (cb.checked ? 'x' : ' ') + checkMatch[3] + checkMatch[4];
        memo.content = updatedLines.join('\n');
        el.memoContentInput.value = memo.content;
        state.dirty = true;
        updateCharCountAndChecklistBadge(memo.content);
        renderInteractiveView(memo);
        renderMemoList();
        if (state.session) saveUserCache(state.session.user_id);
        if (state.saveTimer) clearTimeout(state.saveTimer);
        state.saveTimer = setTimeout(() => flushSave(), 600);
      });

      const span = document.createElement('span');
      span.className = 'iv-text' + (isChecked ? ' checked' : '');
      appendLinkifiedText(span, checkMatch[4]);

      label.appendChild(cb);
      label.appendChild(span);
      row.appendChild(label);

      row.appendChild(createLineCopyButton(checkMatch[4]));
    } else {
      const span = document.createElement('span');
      const isHeading = /^【.+】$/.test(rawLine.trim()) || /^#+\s+/.test(rawLine.trim());
      span.className = 'iv-text' + (isHeading ? ' iv-heading' : '');
      const cleanText = rawLine.replace(/^#+\s+/, '');
      appendLinkifiedText(span, cleanText);
      row.appendChild(span);

      row.appendChild(createLineCopyButton(cleanText));
    }

    el.memoInteractiveView.appendChild(row);
  });
}

function createLineCopyButton(text) {
  const btn = document.createElement('button');
  btn.type = 'button';
  btn.className = 'iv-copy-line';
  btn.textContent = 'コピー';
  btn.addEventListener('click', (e) => {
    e.stopPropagation();
    copyToClipboard(text, '1行コピーしました');
  });
  return btn;
}

function appendLinkifiedText(container, text) {
  const urlRegex = /(https?:\/\/[^\s]+)/g;
  let lastIdx = 0;
  let match;
  while ((match = urlRegex.exec(text)) !== null) {
    if (match.index > lastIdx) {
      container.appendChild(document.createTextNode(text.slice(lastIdx, match.index)));
    }
    const a = document.createElement('a');
    a.href = match[0];
    a.textContent = match[0];
    a.target = '_blank';
    a.rel = 'noopener noreferrer';
    a.addEventListener('click', (e) => e.stopPropagation());
    container.appendChild(a);
    lastIdx = match.index + match[0].length;
  }
  if (lastIdx < text.length) {
    container.appendChild(document.createTextNode(text.slice(lastIdx)));
  }
}

/* ============================================================================
 * 8. 画面描画
 * ============================================================================ */

function renderFilterTabs() {
  el.filterTabs.forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.filter === state.filter);
  });
}

function getPoolByFilter(filterName) {
  const userId = state.session ? state.session.user_id : '';
  if (filterName === 'trash') return state.memos.filter((m) => m.archived);
  if (filterName === 'all') return state.memos.filter((m) => !m.archived && !m.is_private);
  return state.memos.filter((m) => !m.archived && m.owner_id === userId);
}

function renderMemoList() {
  const myMemos = getPoolByFilter('mine');
  const allMemos = getPoolByFilter('all');
  const trashMemos = getPoolByFilter('trash');

  el.mineCount.textContent = String(myMemos.length);
  el.allCount.textContent = String(allMemos.length);
  el.trashCount.textContent = String(trashMemos.length);

  const source = getPoolByFilter(state.filter);
  const q = state.searchQuery.trim().toLowerCase();
  const filtered = q
    ? source.filter(
        (m) =>
          (m.title || '').toLowerCase().includes(q) ||
          (m.content || '').toLowerCase().includes(q) ||
          (m.owner_name || '').toLowerCase().includes(q) ||
          ('#' + (m.user_memo_no || '')).toLowerCase().includes(q)
      )
    : source;

  el.memoList.innerHTML = '';
  if (filtered.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'memo-list-empty';
    empty.textContent = q
      ? `「${state.searchQuery}」に一致するメモはありません`
      : state.filter === 'trash'
        ? 'ゴミ箱は空です'
        : state.filter === 'mine'
          ? '自分のメモはまだありません（「全員」タブで他メンバーのメモも見られます）'
          : 'まだメモがありません';
    el.memoList.appendChild(empty);
    return;
  }

  filtered.forEach((m) => {
    const item = document.createElement('button');
    item.type = 'button';
    item.className = 'memo-item' + (m.memo_id === state.activeMemoId ? ' active' : '');
    item.setAttribute('role', 'listitem');

    const top = document.createElement('div');
    top.className = 'memo-item-top';

    if (m.pinned && !m.archived) {
      const pin = document.createElement('span');
      pin.className = 'memo-item-pin';
      pin.textContent = '★';
      top.appendChild(pin);
    }

    if (m.is_private) {
      const lock = document.createElement('span');
      lock.className = 'memo-item-lock';
      lock.title = '自分のみ（非公開）';
      lock.innerHTML =
        '<svg viewBox="0 0 24 24" width="13" height="13" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>';
      top.appendChild(lock);
    }

    if (m.user_memo_no) {
      const noBadge = document.createElement('span');
      noBadge.className = 'memo-no-badge';
      noBadge.textContent = '#' + m.user_memo_no;
      top.appendChild(noBadge);
    }

    const title = document.createElement('span');
    title.className = 'memo-item-title';
    title.textContent = m.title.trim() || '無題のメモ';
    top.appendChild(title);

    // 「全員」タブ・ゴミ箱では誰のメモか分かる持ち主バッジを表示
    if (state.filter !== 'mine' && m.owner_name) {
      const ownerPill = document.createElement('span');
      ownerPill.className = 'owner-pill';
      ownerPill.textContent = m.owner_name;
      top.appendChild(ownerPill);
    }

    const snippet = document.createElement('div');
    snippet.className = 'memo-item-snippet';
    const firstLine =
      String(m.content || '')
        .split('\n')
        .map((l) => l.trim())
        .find((l) => l.length > 0) || '本文なし';
    snippet.textContent = firstLine;

    const meta = document.createElement('div');
    meta.className = 'memo-item-meta';

    const dateSpan = document.createElement('span');
    dateSpan.textContent = formatShortDate(m.updated_at);
    meta.appendChild(dateSpan);

    const stats = countChecklistStats(m.content);
    if (stats.total > 0) {
      const checkSpan = document.createElement('span');
      checkSpan.textContent = `☑ ${stats.done}/${stats.total}`;
      meta.appendChild(checkSpan);
    }

    item.appendChild(top);
    item.appendChild(snippet);
    item.appendChild(meta);
    item.addEventListener('click', () => selectMemo(m.memo_id));
    el.memoList.appendChild(item);
  });
}

function renderEditor() {
  const memo = getActiveMemo();
  if (!memo) {
    el.editorContainer.classList.add('hidden');
    el.editorActions.classList.add('hidden');
    el.trashBanner.classList.add('hidden');
    el.emptyEditorState.classList.remove('hidden');
    return;
  }

  el.emptyEditorState.classList.add('hidden');
  el.editorContainer.classList.remove('hidden');
  el.editorActions.classList.remove('hidden');
  el.trashBanner.classList.toggle('hidden', !memo.archived);

  el.memoTitleInput.value = memo.title || '';
  el.memoContentInput.value = memo.content || '';
  el.memoTitleInput.readOnly = Boolean(memo.archived);
  el.memoContentInput.readOnly = Boolean(memo.archived);

  if (memo.user_memo_no) {
    el.memoNoBadge.textContent = '#' + memo.user_memo_no;
    el.memoNoBadge.classList.remove('hidden');
  } else {
    el.memoNoBadge.classList.add('hidden');
  }

  if (memo.owner_name) {
    el.memoOwnerBadge.textContent = memo.owner_name;
    el.memoOwnerBadge.classList.remove('hidden');
  } else {
    el.memoOwnerBadge.classList.add('hidden');
  }

  el.memoUpdatedAt.textContent = memo.updated_at
    ? '更新: ' + formatDateTime(memo.updated_at)
    : '新規メモ';

  updateCharCountAndChecklistBadge(memo.content);
  renderEditorToolbar(memo);

  if (state.viewMode === 'interactive') {
    el.memoContentInput.classList.add('hidden');
    el.memoInteractiveView.classList.remove('hidden');
    renderInteractiveView(memo);
  } else {
    el.memoInteractiveView.classList.add('hidden');
    el.memoContentInput.classList.remove('hidden');
  }
}

function renderEditorToolbar(memo) {
  const isInteractive = state.viewMode === 'interactive';
  el.modeToggleBtn.classList.toggle('active', isInteractive);
  el.modeToggleLabel.textContent = isInteractive ? '編集に戻る' : 'チェック操作';

  const isOwner = Boolean(state.session && memo.owner_id === state.session.user_id);
  const showPrivacy = isOwner && !memo.archived;
  el.privacyBtn.classList.toggle('hidden', !showPrivacy);
  if (showPrivacy) {
    const isPriv = Boolean(memo.is_private);
    el.privacyBtn.classList.toggle('is-private', isPriv);
    el.privacyBtn.setAttribute('aria-pressed', String(isPriv));
    el.privacyLabel.textContent = isPriv ? '自分のみ' : '共有中';
    el.privacyIconShared.classList.toggle('hidden', isPriv);
    el.privacyIconPrivate.classList.toggle('hidden', !isPriv);
  }

  el.pinBtn.classList.toggle('active-star', Boolean(memo.pinned));
  el.pinBtn.setAttribute('aria-pressed', String(Boolean(memo.pinned)));
  el.pinBtn.classList.toggle('hidden', Boolean(memo.archived));
  el.insertCheckBtn.classList.toggle('hidden', Boolean(memo.archived));
  el.archiveBtn.classList.toggle('hidden', Boolean(memo.archived));
}

function updateCharCountAndChecklistBadge(content) {
  const len = String(content || '').replace(/\n/g, '').length;
  el.memoCharCount.textContent = `${len}文字`;
  const stats = countChecklistStats(content);
  if (stats.total > 0) {
    el.checklistProgress.textContent = `${stats.done}/${stats.total}`;
    el.checklistProgress.classList.remove('hidden');
  } else {
    el.checklistProgress.classList.add('hidden');
  }
}

function setSaveStatus(text, cls) {
  el.saveStatus.textContent = text;
  el.saveStatus.className = 'save-status' + (cls ? ' ' + cls : '');
}

/* ============================================================================
 * 9. 設定モーダル・競合モーダル・テーマ・トースト
 * ============================================================================ */

function openSettingsModal() {
  el.apiUrlInput.value = getConfiguredApiUrl();
  el.apiTestResult.classList.add('hidden');
  el.settingsModal.classList.remove('hidden');
  el.apiUrlInput.focus();
}

function closeSettingsModal() {
  el.settingsModal.classList.add('hidden');
}

async function handleTestApiUrl() {
  const url = el.apiUrlInput.value.trim();
  if (!url) {
    showApiTestResult(false, 'URLを入力してください（空のまま保存するとデモモードになります）。');
    return;
  }
  el.testApiBtn.disabled = true;
  el.testApiBtn.textContent = 'テスト中...';
  try {
    const res = await callGasApi(url, { action: 'ping' });
    if (res && res.ok) {
      showApiTestResult(true, '接続成功！スプレッドシートAPIと正常に通信できました。');
    } else {
      showApiTestResult(false, '応答エラー: ' + (res && res.error ? res.error : '不明なエラー'));
    }
  } catch (err) {
    showApiTestResult(false, '接続失敗: ' + err.message);
  } finally {
    el.testApiBtn.disabled = false;
    el.testApiBtn.textContent = '接続テスト';
  }
}

function showApiTestResult(ok, msg) {
  el.apiTestResult.textContent = msg;
  el.apiTestResult.className = 'api-test-result ' + (ok ? 'ok' : 'ng');
  el.apiTestResult.classList.remove('hidden');
}

async function applyApiUrl(newUrl) {
  const trimmed = String(newUrl || '').trim();
  localStorage.setItem(STORAGE_KEYS.API_URL, trimmed);
  saveSession(null);
  state.session = null;
  state.memos = [];
  state.activeMemoId = null;
  closeSettingsModal();
  showToast(trimmed ? 'スプレッドシートAPIに切り替えました' : 'デモモードに切り替えました');
  await showAuthView();
}

function openConflictModal(localMemo, serverMemo) {
  state.conflictContext = { localMemo, serverMemo };
  el.conflictServerPreview.textContent =
    `【${serverMemo.title || '無題'}】\n${serverMemo.content || '(本文なし)'}`;
  el.conflictModal.classList.remove('hidden');
}

function closeConflictModal() {
  el.conflictModal.classList.add('hidden');
  state.conflictContext = null;
}

function applySavedTheme() {
  const saved = localStorage.getItem(STORAGE_KEYS.THEME);
  const preferDark =
    saved === 'dark' ||
    (!saved && window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
  document.documentElement.dataset.theme = preferDark ? 'dark' : 'light';
}

function toggleTheme() {
  const next = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
  document.documentElement.dataset.theme = next;
  localStorage.setItem(STORAGE_KEYS.THEME, next);
}

function openMobileSidebar() {
  el.sidebar.classList.add('open');
  el.sidebarBackdrop.classList.remove('hidden');
}

function closeMobileSidebar() {
  el.sidebar.classList.remove('open');
  el.sidebarBackdrop.classList.add('hidden');
}

function showFormError(targetEl, msg) {
  targetEl.textContent = msg;
  targetEl.classList.remove('hidden');
}

function showToast(msg) {
  el.toast.textContent = msg;
  el.toast.classList.remove('hidden');
  if (state.toastTimer) clearTimeout(state.toastTimer);
  state.toastTimer = setTimeout(() => {
    el.toast.classList.add('hidden');
  }, 2600);
}

function translateError(code) {
  const map = {
    USER_NOT_FOUND: '選択されたユーザーが見つかりません。',
    DUPLICATE_DISPLAY_NAME: '同じ表示名のユーザーが既に存在します。',
    INVALID_DISPLAY_NAME: '表示名を1〜30文字で入力してください。',
  };
  return map[code] || `エラーが発生しました (${code})`;
}

function formatDateTime(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (isNaN(d.getTime())) return iso;
  const pad = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}/${pad(d.getMonth() + 1)}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function formatShortDate(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (isNaN(d.getTime())) return '';
  const now = new Date();
  const pad = (n) => String(n).padStart(2, '0');
  if (d.toDateString() === now.toDateString()) {
    return `${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }
  return `${d.getMonth() + 1}/${d.getDate()}`;
}

/* ============================================================================
 * 10. イベント登録
 * ============================================================================ */

function bindEvents() {
  el.authTabs.forEach((tab) => {
    tab.addEventListener('click', () => {
      const mode = tab.dataset.authTab;
      el.authTabs.forEach((t) => {
        const active = t.dataset.authTab === mode;
        t.classList.toggle('active', active);
        t.setAttribute('aria-selected', String(active));
      });
      el.loginForm.classList.toggle('hidden', mode !== 'login');
      el.registerForm.classList.toggle('hidden', mode !== 'register');
    });
  });

  el.regSwatches.forEach((sw) => {
    sw.addEventListener('click', () => {
      state.selectedRegColor = sw.dataset.color;
      el.regSwatches.forEach((s) => s.classList.toggle('active', s === sw));
    });
  });

  el.registerForm.addEventListener('submit', handleRegisterSubmit);
  el.openApiConfigFromAuth.addEventListener('click', openSettingsModal);

  el.mobileMenuBtn.addEventListener('click', openMobileSidebar);
  el.sidebarBackdrop.addEventListener('click', closeMobileSidebar);
  el.themeToggleBtn.addEventListener('click', toggleTheme);
  el.settingsBtn.addEventListener('click', openSettingsModal);
  el.newMemoBtn.addEventListener('click', createNewMemo);
  el.emptyNewMemoBtn.addEventListener('click', createNewMemo);
  el.syncNowBtn.addEventListener('click', () => syncWithServer({ silent: false }));

  const switchUserHandler = async () => {
    if (state.dirty) await flushSave();
    saveSession(null);
    state.session = null;
    closeMobileSidebar();
    await showAuthView();
  };
  el.switchUserBtn.addEventListener('click', switchUserHandler);
  el.userBadgeBtn.addEventListener('click', switchUserHandler);

  el.searchInput.addEventListener('input', () => {
    state.searchQuery = el.searchInput.value;
    el.searchClearBtn.classList.toggle('hidden', !state.searchQuery);
    renderMemoList();
  });
  el.searchClearBtn.addEventListener('click', () => {
    state.searchQuery = '';
    el.searchInput.value = '';
    el.searchClearBtn.classList.add('hidden');
    renderMemoList();
    el.searchInput.focus();
  });

  el.filterTabs.forEach((btn) => {
    btn.addEventListener('click', async () => {
      if (state.dirty) await flushSave();
      state.filter = btn.dataset.filter;
      renderFilterTabs();
      const pool = getPoolByFilter(state.filter);
      if (!pool.some((m) => m.memo_id === state.activeMemoId)) {
        state.activeMemoId = pool.length > 0 ? pool[0].memo_id : null;
      }
      renderMemoList();
      renderEditor();
    });
  });

  el.memoTitleInput.addEventListener('input', scheduleAutoSave);
  el.memoContentInput.addEventListener('input', scheduleAutoSave);
  el.memoContentInput.addEventListener('keydown', handleTextareaKeydown);

  el.modeToggleBtn.addEventListener('click', () => {
    state.viewMode = state.viewMode === 'edit' ? 'interactive' : 'edit';
    renderEditor();
  });
  el.privacyBtn.addEventListener('click', togglePrivacy);
  el.insertCheckBtn.addEventListener('click', insertChecklistLine);
  el.pinBtn.addEventListener('click', togglePin);
  el.copyBtn.addEventListener('click', copyFullMemo);
  el.archiveBtn.addEventListener('click', archiveCurrentMemo);
  el.restoreMemoBtn.addEventListener('click', restoreCurrentMemo);
  el.deleteForeverBtn.addEventListener('click', deleteCurrentMemoForever);

  el.closeSettingsModal.addEventListener('click', closeSettingsModal);
  el.settingsModal.addEventListener('click', (e) => {
    if (e.target === el.settingsModal) closeSettingsModal();
  });
  el.testApiBtn.addEventListener('click', handleTestApiUrl);
  el.useDemoModeBtn.addEventListener('click', () => applyApiUrl(''));
  el.saveApiUrlBtn.addEventListener('click', () => applyApiUrl(el.apiUrlInput.value));

  el.conflictKeepServer.addEventListener('click', () => {
    if (state.conflictContext) {
      replaceMemoInState(state.conflictContext.serverMemo);
      state.dirty = false;
      renderMemoList();
      renderEditor();
      setSaveStatus('最新内容を読み込みました ✓', 'saved');
    }
    closeConflictModal();
  });
  el.conflictForceLocal.addEventListener('click', async () => {
    closeConflictModal();
    state.dirty = true;
    await flushSave({ force: true });
  });

  document.addEventListener('keydown', (e) => {
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 's') {
      if (!el.appView.classList.contains('hidden')) {
        e.preventDefault();
        flushSave();
      }
    }
  });

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden' && state.dirty) {
      flushSave();
    }
  });
}

initApp();
