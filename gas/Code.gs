/**
 * 共有メモ帳・備忘録アプリ — Google Apps Script Web API バックエンド (v3.0.0)
 * （基本は全員共有・メモごとに「自分のみ非公開」切替可・パスコード不要・最終オープンメモ記憶）
 * （v3.0.0 追加：ユーザー別メモ番号 user_memo_no・枝番競合回避・revision 楽観ロック・Android 一括同期 syncBatch）
 *
 * 【更新デプロイ手順】
 * 1. Apps Script エディタの Code.gs をこの内容で上書きして保存
 * 2. 右上「デプロイ」→「デプロイを管理」→ 右上の鉛筆アイコン（編集）
 * 3. バージョンを「新バージョン」に変更して「デプロイ」をクリック
 *    ※ 既存のウェブアプリURL（/exec）のまま即反映されます！
 *    ※ 既存 Memos シートへの user_memo_no (テキスト書式@) / revision 列追加および
 *       空欄既存行への初回連番付与も自動で行われます（既に入っている番号は一切触りません）。
 */

const SHEET_USERS = 'Users';
const SHEET_MEMOS = 'Memos';
const API_VERSION = '3.0.0';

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
  'user_memo_no',
  'revision',
];

/**
 * 初回セットアップ用関数（既存シートがある場合は不足列のみ自動補完します）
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
    memosSheet.getRange('J:J').setNumberFormat('@');
    memosSheet.setColumnWidth(1, 160);
    memosSheet.setColumnWidth(2, 130);
    memosSheet.setColumnWidth(3, 240);
    memosSheet.setColumnWidth(4, 480);
    memosSheet.setColumnWidth(5, 80);
    memosSheet.setColumnWidth(6, 90);
    memosSheet.setColumnWidth(7, 190);
    memosSheet.setColumnWidth(8, 190);
    memosSheet.setColumnWidth(9, 100);
    memosSheet.setColumnWidth(10, 120);
    memosSheet.setColumnWidth(11, 90);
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
      '1',
      1,
    ]);
  }

  Logger.log('セットアップ完了: Users / Memos シートを確認してください。');
}

/**
 * 既存の Memos シートに is_private / user_memo_no / revision 列が無い場合は自動追加し、
 * user_memo_no が空欄の既存行のみ owner_id 別に 1, 2, 3... を初回付与する。
 * ※ 既に user_memo_no が入っている行は絶対に上書きしない。
 */
