// 进程页：本地搜索、排序与结束单个进程。

package cn.harkerhand.kkwd.ui

import androidx.compose.runtime.key
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.matchesFavorite
import cn.harkerhand.kkwd.protocol.KillAction
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SortKey
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Clear
import top.yukonga.miuix.kmp.icon.symbol.FavoritesFill
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val WarningColor = Color(0xFFFF9F0A)
private val DangerColor = Color(0xFFE94634)
private val FavoriteColor = Color(0xFFFFB300)

internal val sortLabels: List<Pair<SortKey, String>> = listOf(
    SortKey.Cpu to "CPU",
    SortKey.Memory to "内存",
    SortKey.Name to "名称",
    SortKey.Pid to "PID",
    SortKey.RunTime to "运行时长",
)

@Composable
fun ProcessScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    topClearance: Dp,
    bottomClearance: Dp,
    scrollBehavior: ScrollBehavior,
    listState: LazyListState,
    onOpen: (ProcessInfo) -> Unit,
    searching: Boolean,
) {
    val pullState = rememberPullToRefreshState()
    val padding = PaddingValues(top = topClearance + 6.dp, bottom = bottomClearance)
    var previousReset by remember { mutableStateOf(state.processListResetToken) }
    LaunchedEffect(state.processListResetToken) {
        if (previousReset != state.processListResetToken) {
            previousReset = state.processListResetToken
            listState.scrollToItem(0)
        }
    }
    PullToRefresh(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refreshNow,
        pullToRefreshState = pullState,
        contentPadding = padding,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新完成"),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().then(
                if (searching) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
            ),
            contentPadding = padding,
            overscrollEffect = null,
        ) {
            if (state.connection != ConnectionState.Connected && state.snapshot.isNotEmpty()) {
                item { Text("正在重连 · 显示上次刷新结果", Modifier.padding(16.dp), color = WarningColor) }
            }
            when {
                state.processes.isEmpty() && state.processLoading -> {
                    item { LoadingCard() }
                }

                state.processes.isEmpty() -> {
                    item {
                        EmptyProcessState(
                            connected = state.connection == ConnectionState.Connected,
                            hasSearch = state.processFilter.search.isNotBlank(),
                        )
                    }
                }

                else -> {
                    // 外层按排名定位，避免自动重排时滚动位置跟着 PID 跳动。
                    // 内层绑定进程身份，行被替换时取消原进程的按压手势。
                    items(state.processes) { process ->
                        key(process.pid, process.creationTime) {
                            ProcessCard(
                                process = process,
                                showExeSuffix = state.settings.showExeSuffix,
                                favorite = process.matchesFavorite(state.settings.favorites),
                                onClick = { if (state.connection == ConnectionState.Connected) onOpen(process) },
                                onLongPress = { viewModel.toggleFavorite(process) },
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun ProcessCard(
    process: ProcessInfo,
    showExeSuffix: Boolean,
    favorite: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val cpuColor = when {
        process.cpuUsage >= 80f -> DangerColor
        process.cpuUsage >= 40f -> WarningColor
        else -> MiuixTheme.colorScheme.primary
    }

    val name = when {
        process.name.isBlank() -> "(未命名)"
        !showExeSuffix && process.name.length > 4 && process.name.endsWith(".exe", ignoreCase = true) ->
            process.name.dropLast(4)
        else -> process.name
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
        insideMargin = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        showIndication = true,
        onClick = onClick,
        onLongPress = onLongPress,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (favorite) {
                        Icon(MiuixIcons.Symbol.FavoritesFill.toImageVector(), "已收藏", Modifier.size(14.dp), tint = FavoriteColor)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(name, fontWeight = FontWeight(550), style = MiuixTheme.textStyles.headline1,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(listOfNotNull("PID ${process.pid}", process.user?.takeIf { it.isNotBlank() }).joinToString(" · "),
                    style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(formatPercent(process.cpuUsage), color = cpuColor, style = MiuixTheme.textStyles.footnote2,
                    modifier = Modifier.background(cpuColor.copy(alpha = 0.08f), RoundedCornerShape(5.dp)).padding(horizontal = 4.dp))
                Text(formatBytes(process.memory), style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            Spacer(Modifier.width(8.dp))
            Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), null, Modifier.size(14.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantActions)
        }
    }
}

@Composable
internal fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(MiuixIcons.Symbol.Back.toImageVector(), "返回")
    }
}

@Composable
internal fun DetailsPage(
    state: MainUiState,
    selected: ProcessInfo?,
    viewModel: MainViewModel,
    top: Dp,
    bottom: Dp,
    onDismiss: () -> Unit,
) {
    var pendingSingle by remember(selected) { mutableStateOf<Pair<ProcessInfo, KillAction>?>(null) }
    val favorites = state.settings.favorites
    val visible = if (selected != null) listOf(selected) else state.snapshot.filter {
        (state.processFilter.showHidden || it.creationTime != 0L) && it.matchesFavorite(favorites)
    }.sortedBy { it.pid }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = top + 12.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (visible.isEmpty()) {
            item { KkwdCard { Text("暂无运行中的收藏进程", color = MiuixTheme.colorScheme.onSurfaceVariantSummary) } }
        }
        items(visible, key = { "${it.pid}-${it.creationTime}" }) item@{ original ->
            val live = if (selected == null) original else state.snapshot.find {
                it.pid == original.pid && it.creationTime == original.creationTime
            }
            val process = live ?: original
            val running = live != null && state.connection == ConnectionState.Connected
            KkwdCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(process.name, Modifier.weight(1f), style = MiuixTheme.textStyles.title3)
                    IconButton(onClick = { viewModel.toggleFavorite(process) }) {
                        val favorite = process.matchesFavorite(state.settings.favorites)
                        Icon(MiuixIcons.Symbol.FavoritesFill.toImageVector(), if (favorite) "取消收藏" else "收藏",
                            tint = if (favorite) FavoriteColor else MiuixTheme.colorScheme.onSurfaceVariantActions)
                    }
                }
                InfoRow("PID", process.pid.toString())
                InfoRow("状态", if (state.connection != ConnectionState.Connected) "未连接" else if (running) process.status else "进程已退出")
                InfoRow("用户", process.user ?: "—")
                InfoRow("CPU", formatPercent(process.cpuUsage))
                InfoRow("内存", formatBytes(process.memory))
                InfoRow("虚拟内存", formatBytes(process.virtualMemory))
                InfoRow("运行时长", formatUptime(process.runTime))
                InfoRow("启动时间", formatStartTime(process.startTime))
                InfoRow("父进程", process.parentPid?.let { "PID $it" } ?: "—")
                InfoRow("可执行文件", process.exe ?: "—")

            }
            if (!running) return@item
            Spacer(Modifier.height(12.dp))
            if (process.creationTime == 0L) {
                Text("无法验证进程身份，仅可查看", Modifier.padding(horizontal = 16.dp))
                return@item
            }
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { pendingSingle = process to KillAction.Stop },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text("优雅结束")
                }
                Button(
                    onClick = { pendingSingle = process to KillAction.Kill },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        color = MiuixTheme.colorScheme.error,
                        contentColor = MiuixTheme.colorScheme.onError,
                    ),
                ) {
                    Text("强制结束")
                }
            }
        }
    }
    val single = pendingSingle
    ConfirmDialog(
        show = single != null,
        title = when (single?.second) {
            KillAction.Stop -> "优雅结束进程"
            KillAction.Kill -> "强制结束进程"
            null -> ""
        },
        summary = single?.let { (process, _) ->
            "确定要结束 “${process.name}”（PID ${process.pid}）吗？"
        }.orEmpty(),
        confirmText = if (single?.second == KillAction.Kill) "强制结束" else "结束",
        destructive = single?.second == KillAction.Kill,
        onConfirm = {
            single?.let { (process, action) ->
                if (selected != null) onDismiss()
                when (action) {
                    KillAction.Stop -> viewModel.stopProcess(process)
                    KillAction.Kill -> viewModel.killProcess(process)
                }
            }
        },
        onDismiss = { pendingSingle = null },
    )
}

@Composable
private fun LoadingCard() {
    KkwdCard(modifier = Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(size = 22.dp, strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                text = "正在加载进程列表…",
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun EmptyProcessState(connected: Boolean, hasSearch: Boolean) {
    KkwdCard(modifier = Modifier.padding(top = 8.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MiuixIcons.Symbol.ListView.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = when {
                    !connected -> "尚未连接服务器"
                    hasSearch -> "没有匹配的进程"
                    else -> "暂无进程数据"
                },
                style = MiuixTheme.textStyles.body1,
            )
        }
    }
}
