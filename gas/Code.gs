/**
 * 共有メモ帳・備忘録アプリ — Google Apps Script Web API バックエンド
 * （基本は全員共有・メモごとに「自分のみ非公開」切替可・パスコード不要・最終オープンメモをユーザー別記憶）
 *
 * 【更新デプロイ手順】
 * 1. Apps Script エディタの Code.gs をこの内容で上書きして保存
 * 2. 右上「デプロイ」→「デプロイを管理」→ 右上の鉛筆アイコン（編集）
 * 3. バージョンを「新バージョン」に変更して「デプロイ」をクリック
 *    ※ 既存のウェブアプリURL（/exec）のまま即反映されます！
 *    ※ 既存Memosシートへの is_private 列追加も自動で行われます。
 */

const SHEET_USERS = 'Users';
const SHEET_MEMOS = 'Memos';

const USER_HEADERS = [
  'user_id',
  'display_name',
  'passcode',
  'last_memo_id',
  'last_opened_at',
  'avatar_color',
  'updated_at',
];

const MEMO_HEADERS = [
  'memo_id',
  'owner_id',
  'title',
  'content',
  'pinned',
  'archived',
  'created_at',
  'updated_at',
  'is_private',
];

/**
 * 初回セットアップ用関数（既存シートがある場合はそのまま活かし、不足列のみ補完します）
 */
function setupSheets() {
  const ss = SpreadsheetApp.getActiveSpreadsheet();

  // Users シート
  let usersSheet = ss.getSheetByName(SHEET_USERS);
  if (!usersSheet) {
    usersSheet = ss.insertSheet(SHEET_USERS);
  }
  if (usersSheet.getLastRow() === 0) {
    usersSheet.appendRow(USER_HEADERS);
    formatHeaderRow_(usersSheet, USER_HEADERS.length, '#1e293b');
    usersSheet.getRange('A:E').setNumberFormat('@');
    usersSheet.setColumnWidths(1, 7, 150);
  }

  // Memos シート
  let memosSheet = ss.getSheetByName(SHEET_MEMOS);
  if (!memosSheet) {
    memosSheet = ss.insertSheet(SHEET_MEMOS);
  }
  if (memosSheet.getLastRow() === 0) {
    memosSheet.appendRow(MEMO_HEADERS);
    formatHeaderRow_(memosSheet, MEMO_HEADERS.length, '#0f766e');
    memosSheet.getRange('A:B').setNumberFormat('@');
    memosSheet.setColumnWidth(1, 160);
    memosSheet.setColumnWidth(2, 130);
    memosSheet.setColumnWidth(3, 240);
    memosSheet.setColumnWidth(4, 480);
    memosSheet.setColumnWidth(5, 80);
    memosSheet.setColumnWidth(6, 90);
    memosSheet.setColumnWidth(7, 190);
    memosSheet.setColumnWidth(8, 190);
    memosSheet.setColumnWidth(9, 100);
  } else {
    ensureMemoSchema_(memosSheet);
  }

  if (usersSheet.getLastRow() === 1) {
    const now = new Date().toISOString();
    const memoId = generateId_('memo');

    usersSheet.appendRow(['user_a', 'メイン用', '', memoId, now, '#0f766e', now]);

    memosSheet.appendRow([
      memoId,
      'user_a',
      'はじめに（共有備忘録の使い方）',
      [
        '基本は全員で共有できるメモ帳・備忘録です。',
        '',
        '【ポイント】',
        '- [x] メモは基本「全員に共有」で作成されます',
        '- [ ] 自分だけにしたいメモは右上の「共有中 / 自分のみ」ボタンで切替できます',
        '- [ ] 最後に開いたメモはユーザーごとに自動記憶されます',
      ].join('\n'),
      true,
      false,
      now,
      now,
      false,
    ]);
  }

  Logger.log('セットアップ完了: Users / Memos シートを確認してください。');
}

/**
 * 既存の Memos シートに is_private 列が無い場合は自動で9列目に追加する
 */
function ensureMemoSchema_(memosSheet) {
  const lastCol = memosSheet.getLastColumn();
  if (lastCol < 1 || memosSheet.getLastRow() < 1) return;
  const headers = memosSheet.getRange(1, 1, 1, lastCol).getValues()[0].map((h) => String(h).trim());
  if (headers.indexOf('is_private') === -1) {
    const newCol = lastCol + 1;
    const cell = memosSheet.getRange(1, newCol);
    cell
      .setValue('is_private')
      .setBackground('#0f766e')
      .setFontColor('#ffffff')
      .setFontWeight('bold')
      .setVerticalAlignment('middle');
    memosSheet.setColumnWidth(newCol, 100);
  }
}

