/**
 * 個人別メモ帳・備忘録アプリ — Google Apps Script Web API バックエンド
 *
 * 【セットアップ手順】
 * 1. 別垢のGoogleスプレッドシートを作成（または既存を開く）
 * 2. メニュー「拡張機能」→「Apps Script」を開く
 * 3. このファイルの内容を Code.gs に丸ごと貼り付けて保存
 * 4. 関数選択プルダウンから「setupSheets」を選び「実行」（初回のみ権限承認）
 * 5. 右上「デプロイ」→「新しいデプロイ」→ 種類「ウェブアプリ」
 *    - 次のユーザーとして実行：自分
 *    - アクセスできるユーザー：全員
 * 6. 発行されたウェブアプリURLをフロントエンド（PWA）の設定に入力して完了
 */

const SHEET_USERS = 'Users';
const SHEET_MEMOS = 'Memos';
const PASSCODE_SALT = 'personal-memo-pwa-v1';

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
];

/**
 * 初回セットアップ用関数（Apps Scriptエディタから1回実行してください）
 * Users / Memos シートを自動作成し、初期サンプルデータを投入します。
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
    // パスコード列(C列)とID列(A,D列)をテキスト書式にして先頭0落ちを防ぐ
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
  }

  // サンプルデータがまだ無ければ2名分を投入
  if (usersSheet.getLastRow() === 1) {
    const now = new Date().toISOString();
    const memoAId = generateId_('memo');
    const memoBId = generateId_('memo');

    usersSheet.appendRow([
      'user_a',
      'メイン用',
      hashPasscode_('user_a', '1234'),
      memoAId,
      now,
      '#0f766e',
      now,
    ]);
    usersSheet.appendRow([
      'user_b',
      'サブ用',
      hashPasscode_('user_b', '5678'),
      memoBId,
      now,
      '#4f46e5',
      now,
    ]);

    memosSheet.appendRow([
      memoAId,
      'user_a',
      'はじめに（備忘録の使い方）',
      [
        'ここにメモや備忘録を自由に書き留められます。',
        '',
        '【チェックリストの例】',
        '- [x] スプレッドシートにAPIを設置する',
        '- [ ] よく使うメモを★ピン留めする',
        '- [ ] スマホのホーム画面に追加する',
        '',
        '※ 最後に開いていたメモはユーザーごとに自動記憶され、次回開くとすぐ続きから書けます。',
      ].join('\n'),
      true,
      false,
      now,
      now,
    ]);

    memosSheet.appendRow([
      memoBId,
      'user_b',
      'サブ用メモ帳',
      'ユーザーを切り替えると、それぞれの最後に開いていたメモが独立して復元されます。\n\n- [ ] 買い物リスト\n- [ ] 読みたい本',
      false,
      false,
      now,
      now,
    ]);
  }

  Logger.log('セットアップ完了: Users / Memos シートを確認してください。');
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
        service: 'personal-memo-sheet-api',
        version: '1.0.0',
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
 * ※ フロントからは CORS Preflight 回避のため Content-Type: text/plain で JSON 文字列を送信する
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
          service: 'personal-memo-sheet-api',
          version: '1.0.0',
          timestamp: new Date().toISOString(),
        });
      case 'listUsers':
        return jsonResponse_(handleListUsers_());
      case 'registerUser':
        return jsonResponse_(withLock_(() => handleRegisterUser_(payload)));
      case 'login':
        return jsonResponse_(handleLogin_(payload));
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
  const rawPasscode = String(payload.passcode || '').trim();
  const avatarColor = String(payload.avatar_color || '#0f766e').trim();

  if (!displayName || displayName.length > 30) {
    return { ok: false, error: 'INVALID_DISPLAY_NAME' };
  }
  if (!rawPasscode || rawPasscode.length < 4 || rawPasscode.length > 32) {
    return { ok: false, error: 'INVALID_PASSCODE' };
  }

  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  const existing = readTable_(usersSheet);

  const duplicate = existing.find(
    (u) => String(u.display_name || '').trim().toLowerCase() === displayName.toLowerCase()
  );
  if (duplicate) {
    return { ok: false, error: 'DUPLICATE_DISPLAY_NAME' };
  }

  const now = new Date().toISOString();
  const userId = generateId_('usr');
  const authHash = hashPasscode_(userId, rawPasscode);
  const firstMemoId = generateId_('memo');

  usersSheet.appendRow([
    userId,
    displayName,
    authHash,
    firstMemoId,
    now,
    avatarColor,
    now,
  ]);

  const welcomeContent = [
    `${displayName}さんの個人用メモ帳です。`,
    '',
    '- [ ] よく使うメモを★ピン留めする',
    '- [ ] 備忘録やURLを書き留める',
  ].join('\n');

  memosSheet.appendRow([
    firstMemoId,
    userId,
    '最初のメモ',
    welcomeContent,
    false,
    false,
    now,
    now,
  ]);

  return {
    ok: true,
    auth_hash: authHash,
    user: {
      user_id: userId,
      display_name: displayName,
      avatar_color: avatarColor,
      last_memo_id: firstMemoId,
      last_opened_at: now,
    },
    memos: [
      {
        memo_id: firstMemoId,
        owner_id: userId,
        title: '最初のメモ',
        content: welcomeContent,
        pinned: false,
        archived: false,
        created_at: now,
        updated_at: now,
      },
    ],
  };
}

function handleLogin_(payload) {
  const userId = String(payload.user_id || '').trim();
  const rawPasscode = String(payload.passcode || '').trim();

  if (!userId || !rawPasscode) {
    return { ok: false, error: 'MISSING_CREDENTIALS' };
  }

  const authResult = authenticateUser_(userId, rawPasscode, null, true);
  if (!authResult.ok) {
    return { ok: false, error: authResult.error };
  }

  const memos = getMemosByOwner_(userId);
  return {
    ok: true,
    auth_hash: authResult.authHash,
    user: authResult.user,
    memos,
  };
}

function handleBootstrap_(payload) {
  const userId = String(payload.user_id || '').trim();
  const authHash = String(payload.auth_hash || '').trim();

  const authResult = authenticateUser_(userId, null, authHash, false);
  if (!authResult.ok) {
    return { ok: false, error: authResult.error };
  }

  const memos = getMemosByOwner_(userId);
  return {
    ok: true,
    user: authResult.user,
    memos,
    server_time: new Date().toISOString(),
  };
}

function handleSaveMemo_(payload) {
  const userId = String(payload.user_id || '').trim();
  const authHash = String(payload.auth_hash || '').trim();
  const authResult = authenticateUser_(userId, null, authHash, false);
  if (!authResult.ok) {
    return { ok: false, error: authResult.error };
  }

  const memo = payload.memo || {};
  const memoId = String(memo.memo_id || '').trim() || generateId_('memo');
  const title = String(memo.title != null ? memo.title : '');
  const content = String(memo.content != null ? memo.content : '');
  const pinned = Boolean(memo.pinned);
  const archived = Boolean(memo.archived);
  const baseUpdatedAt = String(memo.base_updated_at || '');
  const force = Boolean(memo.force);

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  const rows = readTableWithRowIndex_(memosSheet);
  const existing = rows.find((r) => String(r.data.memo_id) === memoId);
  const now = new Date().toISOString();

  if (existing) {
    if (String(existing.data.owner_id) !== userId) {
      return { ok: false, error: 'FORBIDDEN' };
    }
    const serverUpdatedAt = String(existing.data.updated_at || '');
    if (!force && baseUpdatedAt && serverUpdatedAt && baseUpdatedAt !== serverUpdatedAt) {
      return {
        ok: false,
        error: 'CONFLICT',
        server_memo: normalizeMemo_(existing.data),
      };
    }

    const createdAt = String(existing.data.created_at || now);
    const rowValues = [
      memoId,
      userId,
      title,
      content,
      pinned,
      archived,
      createdAt,
      now,
    ];
    memosSheet.getRange(existing.rowIndex, 1, 1, MEMO_HEADERS.length).setValues([rowValues]);

    return {
      ok: true,
      memo: {
        memo_id: memoId,
        owner_id: userId,
        title,
        content,
        pinned,
        archived,
        created_at: createdAt,
        updated_at: now,
      },
    };
  }

  // 新規作成
  const rowValues = [memoId, userId, title, content, pinned, archived, now, now];
  memosSheet.appendRow(rowValues);

  return {
    ok: true,
    memo: {
      memo_id: memoId,
      owner_id: userId,
      title,
      content,
      pinned,
      archived,
      created_at: now,
      updated_at: now,
    },
  };
}

function handleSetLastMemo_(payload) {
  const userId = String(payload.user_id || '').trim();
  const authHash = String(payload.auth_hash || '').trim();
  const lastMemoId = String(payload.last_memo_id || '').trim();
  const clientOpenedAt = String(payload.last_opened_at || '').trim();

  const authResult = authenticateUser_(userId, null, authHash, false);
  if (!authResult.ok) {
    return { ok: false, error: authResult.error };
  }

  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTableWithRowIndex_(usersSheet);
  const target = rows.find((r) => String(r.data.user_id) === userId);
  if (!target) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const now = new Date().toISOString();
  const effectiveOpenedAt =
    clientOpenedAt && !isNaN(Date.parse(clientOpenedAt)) ? clientOpenedAt : now;
  const currentOpenedAt = String(target.data.last_opened_at || '');

  // 古い端末リクエストで新しい履歴を上書きしないように保護
  if (currentOpenedAt && Date.parse(currentOpenedAt) > Date.parse(effectiveOpenedAt)) {
    return {
      ok: true,
      ignored_stale: true,
      last_memo_id: String(target.data.last_memo_id || ''),
      last_opened_at: currentOpenedAt,
    };
  }

  // Col 4: last_memo_id, Col 5: last_opened_at, Col 7: updated_at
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
  const authHash = String(payload.auth_hash || '').trim();
  const memoId = String(payload.memo_id || '').trim();

  const authResult = authenticateUser_(userId, null, authHash, false);
  if (!authResult.ok) {
    return { ok: false, error: authResult.error };
  }

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  const rows = readTableWithRowIndex_(memosSheet);
  const target = rows.find((r) => String(r.data.memo_id) === memoId);
  if (!target) {
    return { ok: true, deleted: false };
  }
  if (String(target.data.owner_id) !== userId) {
    return { ok: false, error: 'FORBIDDEN' };
  }

  memosSheet.deleteRow(target.rowIndex);
  return { ok: true, deleted: true, memo_id: memoId };
}

/* ============================================================================
 * Auth & Data Helpers
 * ============================================================================ */