function ensureMemoSchema_(memosSheet) {
  const lastRow = memosSheet.getLastRow();
  let lastCol = memosSheet.getLastColumn();
  if (lastCol < 1 || lastRow < 1) return;

  const headers = memosSheet
    .getRange(1, 1, 1, lastCol)
    .getValues()[0]
    .map((h) => String(h).trim());

  const requiredCols = [
    { name: 'is_private', width: 100, textFormat: false },
    { name: 'user_memo_no', width: 120, textFormat: true },
    { name: 'revision', width: 90, textFormat: false },
  ];

  let addedMemoNoCol = false;
  requiredCols.forEach((colDef) => {
    let idx = headers.indexOf(colDef.name);
    if (idx === -1) {
      lastCol += 1;
      const cell = memosSheet.getRange(1, lastCol);
      cell
        .setValue(colDef.name)
        .setBackground('#0f766e')
        .setFontColor('#ffffff')
        .setFontWeight('bold')
        .setVerticalAlignment('middle');
      memosSheet.setColumnWidth(lastCol, colDef.width);
      if (colDef.textFormat) {
        memosSheet.getRange(1, lastCol, Math.max(memosSheet.getMaxRows(), 2), 1).setNumberFormat('@');
        addedMemoNoCol = true;
      }
      headers.push(colDef.name);
    } else if (colDef.textFormat) {
      // 既存列でも「5-1」が日付変換されないようテキスト書式 @ を保証
      memosSheet.getRange(2, idx + 1, Math.max(lastRow, 1), 1).setNumberFormat('@');
    }
  });

  // 空欄の user_memo_no / revision がある既存行のみ安全にバックフィル（既存値は絶対不変）
  if (lastRow >= 2) {
    const memoNoColIdx = headers.indexOf('user_memo_no');
    const revColIdx = headers.indexOf('revision');
    const ownerColIdx = headers.indexOf('owner_id');
    const memoIdColIdx = headers.indexOf('memo_id');
    const createdColIdx = headers.indexOf('created_at');

    if (memoNoColIdx === -1 || revColIdx === -1 || ownerColIdx === -1) return;

    const values = memosSheet.getRange(2, 1, lastRow - 1, headers.length).getValues();
    const usedByOwner = {};
    const needBackfill = [];

    for (let i = 0; i < values.length; i++) {
      const row = values[i];
      const memoId = String(row[memoIdColIdx] || '').trim();
      if (!memoId) continue;
      const ownerId = String(row[ownerColIdx] || '').trim();
      const existingNo = normalizeMemoNo_(row[memoNoColIdx]);
      const existingRev = parseRevision_(row[revColIdx]);

      if (!usedByOwner[ownerId]) usedByOwner[ownerId] = {};
      if (existingNo !== '') {
        usedByOwner[ownerId][existingNo] = true;
      }
      if (existingNo === '' || !existingRev) {
        needBackfill.push({
          index: i,
          rowNumber: i + 2,
          ownerId,
          createdAt: toIsoString_(row[createdColIdx]),
          missingNo: existingNo === '',
          missingRev: !existingRev,
        });
      }
    }

    if (needBackfill.length > 0 || addedMemoNoCol) {
      // 作成日時順に空き整数番号を割り当て
      needBackfill.sort((a, b) => String(a.createdAt).localeCompare(String(b.createdAt)));
      needBackfill.forEach((item) => {
        if (!usedByOwner[item.ownerId]) usedByOwner[item.ownerId] = {};
        if (item.missingNo) {
          const nextNo = allocateNextSimpleNo_(usedByOwner[item.ownerId]);
          usedByOwner[item.ownerId][nextNo] = true;
          memosSheet
            .getRange(item.rowNumber, memoNoColIdx + 1)
            .setNumberFormat('@')
            .setValue(nextNo);
        }
        if (item.missingRev) {
          memosSheet.getRange(item.rowNumber, revColIdx + 1).setValue(1);
        }
      });
    }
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
        version: API_VERSION,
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
          version: API_VERSION,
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
      case 'syncBatch':
        return jsonResponse_(withLock_(() => handleSyncBatch_(payload)));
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

    appendMemoRow_(memosSheet, {
      memo_id: initialMemoId,
      owner_id: userId,
      title: '最初の共有メモ',
      content: welcomeContent,
      pinned: false,
      archived: false,
      created_at: now,
      updated_at: now,
      is_private: false,
      user_memo_no: '1',
      revision: 1,
    });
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

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  ensureMemoSchema_(memosSheet);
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

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  ensureMemoSchema_(memosSheet);
  const userNameMap = buildUserNameMap_();
  const result = upsertMemoInternal_(memosSheet, user, payload.memo || {}, userNameMap);

  if (!result.ok) {
    return result;
  }
  return {
    ok: true,
    memo: result.memo,
    reassigned_from: result.reassigned_from || '',
  };
}

/**
 * Android オフライン一括同期エンドポイント（LockService 内で原子実行）
 * - operations: [{ op: 'CREATE' | 'UPDATE' | 'DELETE', memo: {...}, memo_id }]
 * - last_memo: { last_memo_id, last_opened_at } (任意)
 * 返却: { ok, results, user, memos, server_time }
 */
function handleSyncBatch_(payload) {
  const userId = String(payload.user_id || '').trim();
  const user = findUserById_(userId);
  if (!user) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  ensureMemoSchema_(memosSheet);
  const userNameMap = buildUserNameMap_();
  const operations = Array.isArray(payload.operations) ? payload.operations : [];
  const results = [];

  for (let i = 0; i < operations.length; i++) {
    const item = operations[i] || {};
    const op = String(item.op || 'UPSERT').toUpperCase();

    if (op === 'DELETE') {
      const targetId = String(item.memo_id || (item.memo && item.memo.memo_id) || '').trim();
      const delRes = deleteMemoInternal_(memosSheet, userId, targetId);
      results.push({
        memo_id: targetId,
        op: 'DELETE',
        status: delRes.ok ? 'DELETED' : delRes.error,
      });
      continue;
    }

    const memoInput = item.memo || item;
    const upsertRes = upsertMemoInternal_(memosSheet, user, memoInput, userNameMap);
    if (upsertRes.ok) {
      results.push({
        memo_id: upsertRes.memo.memo_id,
        op,
        status: upsertRes.status, // 'CREATED' | 'UPDATED' | 'NO_OP'
        assigned_user_memo_no: upsertRes.memo.user_memo_no,
        reassigned_from: upsertRes.reassigned_from || '',
        revision: upsertRes.memo.revision,
        memo: upsertRes.memo,
      });
    } else {
      results.push({
        memo_id: String(memoInput.memo_id || ''),
        op,
        status: upsertRes.error, // 'CONFLICT' | 'FORBIDDEN'
        server_memo: upsertRes.server_memo || null,
      });
    }
  }

  // 最後に開いたメモの同期（任意）
  if (payload.last_memo && payload.last_memo.last_memo_id) {
    updateLastMemoInternal_(
      userId,
      String(payload.last_memo.last_memo_id).trim(),
      String(payload.last_memo.last_opened_at || '').trim()
    );
  }

  const latestUser = findUserById_(userId) || user;
  const latestMemos = getVisibleMemosForUser_(userId);

  return {
    ok: true,
    results,
    user: latestUser,
    memos: latestMemos,
    server_time: new Date().toISOString(),
  };
}

function handleSetLastMemo_(payload) {
  const userId = String(payload.user_id || '').trim();
  const lastMemoId = String(payload.last_memo_id || '').trim();
  const clientOpenedAt = String(payload.last_opened_at || '').trim();
  return updateLastMemoInternal_(userId, lastMemoId, clientOpenedAt);
}

function handleDeleteMemoPermanent_(payload) {
  const userId = String(payload.user_id || '').trim();
  const memoId = String(payload.memo_id || '').trim();
  if (!findUserById_(userId)) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }
  const memosSheet = getRequiredSheet_(SHEET_MEMOS);
  return deleteMemoInternal_(memosSheet, userId, memoId);
}

