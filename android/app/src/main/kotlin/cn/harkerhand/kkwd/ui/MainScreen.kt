// 主界面：进程 / 设置两个标签页。
//
// 底栏使用 Miuix 的悬浮导航栏，贴在系统导航栏上方，内容可以滚动到栏后。

package cn.harkerhand.kkwd.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun MainScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val processScroll = MiuixScrollBehavior(rememberTopAppBarState())

    LaunchedEffect(state.settingsNavigationRequest) {
        if (state.settingsNavigationRequest > 0) selectedTab = 1
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            // Miuix Scaffold 默认把底部 systemBars 也传给内容，
            // 会让页面停在小白条上方。底部由各页面自己的内容间距负责。
            contentWindowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Top),
            topBar = {
                when (selectedTab) {
                    0 -> TopAppBar(
                        title = "kkwd",
                        largeTitle = "进程",
                        actions = {
                            IconButton(onClick = viewModel::refreshNow) {
                                Icon(
                                    imageVector = MiuixIcons.Refresh,
                                    contentDescription = "刷新",
                                )
                            }
                        },
                        scrollBehavior = processScroll,
                    )

                    else -> TopAppBar(
                        title = "kkwd",
                        largeTitle = "设置",
                    )
                }
            },
            snackbarHost = {
                SnackbarHost(
                    snackbarHostState,
                    Modifier.padding(bottom = 112.dp),
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        top = padding.calculateTopPadding(),
                        bottom = padding.calculateBottomPadding(),
                    )
                    .imePadding(),
            ) {
                AnimatedContent(
                    targetState = selectedTab,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        val direction = if (targetState > initialState) 1 else -1
                        slideInHorizontally(
                            animationSpec = tween(durationMillis = 280),
                        ) { width -> direction * width }.togetherWith(
                            slideOutHorizontally(
                                animationSpec = tween(durationMillis = 280),
                            ) { width -> -direction * width },
                        )
                    },
                    label = "mainTabTransition",
                ) { tab ->
                    when (tab) {
                        0 -> ProcessScreen(
                            state = state,
                            viewModel = viewModel,
                            scrollBehavior = processScroll,
                        )

                        else -> SettingsScreen(
                            state = state,
                            viewModel = viewModel,
                        )
                    }
                }
            }
        }

        // Miuix 悬浮导航栏默认会在导航栏上方再留 26dp。
        // 整体下移 18dp，只保留 8dp 间距，让它贴近底部而不是悬在半空。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = 18.dp),
        ) {
            FloatingNavigationBar(
                color = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
            ) {
                FloatingNavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = MiuixIcons.ListView,
                    label = "进程",
                )
                FloatingNavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = MiuixIcons.Settings,
                    label = "设置",
                )
            }
        }

    }
}
