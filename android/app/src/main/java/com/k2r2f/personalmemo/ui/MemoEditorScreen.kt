package com.k2r2f.personalmemo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.k2r2f.personalmemo.data.local.SyncState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoEditorScreen(
    uiState: MemoViewModel.UiState,
    onRegisterDraftProvider: ((() -> Triple<String, String, String>?)?) -> Unit,
    onBackToList: (memoId: String, title: String, content: String) -> Unit,
    onSaveDraftLocal: (memoId: String, title: String, content: String) -> Unit,
    onTogglePin: (memoId: String, title: String, content: String) -> Unit,
    onTogglePrivacy: (memoId: String, title: String, content: String) -> Unit,
    onArchive: (memoId: String, title: String, content: String) -> Unit,
    onRestore: (memoId: String) -> Unit,
    onDeleteForever: (memoId: String) -> Unit,
    onSyncManual: (memoId: String, title: String, content: String) -> Unit,
    onClearSnackbar: () -> Unit
) {
    val memo = uiState.activeMemo ?: return
    val memoId = memo.memoId
    val isOwner = memo.ownerId == uiState.activeUser?.userId
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var interactiveMode by remember(memoId) { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    key(memoId) {
        val titleState = rememberTextFieldState(initialText = memo.title)
        val contentState = rememberTextFieldState(initialText = memo.content)

        // 編集中は 2.0 秒入力停止ごとに端末内 Room DB へのみ静かに保存（外部同期ゼロ）
        LaunchedEffect(memoId, titleState, contentState) {
            snapshotFlow { titleState.text.toString() to contentState.text.toString() }
                .drop(1)
                .collectLatest { (latestTitle, latestContent) ->
                    delay(2000L)
                    onSaveDraftLocal(memoId, latestTitle, latestContent)
                }
        }

        // ON_PAUSE / ON_STOP / 画面離脱時に最後の1文字まで確実にローカル保存
        DisposableEffect(memoId) {
            onRegisterDraftProvider {
                Triple(memoId, titleState.text.toString(), contentState.text.toString())
            }
            onDispose {
                onSaveDraftLocal(
                    memoId,
                    titleState.text.toString(),
                    contentState.text.toString()
                )
                onRegisterDraftProvider(null)
            }
        }

        BackHandler {
            onBackToList(memoId, titleState.text.toString(), contentState.text.toString())
        }

        LaunchedEffect(uiState.snackbarMessage) {
            uiState.snackbarMessage?.let {
                snackbarHostState.showSnackbar(it)
                onClearSnackbar()
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            onBackToList(memoId, titleState.text.toString(), contentState.text.toString())
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "一覧へ戻る")
                        }
                    },
                    title = {
                        EditorStatusLabel(
                            titleState = titleState,
                            contentState = contentState,
                            savedTitle = memo.title,
                            savedContent = memo.content,
                            syncState = memo.syncState,
                            isSyncing = uiState.isSyncing
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                onSyncManual(memoId, titleState.text.toString(), contentState.text.toString())
                            },
                            enabled = !uiState.isSyncing
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = "今すぐ同期")
                        }
                        if (!memo.archived) {
                            IconButton(onClick = {
                                onTogglePin(memoId, titleState.text.toString(), contentState.text.toString())
                            }) {
                                Icon(
                                    imageVector = if (memo.pinned) Icons.Default.Star else Icons.Outlined.StarBorder,
                                    contentDescription = "ピン留め",
                                    tint = if (memo.pinned) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = {
                            val full = listOf(titleState.text.toString(), contentState.text.toString())
                                .filter { it.isNotBlank() }
                                .joinToString("\n\n")
                            clipboard.setText(AnnotatedString(full))
                            scope.launch { snackbarHostState.showSnackbar("メモ全文をコピーしました") }
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "全文コピー")
                        }
                        if (!memo.archived) {
                            IconButton(onClick = {
                                onArchive(memoId, titleState.text.toString(), contentState.text.toString())
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "ゴミ箱へ移動")
                            }
                        }
                    }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp)
            ) {
                if (memo.archived) {
                    Surface(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "ゴミ箱のメモです",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelLarge
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { onRestore(memoId) }) {
                                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("元に戻す")
                                }
                                TextButton(
                                    onClick = { showDeleteConfirm = true },
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Text("完全削除")
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                // ツールバーチップ行
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isOwner && !memo.archived) {
                        AssistChip(
                            onClick = {
                                onTogglePrivacy(memoId, titleState.text.toString(), contentState.text.toString())
                            },
                            label = { Text(if (memo.isPrivate) "自分のみ" else "共有中") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (memo.isPrivate) Icons.Default.Lock else Icons.Default.Public,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = if (memo.isPrivate) {
                                AssistChipDefaults.assistChipColors(
                                    containerColor = Color(0xFFD97706).copy(alpha = 0.16f),
                                    labelColor = Color(0xFFD97706),
                                    leadingIconContentColor = Color(0xFFD97706)
                                )
                            } else {
                                AssistChipDefaults.assistChipColors()
                            }
                        )
                    }

                    EditorChecklistChip(
                        contentState = contentState,
                        interactiveMode = interactiveMode,
                        onToggle = {
                            onSaveDraftLocal(memoId, titleState.text.toString(), contentState.text.toString())
                            interactiveMode = !interactiveMode
                        }
                    )

                    if (!memo.archived && !interactiveMode) {
                        AssistChip(
                            onClick = {
                                val cur = contentState.text.toString()
                                val sep = if (cur.isEmpty() || cur.endsWith("\n")) "" else "\n"
                                contentState.setTextAndPlaceCursorAtEnd(cur + sep + "- [ ] ")
                            },
                            label = { Text("+ ☑") }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 独立コンポーネント：タイトル入力（親の再コンポーズを起こさない）
                MemoTitleInput(
                    titleState = titleState,
                    readOnly = memo.archived
                )

                Spacer(Modifier.height(8.dp))

                // メタ情報バー
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (memo.userMemoNo.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "#${memo.userMemoNo}",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (memo.ownerName.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text(
                                text = memo.ownerName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = formatDisplayTime(memo.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    EditorCharCountText(contentState = contentState)
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))

                // 独立コンポーネント：本文入力 or チェック操作ビュー
                if (!interactiveMode) {
                    MemoContentInput(
                        contentState = contentState,
                        readOnly = memo.archived,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                } else {
                    InteractiveChecklistView(
                        contentState = contentState,
                        readOnly = memo.archived,
                        onContentMutated = { updated ->
                            onSaveDraftLocal(memoId, titleState.text.toString(), updated)
                        },
                        onCopyLine = { line ->
                            clipboard.setText(AnnotatedString(line))
                            scope.launch { snackbarHostState.showSnackbar("1行コピーしました") }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }
            }
        }

        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text("完全に削除しますか？") },
                text = {
                    val t = titleState.text.toString().ifBlank { "無題のメモ" }
                    Text("「$t」を完全に削除します。この操作は取り消せません。")
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showDeleteConfirm = false
                            onDeleteForever(memoId)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text("完全削除")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDeleteConfirm = false }) {
                        Text("キャンセル")
                    }
                }
            )
        }
    }
}

@Composable
private fun MemoTitleInput(
    titleState: TextFieldState,
    readOnly: Boolean
) {
    BasicTextField(
        state = titleState,
        readOnly = readOnly,
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = TextStyle(
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorator = { inner ->
            if (titleState.text.isEmpty()) {
                Text(
                    "タイトルを入力...",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
            inner()
        },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun MemoContentInput(
    contentState: TextFieldState,
    readOnly: Boolean,
    modifier: Modifier = Modifier
) {
    BasicTextField(
        state = contentState,
        readOnly = readOnly,
        lineLimits = TextFieldLineLimits.MultiLine(),
        textStyle = TextStyle(
            fontSize = 16.sp,
            lineHeight = 26.sp,
            color = MaterialTheme.colorScheme.onSurface
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorator = { inner ->
            if (contentState.text.isEmpty()) {
                Text(
                    "備忘録やメモを入力...\n\n編集中は端末に静かに保存され、自動同期は割り込みません。「← 戻る」または「↻ 同期」でスプシへ同期されます。",
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
            inner()
        },
        modifier = modifier
    )
}

@Composable
private fun EditorStatusLabel(
    titleState: TextFieldState,
    contentState: TextFieldState,
    savedTitle: String,
    savedContent: String,
    syncState: String,
    isSyncing: Boolean
) {
    val hasLocalUnsaved by remember(savedTitle, savedContent) {
        derivedStateOf {
            titleState.text.toString() != savedTitle || contentState.text.toString() != savedContent
        }
    }
    Text(
        text = when {
            isSyncing -> "同期中..."
            hasLocalUnsaved || syncState != SyncState.SYNCED -> "端末に保存（未同期）"
            else -> "同期済み ✓"
        },
        style = MaterialTheme.typography.labelLarge,
        color = if (hasLocalUnsaved || syncState != SyncState.SYNCED) {
            Color(0xFFD97706)
        } else {
            MaterialTheme.colorScheme.primary
        }
    )
}

@Composable
private fun EditorChecklistChip(
    contentState: TextFieldState,
    interactiveMode: Boolean,
    onToggle: () -> Unit
) {
    val progressText by remember {
        derivedStateOf {
            val (done, total) = countChecklist(contentState.text.toString())
            if (total > 0) " $done/$total" else ""
        }
    }
    AssistChip(
        onClick = onToggle,
        label = { Text((if (interactiveMode) "編集に戻る" else "チェック操作") + progressText) },
        leadingIcon = {
            Icon(
                imageVector = if (interactiveMode) Icons.Default.Edit else Icons.Default.CheckBox,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
    )
}

@Composable
private fun EditorCharCountText(contentState: TextFieldState) {
    val count by remember {
        derivedStateOf { contentState.text.toString().replace("\n", "").length }
    }
    Text(
        text = "${count}文字",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun InteractiveChecklistView(
    contentState: TextFieldState,
    readOnly: Boolean,
    onContentMutated: (String) -> Unit,
    onCopyLine: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentContent = contentState.text.toString()
    val lines = currentContent.split("\n")
    val checkRegex = remember { Regex("^(\\s*-\\s+\\[)([ xX])(]\\s*)(.*)$") }

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        itemsIndexed(lines) { index, rawLine ->
            val match = checkRegex.find(rawLine)
            if (match != null) {
                val isChecked = match.groupValues[2].equals("x", ignoreCase = true)
                val labelText = match.groupValues[4]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !readOnly) {
                            val mutable = lines.toMutableList()
                            mutable[index] = match.groupValues[1] +
                                (if (isChecked) " " else "x") +
                                match.groupValues[3] +
                                labelText
                            val updated = mutable.joinToString("\n")
                            contentState.setTextAndPlaceCursorAtEnd(updated)
                            onContentMutated(updated)
                        }
                        .padding(vertical = 2.dp)
                ) {
                    Checkbox(
                        checked = isChecked,
                        enabled = !readOnly,
                        onCheckedChange = { checked ->
                            val mutable = lines.toMutableList()
                            mutable[index] = match.groupValues[1] +
                                (if (checked) "x" else " ") +
                                match.groupValues[3] +
                                labelText
                            val updated = mutable.joinToString("\n")
                            contentState.setTextAndPlaceCursorAtEnd(updated)
                            onContentMutated(updated)
                        }
                    )
                    Text(
                        text = labelText,
                        textDecoration = if (isChecked) TextDecoration.LineThrough else TextDecoration.None,
                        color = if (isChecked) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onCopyLine(labelText) }) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "行コピー",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            } else if (rawLine.isBlank()) {
                Spacer(Modifier.height(10.dp))
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = rawLine,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onCopyLine(rawLine) }) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "行コピー",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}
