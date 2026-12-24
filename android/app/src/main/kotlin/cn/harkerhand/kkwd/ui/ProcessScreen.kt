// 进程页：本地搜索、排序与结束单个进程。

package cn.harkerhand.kkwd.ui

import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.blur.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.key
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import cn.harkerhand.kkwd.ProcessIcons
import androidx.compose.ui.draw.rotate
import cn.harkerhand.kkwd.identity
import cn.harkerhand.kkwd.protocol.ProcessId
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
import cn.harkerhand.kkwd.matchesQuery
import cn.harkerhand.kkwd.isServiceHost
import cn.harkerhand.kkwd.protocol.KillAction
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.SortKey
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.ScrollBehavior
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
    SortKey.Smart to "智能排序",
    SortKey.Cpu to "CPU",
    SortKey.Memory to "内存",
    SortKey.Name to "名称",
    SortKey.Pid to "PID",
    SortKey.RunTime to "运行时长",
)

private data class ProcessRow(
    val process: ProcessInfo,
    val count: Int = 1,
    val expanded: Boolean = false,
    val member: Boolean = false,
) {
    val key = "${if (member) "member" else "row"}:${process.pid}:${process.creationTime}"
}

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
    var expanded by remember(state.currentServer?.token) { mutableStateOf(emptySet<ProcessId>()) }
    val families = state.groups.members
    LaunchedEffect(families.keys) {
        if (expanded.isNotEmpty()) expanded = expanded.intersect(families.keys)
    }
    val query = state.processFilter.search.trim()
    val rows = remember(state.processes, families, expanded, query) {
        buildList {
            for (process in state.processes) {
                val members = families[process.identity]
                if (members != null && query.isNotEmpty() && !process.matchesQuery(query)) {
                    // 按服务名搜索时直接定位到对应 PID，避免在几十个宿主里二次查找。
                    members.filter { it.matchesQuery(query) }.forEach { add(ProcessRow(it)) }
                    continue
                }
                val open = members != null && process.identity in expanded
                add(ProcessRow(process, members?.size ?: 1, open))
                if (open) members.forEach { add(ProcessRow(it, member = true)) }
            }
        }
    }
    val pullState = rememberPullToRefreshState()
    val padding = PaddingValues(top = topClearance, bottom = bottomClearance)
    var previousReset by remember { mutableStateOf(state.processListResetToken) }
    LaunchedEffect(state.processListResetToken) {
        if (previousReset != state.processListResetToken) {
            previousReset = state.processListResetToken
            listState.scrollToItem(0)
        }
    }
    val stale = state.snapshot.isNotEmpty() &&
        (state.connection != ConnectionState.Connected || state.samples.isEmpty())
    var showNotice by remember { mutableStateOf(false) }
    LaunchedEffect(stale) {
        if (stale) {
            try {
                listState.animateScrollToItem(0)
            } finally {
                showNotice = true
            }
        } else showNotice = false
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
            // 顶部始终占同一个位置，重连时首项不会被新增的提示挤出视口。
            item(key = "notice") {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(6.dp))
                    AnimatedVisibility(
                        visible = showNotice && stale,
                        enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                        exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                    ) {
                        Text("连接中断，正在重连 · 显示上次刷新结果",
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = WarningColor)
                    }
                }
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
                    // 外层按位置固定视口，内层按进程身份重建手势和图标，避免重排带走滚动位置。
                    items(rows) { row ->
                        key(row.key) {
                            val process = row.process
                            ProcessCard(
                                row = row,
                                icons = viewModel.processIcons,
                                server = state.currentServer?.token,
                                ready = state.connection == ConnectionState.Connected && state.samples.isNotEmpty(),
                                modifier = if (row.member) Modifier.animateItem(placementSpec = null) else Modifier,
                                showExeSuffix = state.settings.showExeSuffix,
                                favorite = process.matchesFavorite(state.settings.favorites),
                                onClick = {
                                    if (row.count > 1) {
                                        val id = process.identity
                                        expanded = if (row.expanded) expanded - id else expanded + id
                                    } else if (state.connection == ConnectionState.Connected) {
                                        onOpen(process)
                                    }
                                },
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
private fun ProcessIcon(process: ProcessInfo, icons: ProcessIcons, server: String?, ready: Boolean, size: Dp) {
    var bitmap by remember(server, process.exe) {
        mutableStateOf(server?.let { icons.peek(it, process) })
    }
    LaunchedEffect(server, process.exe, process.pid, process.creationTime, ready) {
        if (server != null) bitmap = icons.load(server, process, ready)
    }
    val image = bitmap
    if (image != null) {
        Image(image.asImageBitmap(), null, Modifier.size(size))
    } else {
        Box(Modifier.size(size).background(MiuixTheme.colorScheme.primary.copy(alpha = 0.09f),
            RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
            Text((process.displayName ?: process.name).take(1).uppercase(), color = MiuixTheme.colorScheme.primary,
                style = MiuixTheme.textStyles.headline1)
        }
    }
    Spacer(Modifier.width(12.dp))
}

@Composable
private fun ProcessCard(
    row: ProcessRow,
    icons: ProcessIcons,
    server: String?,
    ready: Boolean,
    modifier: Modifier,
    showExeSuffix: Boolean,
    favorite: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val process = row.process
    val summary = row.count > 1
    val subtitle = if (summary) "${row.count} 个进程" else "PID ${process.pid}"
    val cpuColor = when {
        process.cpuUsage >= 80f -> DangerColor
        process.cpuUsage >= 40f -> WarningColor
        else -> MiuixTheme.colorScheme.primary
    }

    val name = process.displayName ?: when {
        process.name.isBlank() -> "(未命名)"
        !showExeSuffix && process.name.length > 4 && process.name.endsWith(".exe", ignoreCase = true) ->
            process.name.dropLast(4)
        else -> process.name
    }
    GlassCard(
        modifier = modifier.fillMaxWidth().padding(
            start = if (row.member) 32.dp else 12.dp, end = 12.dp,
            bottom = if (row.expanded || row.member) 6.dp else 12.dp,
        ),
        insideMargin = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        showIndication = true,
        onClick = onClick,
        onLongPress = onLongPress,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProcessIcon(process, icons, server, ready, if (row.member) 28.dp else 36.dp)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (favorite) {
                        Icon(MiuixIcons.Symbol.FavoritesFill.toImageVector(), "已收藏", Modifier.size(14.dp), tint = FavoriteColor)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(name, fontWeight = FontWeight(550), style = MiuixTheme.textStyles.headline1,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(listOfNotNull(subtitle,
                    process.name.takeIf { showExeSuffix && process.displayName != null && it != name },
                    process.user?.takeIf { it.isNotBlank() }).joinToString(" · "),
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
            val angle by animateFloatAsState(if (row.expanded) 90f else 0f, label = "expandGroup")
            Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(),
                when {
                    row.expanded -> "收起进程"
                    summary -> "展开进程"
                    else -> null
                },
                Modifier.size(14.dp).rotate(angle), tint = MiuixTheme.colorScheme.onSurfaceVariantActions)

        }
    }
}

@Composable
internal fun BackButton(onClick: () -> Unit) {
    GlassIconButton(onClick = onClick) {
        Icon(MiuixIcons.Symbol.Back.toImageVector(), "返回")
    }
}

@Composable
internal fun ProcessDialog(
    state: MainUiState,
    selected: ProcessInfo?,
    viewModel: MainViewModel,
    backdrop: Backdrop?,
    onDismiss: () -> Unit,
) {
    // 收起动画结束前保留最后一帧内容。
    var last by remember(state.currentServer?.token) { mutableStateOf<ProcessInfo?>(null) }
    var pending by remember(selected) { mutableStateOf<KillAction?>(null) }
    val original = selected ?: last
    val live = original?.let { target ->
        state.snapshot.find { it.pid == target.pid && it.creationTime == target.creationTime }
    }
    val running = live != null && state.connection == ConnectionState.Connected
    androidx.compose.runtime.SideEffect {
        if (live != null) last = live else if (last == null) last = selected
    }
    GlassDialog(
        show = selected != null,
        backdrop = backdrop,
        largeScreen = false,
        outsideMargin = androidx.compose.ui.unit.DpSize(12.dp, 0.dp),
        onDismissRequest = { if (pending != null) pending = null else onDismiss() },
        onDismissFinished = { last = null },
    ) {
        val process = live ?: last ?: original ?: return@GlassDialog
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProcessIcon(process, viewModel.processIcons, state.currentServer?.token,
                    running && state.samples.isNotEmpty(), 36.dp)
                Text(process.displayName ?: process.name, Modifier.weight(1f), style = MiuixTheme.textStyles.title3,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                GlassIconButton(onClick = { viewModel.toggleFavorite(process) }) {
                    val favorite = process.matchesFavorite(state.settings.favorites)
                    Icon(MiuixIcons.Symbol.FavoritesFill.toImageVector(), if (favorite) "取消收藏" else "收藏",
                        tint = if (favorite) FavoriteColor else MiuixTheme.colorScheme.onSurfaceVariantActions)
                }
            }
            InfoRow("进程名", process.name)
            if (process.isServiceHost) process.displayName?.let { InfoRow("托管服务", it) }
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
            if (!running) return@Column
            Spacer(Modifier.height(12.dp))
            if (process.creationTime == 0L) {
                Text("无法验证进程身份，仅可查看")
                return@Column
            }
            val action = pending
            if (action != null) {
                Text(if (action == KillAction.Kill) "确定强制结束该进程？未保存的数据可能丢失。" else "确定请求该进程退出？")
                Spacer(Modifier.height(12.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (action == null) {
                    GlassDialogButton(onClick = { pending = KillAction.Stop }, modifier = Modifier.weight(1f),
                        role = GlassDialogButtonRole.Primary) { Text("优雅结束") }
                    GlassDialogButton(onClick = { pending = KillAction.Kill }, modifier = Modifier.weight(1f),
                        role = GlassDialogButtonRole.Destructive) { Text("强制结束") }
                } else {
                    GlassDialogButton(onClick = { pending = null }, modifier = Modifier.weight(1f)) { Text("取消") }
                    GlassDialogButton(
                        onClick = {
                            onDismiss()
                            if (action == KillAction.Kill) viewModel.killProcess(process) else viewModel.stopProcess(process)
                        },
                        modifier = Modifier.weight(1f),
                        role = if (action == KillAction.Kill) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
                    ) { Text(if (action == KillAction.Kill) "强制结束" else "确认结束") }
                }
            }
        }
    }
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