function formatHeaderRow_(sheet, numCols, bgHex) {
  const headerRange = sheet.getRange(1, 1, 1, numCols);
  headerRange
    .setBackground(bgHex)
    .setFontColor('#ffffff')
    .setFontWeight('bold')
    .setVerticalAlignment('middle');
  sheet.setFrozenRows(1);
}

/**
 * GET リクエストハンドラ（疎通確認・ユーザー一覧取得用）
 */
function doGet(e) {
  try {
    const action = (e && e.parameter && e.parameter.action) || 'ping';
    if (action === 'ping') {
      return jsonResponse_({
        ok: true,
        service: 'shared-memo-sheet-api',
        version: '2.1.0',
        timestamp: new Date().toISOString(),
      });
    }
    if (action === 'listUsers') {
      return jsonResponse_(handleListUsers_());
    }
    return jsonResponse_({ ok: false, error: 'UNKNOWN_ACTION' });
  } catch (err) {
    return jsonResponse_({ ok: false, error: err.message || String(err) });
  }
}

/**
 * POST リクエストハンドラ
 */
function doPost(e) {
  try {
    const raw = (e && e.postData && e.postData.contents) || '{}';
    const payload = JSON.parse(raw);
    const action = payload.action;

    switch (action) {
      case 'ping':
        return jsonResponse_({
          ok: true,
          service: 'shared-memo-sheet-api',
          version: '2.1.0',
          timestamp: new Date().toISOString(),
        });
      case 'listUsers':
        return jsonResponse_(handleListUsers_());
      case 'registerUser':
        return jsonResponse_(withLock_(() => handleRegisterUser_(payload)));
      case 'selectUser':
      case 'login':
      case 'bootstrap':
        return jsonResponse_(handleBootstrap_(payload));
      case 'saveMemo':
        return jsonResponse_(withLock_(() => handleSaveMemo_(payload)));
      case 'setLastMemo':
        return jsonResponse_(withLock_(() => handleSetLastMemo_(payload)));
      case 'deleteMemoPermanent':
        return jsonResponse_(withLock_(() => handleDeleteMemoPermanent_(payload)));
      default:
        return jsonResponse_({ ok: false, error: 'UNKNOWN_ACTION' });
    }
  } catch (err) {
    return jsonResponse_({ ok: false, error: err.message || String(err) });
  }
}

/* ============================================================================
 * Action Handlers
 * ============================================================================ */

function handleListUsers_() {
  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTable_(usersSheet);
  const users = rows
    .filter((r) => String(r.user_id || '').trim() !== '')
    .map((r) => ({
      user_id: String(r.user_id).trim(),
      display_name: String(r.display_name || r.user_id).trim(),
      avatar_color: String(r.avatar_color || '#0f766e').trim(),
    }));
  return { ok: true, users };
}

function handleRegisterUser_(payload) {
  const displayName = String(payload.display_name || '').trim();
  const avatarColor = String(payload.avatar_color || '#0f766e').trim();

  if (!displayName || displayName.length > 30) {
    return { ok: false, error: 'INVALID_DISPLAY_NAME' };
  }

  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  ensureMemoSchema_(memosSheet);
  const existingUsers = readTable_(usersSheet);

  const duplicate = existingUsers.find(
    (u) => String(u.display_name || '').trim().toLowerCase() === displayName.toLowerCase()
  );
  if (duplicate) {
    return { ok: false, error: 'DUPLICATE_DISPLAY_NAME' };
  }

  const now = new Date().toISOString();
  const userId = generateId_('usr');

  let visibleMemos = getVisibleMemosForUser_(userId);
  let activeMemos = visibleMemos.filter((m) => !m.archived);
  let initialMemoId = activeMemos.length > 0 ? activeMemos[0].memo_id : '';

  if (!initialMemoId) {
    initialMemoId = generateId_('memo');
    const welcomeContent = [
      '基本は全員で共有できるメモ帳・備忘録です。',
      '',
      '- [ ] 自分だけにしたいメモは右上の「共有中 / 自分のみ」で切替できます',
      '- [ ] 備忘録やURLを書き留める',
    ].join('\n');

    memosSheet.appendRow([
      initialMemoId,
      userId,
      '最初の共有メモ',
      welcomeContent,
      false,
      false,
      now,
      now,
      false,
    ]);
  }

  usersSheet.appendRow([
    userId,
    displayName,
    '',
    initialMemoId,
    now,
    avatarColor,
    now,
  ]);

  visibleMemos = getVisibleMemosForUser_(userId);

  return {
    ok: true,
    user: {
      user_id: userId,
      display_name: displayName,
      avatar_color: avatarColor,
      last_memo_id: initialMemoId,
      last_opened_at: now,
    },
    memos: visibleMemos,
  };
}