function authenticateUser_(userId, rawPasscode, authHash, upgradePlaintext) {
  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTableWithRowIndex_(usersSheet);
  const target = rows.find((r) => String(r.data.user_id).trim() === userId);
  if (!target) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const stored = String(target.data.passcode != null ? target.data.passcode : '').trim();
  const isStoredHashed = stored.indexOf('sha256:') === 0;
  const expectedHash = isStoredHashed ? stored : hashPasscode_(userId, stored);

  let matched = false;
  if (rawPasscode != null) {
    const computed = hashPasscode_(userId, rawPasscode);
    matched = computed === expectedHash || (!isStoredHashed && rawPasscode === stored);
  } else if (authHash) {
    matched = authHash === expectedHash;
  }

  if (!matched) {
    return { ok: false, error: 'INVALID_PASSCODE' };
  }

  // シートに直接平文でパスコードを記入した運用でも、初回ログイン時に自動でハッシュ化
  if (upgradePlaintext && !isStoredHashed && stored !== '') {
    try {
      withLock_(() => {
        usersSheet.getRange(target.rowIndex, 3).setNumberFormat('@').setValue(expectedHash);
      });
    } catch (_) {
      // ハッシュ化失敗でもログイン自体は継続
    }
  }

  return {
    ok: true,
    authHash: expectedHash,
    user: {
      user_id: String(target.data.user_id).trim(),
      display_name: String(target.data.display_name || target.data.user_id).trim(),
      avatar_color: String(target.data.avatar_color || '#0f766e').trim(),
      last_memo_id: String(target.data.last_memo_id || '').trim(),
      last_opened_at: String(target.data.last_opened_at || '').trim(),
    },
  };
}

