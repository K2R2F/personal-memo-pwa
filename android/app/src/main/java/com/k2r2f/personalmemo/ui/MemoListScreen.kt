package com.k2r2f.personalmemo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.k2r2f.personalmemo.data.local.MemoEntity
import com.k2r2f.personalmemo.data.local.SyncState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoListScreen(
    uiState: MemoViewModel.UiState,
    onSelectFilter: (MemoViewModel.Filter) -> Unit,
    onSearchChange: (String) -> Unit,
    onOpenMemo: (MemoEntity) -> Unit,
    onCreateMemo: () -> Unit,
    onSyncNow: () -> Unit,
    onSwitchUser: () -> Unit,
    onOpenSettings: () -> Unit,
    onClearSnackbar: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val user = uiState.activeUser

    LaunchedEffect(uiState.snackbarMessage) {
        uiState.snackbarMessage?.let {
            snackbarHostState.showSnackbar(it)
            onClearSnackbar()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { onSwitchUser() }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(user?.avatarColor ?: "#0f766e")),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = user?.displayName?.take(1).orEmpty().ifEmpty { "?" },
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = user?.displayName.orEmpty(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (uiState.pendingCount > 0) {
                                    "未同期 ${uiState.pendingCount}件"
                                } else {
                                    "同期済み"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (uiState.pendingCount > 0) {
                                    Color(0xFFD97706)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onSyncNow, enabled = !uiState.isSyncing) {
                        if (uiState.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            BadgedBox(
                                badge = {
                                    if (uiState.pendingCount > 0) {
                                        Badge { Text(uiState.pendingCount.toString()) }
                                    }
                                }
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = "今すぐ同期")
                            }
                        }
                    }
                    IconButton(onClick = onSwitchUser) {
                        Icon(Icons.Default.Person, contentDescription = "ユーザー切替")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "設定")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateMemo,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Default.Add, contentDescription = "新しいメモ")
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp)
        ) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("メモ・#番号で検索...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = "検索クリア")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val tabs = listOf(
                    MemoViewModel.Filter.MINE to "自分 ${uiState.mineCount}",
                    MemoViewModel.Filter.ALL to "全員 ${uiState.allCount}",
                    MemoViewModel.Filter.TRASH to "ゴミ箱 ${uiState.trashCount}"
                )
                tabs.forEachIndexed { idx, (filter, label) ->
                    SegmentedButton(
                        selected = uiState.filter == filter,
                        onClick = { onSelectFilter(filter) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabs.size)
                    ) {
                        Text(label, maxLines = 1)
                    }
                }
            }

            if (uiState.syncStatusText.isNotBlank() || uiState.lastSyncAt.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                val triggerPart = if (uiState.lastSyncTrigger.isNotBlank()) " [${uiState.lastSyncTrigger}]" else ""
                val timePart = if (uiState.lastSyncAt.isNotBlank()) "${formatDisplayTime(uiState.lastSyncAt)}$triggerPart ・ " else ""
                Text(
                    text = timePart + uiState.syncStatusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.height(8.dp))

            PullToRefreshBox(
                isRefreshing = uiState.isSyncing,
                onRefresh = onSyncNow,
                modifier = Modifier.weight(1f)
            ) {
                val memos = uiState.filteredMemos
                if (memos.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                uiState.searchQuery.isNotBlank() -> "一致するメモがありません"
                                uiState.filter == MemoViewModel.Filter.TRASH -> "ゴミ箱は空です"
                                uiState.filter == MemoViewModel.Filter.MINE -> "自分のメモはまだありません\n右下の「＋」からオフラインでも作成できます"
                                else -> "共有メモはまだありません"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 84.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(memos, key = { it.memoId }) { memo ->
                            MemoListCard(
                                memo = memo,
                                showOwner = uiState.filter != MemoViewModel.Filter.MINE,
                                onClick = { onOpenMemo(memo) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoListCard(
    memo: MemoEntity,
    showOwner: Boolean,
    onClick: () -> Unit
) {
    val isPending = memo.syncState != SyncState.SYNCED
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (memo.pinned && !memo.archived) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = "ピン留め",
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (memo.isPrivate) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = "自分のみ",
                        tint = Color(0xFFD97706),
                        modifier = Modifier.size(15.dp)
                    )
                }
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
                Text(
                    text = memo.title.ifBlank { "無題のメモ" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (showOwner && memo.ownerName.isNotBlank()) {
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
            }

            val snippet = memo.content
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?: "本文なし"
            Text(
                text = snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatDisplayTime(memo.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val (done, total) = countChecklist(memo.content)
                    if (total > 0) {
                        Text(
                            text = "☑ $done/$total",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (isPending) Icons.Default.CloudUpload else Icons.Default.CloudDone,
                        contentDescription = if (isPending) "未同期" else "同期済み",
                        tint = if (isPending) Color(0xFFD97706) else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

fun countChecklist(content: String): Pair<Int, Int> {
    var done = 0
    var total = 0
    val regex = Regex("^\\s*-\\s+\\[([ xX])]\\s*")
    content.lineSequence().forEach { line ->
        val m = regex.find(line)
        if (m != null) {
            total += 1
            if (m.groupValues[1].equals("x", ignoreCase = true)) done += 1
        }
    }
    return done to total
}

private val formatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")

fun formatDisplayTime(iso: String): String {
    return try {
        if (iso.isBlank()) "" else Instant.parse(iso).atZone(ZoneId.systemDefault()).format(formatter)
    } catch (_: Exception) {
        iso
    }
}