function handleBootstrap_(payload) {
  const userId = String(payload.user_id || '').trim();
  const user = findUserById_(userId);
  if (!user) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const memos = getVisibleMemosForUser_(userId);
  return {
    ok: true,
    user,
    memos,
    server_time: new Date().toISOString(),
  };
}

function handleSaveMemo_(payload) {
  const userId = String(payload.user_id || '').trim();
  const user = findUserById_(userId);
  if (!user) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const memo = payload.memo || {};
  const memoId = String(memo.memo_id || '').trim() || generateId_('memo');
  const title = String(memo.title != null ? memo.title : '');
  const content = String(memo.content != null ? memo.content : '');
  const pinned = Boolean(memo.pinned);
  const archived = Boolean(memo.archived);
  const requestedPrivate = Boolean(memo.is_private);
  const baseUpdatedAt = String(memo.base_updated_at || '');
  const force = Boolean(memo.force);

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  ensureMemoSchema_(memosSheet);
  const rows = readTableWithRowIndex_(memosSheet);
  const existing = rows.find((r) => String(r.data.memo_id) === memoId);
  const now = new Date().toISOString();
  const userNameMap = buildUserNameMap_();

  if (existing) {
    const originalOwnerId = String(existing.data.owner_id || userId).trim();
    const existingPrivate = parseBool_(existing.data.is_private);

    // 他人の非公開メモは編集不可
    if (existingPrivate && originalOwnerId !== userId) {
      return { ok: false, error: 'FORBIDDEN' };
    }

    // 公開/非公開の切替は本来の持ち主のみ許可（他人が追記しても元の公開設定を維持）
    const nextPrivate = originalOwnerId === userId ? requestedPrivate : existingPrivate;

    const serverUpdatedAt = String(existing.data.updated_at || '');
    if (!force && baseUpdatedAt && serverUpdatedAt && baseUpdatedAt !== serverUpdatedAt) {
      return {
        ok: false,
        error: 'CONFLICT',
        server_memo: normalizeMemo_(existing.data, userNameMap),
      };
    }

    const createdAt = String(existing.data.created_at || now);
    const rowValues = [
      memoId,
      originalOwnerId,
      title,
      content,
      pinned,
      archived,
      createdAt,
      now,
      nextPrivate,
    ];
    memosSheet.getRange(existing.rowIndex, 1, 1, MEMO_HEADERS.length).setValues([rowValues]);

    return {
      ok: true,
      memo: {
        memo_id: memoId,
        owner_id: originalOwnerId,
        owner_name: userNameMap[originalOwnerId] || user.display_name,
        title,
        content,
        pinned,
        archived,
        is_private: nextPrivate,
        created_at: createdAt,
        updated_at: now,
      },
    };
  }

  // 新規作成（デフォルトは共有：is_private = false）
  const rowValues = [
    memoId,
    userId,
    title,
    content,
    pinned,
    archived,
    now,
    now,
    requestedPrivate,
  ];
  memosSheet.appendRow(rowValues);

  return {
    ok: true,
    memo: {
      memo_id: memoId,
      owner_id: userId,
      owner_name: user.display_name,
      title,
      content,
      pinned,
      archived,
      is_private: requestedPrivate,
      created_at: now,
      updated_at: now,
    },
  };
}

function handleSetLastMemo_(payload) {
  const userId = String(payload.user_id || '').trim();
  const lastMemoId = String(payload.last_memo_id || '').trim();
  const clientOpenedAt = String(payload.last_opened_at || '').trim();

  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTableWithRowIndex_(usersSheet);
  const target = rows.find((r) => String(r.data.user_id).trim() === userId);
  if (!target) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const now = new Date().toISOString();
  const effectiveOpenedAt =
    clientOpenedAt && !isNaN(Date.parse(clientOpenedAt)) ? clientOpenedAt : now;
  const currentOpenedAt = String(target.data.last_opened_at || '');

  if (currentOpenedAt && Date.parse(currentOpenedAt) > Date.parse(effectiveOpenedAt)) {
    return {
      ok: true,
      ignored_stale: true,
      last_memo_id: String(target.data.last_memo_id || ''),
      last_opened_at: currentOpenedAt,
    };
  }

  usersSheet.getRange(target.rowIndex, 4, 1, 2).setValues([[lastMemoId, effectiveOpenedAt]]);
  usersSheet.getRange(target.rowIndex, 7).setValue(now);

  return {
    ok: true,
    last_memo_id: lastMemoId,
    last_opened_at: effectiveOpenedAt,
  };
}