function getMemosByOwner_(userId) {
  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  const rows = readTable_(memosSheet);
  return rows
    .filter((r) => String(r.owner_id || '').trim() === userId && String(r.memo_id || '').trim() !== '')
    .map(normalizeMemo_)
    .sort((a, b) => {
      if (a.pinned !== b.pinned) return a.pinned ? -1 : 1;
      return String(b.updated_at).localeCompare(String(a.updated_at));
    });
}

function normalizeMemo_(row) {
  return {
    memo_id: String(row.memo_id || '').trim(),
    owner_id: String(row.owner_id || '').trim(),
    title: String(row.title != null ? row.title : ''),
    content: String(row.content != null ? row.content : ''),
    pinned: row.pinned === true || String(row.pinned).toUpperCase() === 'TRUE',
    archived: row.archived === true || String(row.archived).toUpperCase() === 'TRUE',
    created_at: toIsoString_(row.created_at),
    updated_at: toIsoString_(row.updated_at),
  };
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

function hashPasscode_(userId, rawPasscode) {
  const input = PASSCODE_SALT + ':' + String(userId) + ':' + String(rawPasscode);
  const digest = Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, input, Utilities.Charset.UTF_8);
  const hex = digest
    .map((b) => {
      const v = b < 0 ? b + 256 : b;
      return (v < 16 ? '0' : '') + v.toString(16);
    })
    .join('');
  return 'sha256:' + hex;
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
