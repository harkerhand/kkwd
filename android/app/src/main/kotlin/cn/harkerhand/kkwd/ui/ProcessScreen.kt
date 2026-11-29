// 进程页：搜索、排序、分页与结束单个进程。

package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.matchesFavorite
import cn.harkerhand.kkwd.protocol.KillAction
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SortKey
import cn.harkerhand.kkwd.protocol.SortOrder
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Clear
import top.yukonga.miuix.kmp.icon.extended.FavoritesFill
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.SearchDevice
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

private val WarningColor = Color(0xFFFF9F0A)
private val DangerColor = Color(0xFFE94634)
private val FavoriteColor = Color(0xFFFFB300)

private val sortLabels: List<Pair<SortKey, String>> = listOf(
    SortKey.Cpu to "CPU",
    SortKey.Memory to "内存",
    SortKey.Name to "名称",
)

@Composable
fun ProcessScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    scrollBehavior: ScrollBehavior,
) {
    var detailProcess by remember { mutableStateOf<ProcessInfo?>(null) }
    var pendingSingle by remember { mutableStateOf<Pair<ProcessInfo, KillAction>?>(null) }

    LaunchedEffect(Unit) {
        viewModel.onProcessScreenVisible(true)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.onProcessScreenVisible(false) }
    }

    Column(Modifier.fillMaxSize()) {
        ProcessToolbar(
            state = state,
            onSearchChange = viewModel::updateSearch,
            onSort = viewModel::setSort,
            onToggleOrder = viewModel::toggleOrder,
        )

        ProcessList(
            state = state,
            viewModel = viewModel,
            scrollBehavior = scrollBehavior,
            onOpen = { detailProcess = it },
            onToggleFavorite = viewModel::toggleFavorite,
        )
    }

    if (detailProcess != null) {
        ProcessDetailDialog(
            process = detailProcess!!,
            onDismiss = { detailProcess = null },
            onAction = { process, action ->
                detailProcess = null
                pendingSingle = process to action
            },
        )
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
                when (action) {
                    KillAction.Stop -> viewModel.stopProcess(process.pid)
                    KillAction.Kill -> viewModel.killProcess(process.pid)
                }
            }
        },
        onDismiss = { pendingSingle = null },
    )
}

@Composable
private fun ProcessToolbar(
    state: MainUiState,
    onSearchChange: (String) -> Unit,
    onSort: (SortKey) -> Unit,
    onToggleOrder: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 6.dp),
    ) {
        TextField(
            value = state.processFilter.search,
            onValueChange = onSearchChange,
            label = "搜索进程、路径或用户",
            useLabelAsPlaceholder = true,
            singleLine = true,
            leadingIcon = {
                Icon(
                    imageVector = MiuixIcons.SearchDevice,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 12.dp, end = 8.dp)
                        .size(20.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            },
            trailingIcon = if (state.processFilter.search.isNotEmpty()) {
                {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(
                            imageVector = MiuixIcons.Clear,
                            contentDescription = "清空搜索",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                sortLabels.forEach { (key, label) ->
                    SortChip(
                        label = label,
                        selected = state.processFilter.sort == key,
                        onClick = { onSort(key) },
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            OrderChip(
                order = state.processFilter.order,
                onClick = onToggleOrder,
            )
        }
    }
}

@Composable
private fun SortChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                else MiuixTheme.colorScheme.surfaceContainer,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) MiuixTheme.colorScheme.primary
            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun OrderChip(order: SortOrder, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text = if (order == SortOrder.Desc) "降序 ↓" else "升序 ↑",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun ProcessList(
    state: MainUiState,
    viewModel: MainViewModel,
    scrollBehavior: ScrollBehavior,
    onOpen: (ProcessInfo) -> Unit,
    onToggleFavorite: (ProcessInfo) -> Unit,
) {
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()

    // 下拉刷新、搜索、排序都会触发全量重置；数据回来后直接回到顶部。
    LaunchedEffect(state.processListResetToken) {
        if (state.processListResetToken > 0 && state.processes.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 5
        }
    }

    LaunchedEffect(shouldLoadMore, state.hasMore, state.loadingMore, state.processes.size) {
        if (shouldLoadMore && state.hasMore && !state.loadingMore && state.processes.isNotEmpty()) {
            viewModel.loadMore()
        }
    }

    PullToRefresh(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refreshNow,
        pullToRefreshState = pullState,
        topAppBarScrollBehavior = scrollBehavior,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新完成"),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = 2.dp,
                bottom = 120.dp,
            ),
        ) {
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
                    items(state.processes, key = { it.pid }) { process ->
                        ProcessCard(
                            process = process,
                            favorite = process.matchesFavorite(state.settings.favorites),
                            onClick = { onOpen(process) },
                            onLongPress = { onToggleFavorite(process) },
                        )
                    }
                    if (state.loadingMore) {
                        item { LoadingMoreRow() }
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
    favorite: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val cpuColor = when {
        process.cpuUsage >= 80f -> DangerColor
        process.cpuUsage >= 40f -> WarningColor
        else -> MiuixTheme.colorScheme.primary
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = true,
        onClick = onClick,
        onLongPress = onLongPress,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (favorite) {
                        Icon(
                            imageVector = MiuixIcons.FavoritesFill,
                            contentDescription = "已收藏",
                            modifier = Modifier.size(14.dp),
                            tint = FavoriteColor,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = process.name.ifBlank { "(未命名)" },
                        modifier = Modifier.weight(1f),
                        style = MiuixTheme.textStyles.headline1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatPercent(process.cpuUsage),
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        color = cpuColor,
                    )
                }

                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append("PID ${process.pid}")
                        process.user?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                    },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = process.exe ?: process.status,
                        modifier = Modifier.weight(1f),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatBytes(process.memory),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }

                if (process.cpuUsage > 0.1f) {
                    Spacer(Modifier.height(8.dp))
                    MetricBar(
                        progress = process.cpuUsage / 100f,
                        color = cpuColor.copy(alpha = 0.55f),
                        height = 3.dp,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = MiuixIcons.ChevronForward,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
        }
    }
}

@Composable
private fun ProcessDetailDialog(
    process: ProcessInfo,
    onDismiss: () -> Unit,
    onAction: (ProcessInfo, KillAction) -> Unit,
) {
    OverlayDialog(
        show = true,
        title = process.name.ifBlank { "(未命名)" },
        summary = "PID ${process.pid} · ${process.status}",
        onDismissRequest = onDismiss,
        largeScreen = true,
    ) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider()
            Spacer(Modifier.height(6.dp))

            InfoRow("用户", process.user ?: "—")
            InfoRow("CPU", formatPercent(process.cpuUsage))
            InfoRow("内存", formatBytes(process.memory))
            InfoRow("虚拟内存", formatBytes(process.virtualMemory))
            InfoRow("运行时长", formatUptime(process.runTime))
            InfoRow("启动时间", formatStartTime(process.startTime))
            InfoRow("父进程", process.parentPid?.let { "PID $it" } ?: "—")
            InfoRow("可执行文件", process.exe ?: "—")

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onAction(process, KillAction.Stop) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("优雅结束")
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onAction(process, KillAction.Kill) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    color = MiuixTheme.colorScheme.error,
                    contentColor = MiuixTheme.colorScheme.onError,
                ),
            ) {
                Text("强制结束")
            }
            Spacer(Modifier.height(4.dp))
            TextButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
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
private fun LoadingMoreRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(size = 18.dp, strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = "加载更多…",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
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
                    imageVector = MiuixIcons.ListView,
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