/* ============================================================================
 * Core Upsert / Branch Numbering / Delete Helpers
 * ============================================================================ */

/**
 * メモの作成・更新（既存番号は絶対非上書き・衝突時は枝番で新規採番）
 */
function upsertMemoInternal_(memosSheet, user, memo, userNameMap) {
  const userId = user.user_id;
  const memoId = String(memo.memo_id || '').trim() || generateId_('memo');
  const title = String(memo.title != null ? memo.title : '');
  const content = String(memo.content != null ? memo.content : '');
  const pinned = Boolean(memo.pinned);
  const archived = Boolean(memo.archived);
  const requestedPrivate = Boolean(memo.is_private);
  const requestedNo = normalizeMemoNo_(memo.user_memo_no);
  const baseRevision = parseRevision_(memo.base_revision);
  const baseUpdatedAt = String(memo.base_updated_at || '');
  const force = Boolean(memo.force);

  const table = readTableWithHeaderInfo_(memosSheet);
  const rows = table.rows;
  const existing = rows.find((r) => String(r.data.memo_id || '').trim() === memoId);
  const now = new Date().toISOString();

  // ---- 既存メモの更新（memo_id 一致） ----
  if (existing) {
    const originalOwnerId = String(existing.data.owner_id || userId).trim();
    const existingPrivate = parseBool_(existing.data.is_private);
    // 既存の確定番号は絶対に書き換えない（物理ロック）
    const existingNo = normalizeMemoNo_(existing.data.user_memo_no);
    const currentRev = parseRevision_(existing.data.revision) || 1;

    if (existingPrivate && originalOwnerId !== userId) {
      return { ok: false, error: 'FORBIDDEN' };
    }

    const nextPrivate = originalOwnerId === userId ? requestedPrivate : existingPrivate;

    // 競合検知（revision 優先、未指定の旧PWAクライアントは base_updated_at で比較）
    const serverUpdatedAt = toIsoString_(existing.data.updated_at);
    const hasRevConflict = baseRevision > 0 && baseRevision !== currentRev;
    const hasTimeConflict =
      baseRevision === 0 && baseUpdatedAt && serverUpdatedAt && baseUpdatedAt !== serverUpdatedAt;

    if (!force && (hasRevConflict || hasTimeConflict)) {
      const sameContent =
        String(existing.data.title != null ? existing.data.title : '') === title &&
        String(existing.data.content != null ? existing.data.content : '') === content &&
        parseBool_(existing.data.pinned) === pinned &&
        parseBool_(existing.data.archived) === archived &&
        existingPrivate === nextPrivate;

      if (sameContent) {
        return {
          ok: true,
          status: 'NO_OP',
          memo: normalizeMemo_(existing.data, userNameMap),
        };
      }
      return {
        ok: false,
        error: 'CONFLICT',
        server_memo: normalizeMemo_(existing.data, userNameMap),
      };
    }

    const createdAt = toIsoString_(existing.data.created_at) || now;
    const nextRev = currentRev + 1;
    const assignedNo =
      existingNo !== ''
        ? existingNo
        : allocateNextSimpleNo_(collectUsedNosForOwner_(rows, originalOwnerId));

    const updatedObj = {
      memo_id: memoId,
      owner_id: originalOwnerId,
      title,
      content,
      pinned,
      archived,
      created_at: createdAt,
      updated_at: now,
      is_private: nextPrivate,
      user_memo_no: assignedNo,
      revision: nextRev,
    };
    writeMemoRowByHeaders_(memosSheet, existing.rowIndex, table.headers, updatedObj);

    return {
      ok: true,
      status: 'UPDATED',
      memo: {
        ...updatedObj,
        owner_name: userNameMap[originalOwnerId] || user.display_name,
      },
    };
  }

  // ---- 新規作成（memo_id 未存在） ----
  // 該当ユーザー（owner_id）の使用済み番号を全行（ゴミ箱含む）から収集
  const usedNos = collectUsedNosForOwner_(rows, userId);
  let assignedNo = '';
  let reassignedFrom = '';
  let finalContent = content;

  if (requestedNo !== '') {
    if (!usedNos[requestedNo]) {
      // 競合なし：希望番号そのまま採用
      assignedNo = requestedNo;
    } else {
      // 競合あり：既存番号は絶対上書きせず、空いている枝番（5 -> 5-1, 5-2...）を採番
      assignedNo = allocateBranchNo_(requestedNo, usedNos);
      reassignedFrom = requestedNo;
      const noteLine = '※競合元番号: ' + requestedNo;
      if (finalContent.indexOf(noteLine) === -1) {
        finalContent = finalContent ? finalContent + '\n' + noteLine : noteLine;
      }
    }
  } else {
    // Web PWA 等から番号未指定で新規作成：次の空き単純連番を採番
    assignedNo = allocateNextSimpleNo_(usedNos);
  }

  const createdObj = {
    memo_id: memoId,
    owner_id: userId,
    title,
    content: finalContent,
    pinned,
    archived,
    created_at: toIsoString_(memo.created_at) || now,
    updated_at: now,
    is_private: requestedPrivate,
    user_memo_no: assignedNo,
    revision: 1,
  };
  appendMemoRow_(memosSheet, createdObj);

  return {
    ok: true,
    status: 'CREATED',
    reassigned_from: reassignedFrom,
    memo: {
      ...createdObj,
      owner_name: user.display_name,
    },
  };
}

