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
import cn.harkerhand.kkwd.PairingMode
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun KkwdApp(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    KkwdTheme {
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

            else -> {
                // 扫码页覆盖在当前页面上，而不是替换当前页面。
                // 这样从设置进入扫码后，关闭时会直接露出原来的设置页。
                Box(Modifier.fillMaxSize()) {
                    if (state.settings.servers.isEmpty()) {
                        PairingScreen(
                            showTokenDialog = state.pairing == PairingMode.Text,
                            viewModel = viewModel,
                            snackbarHostState = snackbarHostState,
                        )
                    } else {
                        MainScreen(
                            state = state,
                            viewModel = viewModel,
                            snackbarHostState = snackbarHostState,
                        )
                    }

                    state.pairing?.takeUnless { it == PairingMode.Text }?.let { mode ->
                        QrScannerScreen(
                            mode = mode,
                            onScan = viewModel::openScanner,
                            onParsed = viewModel::chooseAddress,
                            onClose = viewModel::closePairing,
                            onServerChosen = { candidate ->
                                viewModel.closePairing()
                                viewModel.addServer(candidate.token)
                            },
                        )
                    }
                }
            }
        }
    }
}