function handleDeleteMemoPermanent_(payload) {
  const userId = String(payload.user_id || '').trim();
  const memoId = String(payload.memo_id || '').trim();

  if (!findUserById_(userId)) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  const rows = readTableWithRowIndex_(memosSheet);
  const target = rows.find((r) => String(r.data.memo_id) === memoId);
  if (!target) {
    return { ok: true, deleted: false };
  }

  const originalOwnerId = String(target.data.owner_id || '').trim();
  if (parseBool_(target.data.is_private) && originalOwnerId !== userId) {
    return { ok: false, error: 'FORBIDDEN' };
  }

  memosSheet.deleteRow(target.rowIndex);
  return { ok: true, deleted: true, memo_id: memoId };
}

/* ============================================================================
 * Data Helpers
 * ============================================================================ */

function findUserById_(userId) {
  if (!userId) return null;
  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTable_(usersSheet);
  const target = rows.find((r) => String(r.user_id || '').trim() === userId);
  if (!target) return null;

  return {
    user_id: String(target.user_id).trim(),
    display_name: String(target.display_name || target.user_id).trim(),
    avatar_color: String(target.avatar_color || '#0f766e').trim(),
    last_memo_id: String(target.last_memo_id || '').trim(),
    last_opened_at: toIsoString_(target.last_opened_at),
  };
}

function buildUserNameMap_() {
  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTable_(usersSheet);
  const map = {};
  rows.forEach((r) => {
    const id = String(r.user_id || '').trim();
    if (id) map[id] = String(r.display_name || id).trim();
  });
  return map;
}

/**
 * 指定ユーザーに閲覧権限があるメモのみ返す
 * - 共有メモ（is_private !== true）は全員に表示
 * - 非公開メモ（is_private === true）は持ち主本人にのみ表示
 */
function getVisibleMemosForUser_(userId) {
  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  const rows = readTable_(memosSheet);
  const userNameMap = buildUserNameMap_();
  return rows
    .filter((r) => String(r.memo_id || '').trim() !== '')
    .map((r) => normalizeMemo_(r, userNameMap))
    .filter((m) => !m.is_private || m.owner_id === userId)
    .sort((a, b) => {
      if (a.pinned !== b.pinned) return a.pinned ? -1 : 1;
      return String(b.updated_at).localeCompare(String(a.updated_at));
    });
}

function normalizeMemo_(row, userNameMap) {
  const ownerId = String(row.owner_id || '').trim();
  return {
    memo_id: String(row.memo_id || '').trim(),
    owner_id: ownerId,
    owner_name: (userNameMap && userNameMap[ownerId]) || '',
    title: String(row.title != null ? row.title : ''),
    content: String(row.content != null ? row.content : ''),
    pinned: parseBool_(row.pinned),
    archived: parseBool_(row.archived),
    is_private: parseBool_(row.is_private),
    created_at: toIsoString_(row.created_at),
    updated_at: toIsoString_(row.updated_at),
  };
}

function parseBool_(val) {
  return val === true || String(val || '').toUpperCase() === 'TRUE';
}

function toIsoString_(val) {
  if (!val) return '';
  if (val instanceof Date) return val.toISOString();
  return String(val);
}

function getRequiredSheet_(name) {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sheet = ss.getSheetByName(name);
  if (!sheet) {
    setupSheets();
    sheet = ss.getSheetByName(name);
  }
  return sheet;
}

function readTable_(sheet) {
  return readTableWithRowIndex_(sheet).map((item) => item.data);
}

function readTableWithRowIndex_(sheet) {
  const lastRow = sheet.getLastRow();
  const lastCol = sheet.getLastColumn();
  if (lastRow < 2 || lastCol < 1) return [];

  const values = sheet.getRange(1, 1, lastRow, lastCol).getValues();
  const headers = values[0].map((h) => String(h).trim());
  const result = [];

  for (let i = 1; i < values.length; i++) {
    const row = values[i];
    const obj = {};
    for (let c = 0; c < headers.length; c++) {
      if (headers[c]) obj[headers[c]] = row[c];
    }
    result.push({ rowIndex: i + 1, data: obj });
  }
  return result;
}

function generateId_(prefix) {
  return prefix + '_' + Utilities.getUuid().replace(/-/g, '').slice(0, 12);
}

function withLock_(fn) {
  const lock = LockService.getScriptLock();
  lock.waitLock(15000);
  try {
    return fn();
  } finally {
    lock.releaseLock();
  }
}

function jsonResponse_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(
    ContentService.MimeType.JSON
  );
}