/**
 * 既存番号マップ（該当ユーザーの全行・ゴミ箱含む）を返す
 */
function collectUsedNosForOwner_(rows, ownerId) {
  const used = {};
  for (let i = 0; i < rows.length; i++) {
    const r = rows[i].data;
    if (String(r.owner_id || '').trim() !== ownerId) continue;
    const no = normalizeMemoNo_(r.user_memo_no);
    if (no !== '') used[no] = true;
  }
  return used;
}

/**
 * フラット枝番採番：例 "5" や "5-1" が使用済みならルート "5" を基準に "5-1" -> "5-2" -> "5-3" ... を返す
 */
function allocateBranchNo_(baseNo, usedMap) {
  const cleanBase = String(baseNo || '1').trim() || '1';
  const rootNo = cleanBase.split('-')[0] || cleanBase;
  let suffix = 1;
  while (usedMap[rootNo + '-' + suffix]) {
    suffix += 1;
  }
  return rootNo + '-' + suffix;
}

/**
 * 通常新規作成時の次番号：既存の単純整数番号の最大値 + 1（枝番とは混ぜず、使用済みも回避）
 */
function allocateNextSimpleNo_(usedMap) {
  let maxInt = 0;
  Object.keys(usedMap).forEach((k) => {
    if (/^\d+$/.test(k)) {
      const n = parseInt(k, 10);
      if (n > maxInt) maxInt = n;
    }
  });
  let candidate = maxInt + 1;
  while (usedMap[String(candidate)]) {
    candidate += 1;
  }
  return String(candidate);
}

