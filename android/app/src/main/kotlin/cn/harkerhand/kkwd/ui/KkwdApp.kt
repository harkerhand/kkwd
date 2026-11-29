// 应用根 Composable：主题、生命周期与首次配对分流。

package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.harkerhand.kkwd.MainViewModel
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun KkwdApp(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    KkwdTheme(state.settings.themeMode) {
        LaunchedEffect(viewModel) {
            viewModel.messages.collect { message ->
                snackbarHostState.showSnackbar(message)
            }
        }

        LifecycleStartEffect(viewModel) {
            viewModel.setActive(true)
            onStopOrDispose { viewModel.setActive(false) }
        }

        when {
            state.loadingSettings -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MiuixTheme.colorScheme.background),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            state.showScanner -> {
                QrScannerScreen(
                    onClose = viewModel::closeScanner,
                    onServerChosen = { candidate ->
                        viewModel.closeScanner()
                        viewModel.addServer(candidate.token)
                    },
                )
            }

            state.settings.servers.isEmpty() -> {
                PairingScreen(
                    viewModel = viewModel,
                    snackbarHostState = snackbarHostState,
                )
            }

            else -> {
                MainScreen(
                    state = state,
                    viewModel = viewModel,
                    snackbarHostState = snackbarHostState,
                )
            }
        }
    }
}
