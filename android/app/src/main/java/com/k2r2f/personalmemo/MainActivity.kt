package com.k2r2f.personalmemo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.k2r2f.personalmemo.ui.MemoEditorScreen
import com.k2r2f.personalmemo.ui.MemoListScreen
import com.k2r2f.personalmemo.ui.MemoViewModel
import com.k2r2f.personalmemo.ui.SettingsDialog
import com.k2r2f.personalmemo.ui.UserSelectScreen
import com.k2r2f.personalmemo.ui.theme.PersonalMemoTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MemoApp
        setContent {
            val vm: MemoViewModel = viewModel(
                factory = MemoViewModel.factory(app)
            )
            val uiState by vm.uiState.collectAsStateWithLifecycle()
            val lifecycleOwner = LocalLifecycleOwner.current

            // ON_START（一覧画面復帰時）と ON_STOP（アプリを閉じた時）の区切り同期
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> vm.onAppForegrounded()
                        Lifecycle.Event.ON_STOP -> vm.onAppBackgrounded()
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            val darkTheme = uiState.darkThemeOverride ?: isSystemInDarkTheme()
            PersonalMemoTheme(darkTheme = darkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    when {
                        uiState.activeUser == null -> {
                            UserSelectScreen(
                                uiState = uiState,
                                onSelectUser = vm::selectUser,
                                onRegisterUser = vm::registerUser,
                                onRefreshUsers = vm::refreshUserList,
                                onOpenSettings = vm::openSettings
                            )
                        }
                        uiState.screen == MemoViewModel.Screen.EDITOR && uiState.activeMemo != null -> {
                            MemoEditorScreen(
                                uiState = uiState,
                                onBackToList = vm::leaveEditorToList,
                                onSaveDraftLocal = vm::saveDraftLocal,
                                onTogglePin = vm::toggleActivePin,
                                onTogglePrivacy = vm::toggleActivePrivacy,
                                onArchive = vm::archiveActiveMemo,
                                onRestore = vm::restoreActiveMemo,
                                onDeleteForever = vm::deleteActiveMemoForever,
                                onSyncManual = vm::flushAndSyncManual,
                                onClearSnackbar = vm::clearSnackbar
                            )
                        }
                        else -> {
                            MemoListScreen(
                                uiState = uiState,
                                onSelectFilter = vm::setFilter,
                                onSearchChange = vm::setSearchQuery,
                                onOpenMemo = vm::openMemo,
                                onCreateMemo = vm::createNewMemo,
                                onSyncNow = { vm.syncNow(manual = true) },
                                onSwitchUser = vm::switchUser,
                                onOpenSettings = vm::openSettings,
                                onClearSnackbar = vm::clearSnackbar
                            )
                        }
                    }

                    if (uiState.showSettings) {
                        SettingsDialog(
                            uiState = uiState,
                            onDismiss = vm::closeSettings,
                            onSaveSettings = vm::updateSettings
                        )
                    }
                }
            }
        }
    }
}