function updateLastMemoInternal_(userId, lastMemoId, clientOpenedAt) {
  const usersSheet = getRequiredSheet_(SHEET_USERS);
  const rows = readTableWithRowIndex_(usersSheet);
  const target = rows.find((r) => String(r.data.user_id).trim() === userId);
  if (!target) {
    return { ok: false, error: 'USER_NOT_FOUND' };
  }

  const now = new Date().toISOString();
  const effectiveOpenedAt =
    clientOpenedAt && !isNaN(Date.parse(clientOpenedAt)) ? clientOpenedAt : now;
  const currentOpenedAt = toIsoString_(target.data.last_opened_at);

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

function deleteMemoInternal_(memosSheet, userId, memoId) {
  const rows = readTableWithRowIndex_(memosSheet);
  const target = rows.find((r) => String(r.data.memo_id || '').trim() === memoId);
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

function appendMemoRow_(memosSheet, memoObj) {
  const lastCol = memosSheet.getLastColumn();
  const headers = memosSheet
    .getRange(1, 1, 1, lastCol)
    .getValues()[0]
    .map((h) => String(h).trim());
  const nextRow = memosSheet.getLastRow() + 1;
  writeMemoRowByHeaders_(memosSheet, nextRow, headers, memoObj);
}

function writeMemoRowByHeaders_(memosSheet, rowIndex, headers, memoObj) {
  const values = headers.map((h) => (memoObj[h] !== undefined ? memoObj[h] : ''));
  const range = memosSheet.getRange(rowIndex, 1, 1, headers.length);
  const memoNoIdx = headers.indexOf('user_memo_no');
  if (memoNoIdx >= 0) {
    memosSheet.getRange(rowIndex, memoNoIdx + 1).setNumberFormat('@');
  }
  range.setValues([values]);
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
    user_memo_no: normalizeMemoNo_(row.user_memo_no),
    title: String(row.title != null ? row.title : ''),
    content: String(row.content != null ? row.content : ''),
    pinned: parseBool_(row.pinned),
    archived: parseBool_(row.archived),
    is_private: parseBool_(row.is_private),
    revision: parseRevision_(row.revision) || 1,
    created_at: toIsoString_(row.created_at),
    updated_at: toIsoString_(row.updated_at),
  };
}

function normalizeMemoNo_(val) {
  if (val === null || val === undefined) return '';
  return String(val).trim();
}

function parseRevision_(val) {
  const n = parseInt(val, 10);
  return isNaN(n) || n < 0 ? 0 : n;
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
  return readTableWithHeaderInfo_(sheet).rows;
}

function readTableWithHeaderInfo_(sheet) {
  const lastRow = sheet.getLastRow();
  const lastCol = sheet.getLastColumn();
  if (lastCol < 1 || lastRow < 1) return { headers: [], rows: [] };

  const values = sheet.getRange(1, 1, lastRow, lastCol).getValues();
  const headers = values[0].map((h) => String(h).trim());
  const rows = [];

  for (let i = 1; i < values.length; i++) {
    const row = values[i];
    const obj = {};
    for (let c = 0; c < headers.length; c++) {
      if (headers[c]) obj[headers[c]] = row[c];
    }
    rows.push({ rowIndex: i + 1, data: obj });
  }
  return { headers, rows };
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
