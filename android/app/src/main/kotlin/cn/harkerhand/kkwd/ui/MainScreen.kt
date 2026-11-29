// 主界面：概览 / 进程 / 设置三个标签页。

package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.SelectAll
import top.yukonga.miuix.kmp.icon.extended.Settings

@Composable
fun MainScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    // 每个标签页使用独立的滚动状态，避免 SmallTopAppBar 与大型 TopAppBar 互相影响。
    val dashboardScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val processScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val settingsScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val serverLabel = state.currentServer?.label ?: "未配置服务器"

    val connectionLabel = when (state.connection) {
        ConnectionState.Connected -> "已连接 · $serverLabel"
        ConnectionState.Connecting -> "正在连接 · $serverLabel"
        ConnectionState.Disconnected -> serverLabel
    }

    Scaffold(
        topBar = {
            when (selectedTab) {
                0 -> TopAppBar(
                    title = "kkwd",
                    largeTitle = "概览",
                    subtitle = connectionLabel,
                    actions = {
                        IconButton(onClick = viewModel::refreshNow) {
                            Icon(
                                imageVector = MiuixIcons.Refresh,
                                contentDescription = "刷新",
                            )
                        }
                    },
                    scrollBehavior = dashboardScroll,
                )

                1 -> if (state.selectionMode) {
                    SmallTopAppBar(
                        title = "已选择 ${state.selectedPids.size} 项",
                        subtitle = "共 ${state.processTotal} 个进程",
                        navigationIcon = {
                            IconButton(onClick = viewModel::clearSelection) {
                                Icon(
                                    imageVector = MiuixIcons.Close,
                                    contentDescription = "退出多选",
                                )
                            }
                        },
                        actions = {
                            TextButton(
                                text = "全选",
                                onClick = viewModel::selectAllLoaded,
                            )
                        },
                        scrollBehavior = processScroll,
                    )
                } else {
                    SmallTopAppBar(
                        title = "进程",
                        subtitle = "共 ${state.processTotal} 个",
                        actions = {
                            IconButton(onClick = viewModel::beginSelectionMode) {
                                Icon(
                                    imageVector = MiuixIcons.SelectAll,
                                    contentDescription = "多选",
                                )
                            }
                            IconButton(onClick = viewModel::refreshNow) {
                                Icon(
                                    imageVector = MiuixIcons.Refresh,
                                    contentDescription = "刷新",
                                )
                            }
                        },
                        scrollBehavior = processScroll,
                    )
                }

                else -> TopAppBar(
                    title = "kkwd",
                    largeTitle = "设置",
                    subtitle = connectionLabel,
                    scrollBehavior = settingsScroll,
                )
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = MiuixIcons.Home,
                    label = "概览",
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = MiuixIcons.ListView,
                    label = "进程",
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = MiuixIcons.Settings,
                    label = "设置",
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
            when (selectedTab) {
                0 -> DashboardScreen(
                    state = state,
                    viewModel = viewModel,
                    scrollBehavior = dashboardScroll,
                )

                1 -> ProcessScreen(
                    state = state,
                    viewModel = viewModel,
                    scrollBehavior = processScroll,
                )

                else -> SettingsScreen(
                    state = state,
                    viewModel = viewModel,
                    scrollBehavior = settingsScroll,
                )
            }
        }
    }
}
