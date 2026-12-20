package com.k2r2f.personalmemo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.k2r2f.personalmemo.BuildConfig

@Composable
fun SettingsDialog(
    uiState: MemoViewModel.UiState,
    onDismiss: () -> Unit,
    onSaveSettings: (String, Boolean, Boolean, Boolean?) -> Unit
) {
    var gasUrl by remember { mutableStateOf(uiState.gasApiUrl) }
    var autoSync by remember { mutableStateOf(uiState.autoSyncEnabled) }
    var wifiOnly by remember { mutableStateOf(uiState.wifiOnlySync) }
    var darkTheme by remember { mutableStateOf(uiState.darkThemeOverride) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("同期・アプリ設定") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = gasUrl,
                    onValueChange = { gasUrl = it },
                    label = { Text("GAS ウェブアプリ URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自動同期（ネット復帰・定期）", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "OFFにすると手動同期ボタンのみで同期します",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = autoSync, onCheckedChange = { autoSync = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Wi-Fi 接続時のみ自動同期", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = wifiOnly,
                        enabled = autoSync,
                        onCheckedChange = { wifiOnly = it }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("ダークモード固定", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = darkTheme == true,
                        onCheckedChange = { checked -> darkTheme = if (checked) true else false }
                    )
                }

                if (uiState.lastSyncAt.isNotBlank()) {
                    val triggerPart = if (uiState.lastSyncTrigger.isNotBlank()) " [${uiState.lastSyncTrigger}]" else ""
                    Text(
                        text = "最終同期: ${formatDisplayTime(uiState.lastSyncAt)}$triggerPart",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = "アプリバージョン: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSaveSettings(gasUrl, autoSync, wifiOnly, darkTheme) }) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル")
            }
        }
    )
}
