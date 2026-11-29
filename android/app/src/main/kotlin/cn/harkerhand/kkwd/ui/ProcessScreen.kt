// 进程页：搜索、排序、分页、多选与结束进程。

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
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.protocol.KillAction
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SortKey
import cn.harkerhand.kkwd.protocol.SortOrder
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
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
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.SearchDevice
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

private val WarningColor = Color(0xFFFF9F0A)
private val DangerColor = Color(0xFFE94634)

private val sortLabels: List<Pair<SortKey, String>> = listOf(
    SortKey.Cpu to "CPU",
    SortKey.Memory to "内存",
    SortKey.Name to "名称",
    SortKey.RunTime to "运行时长",
    SortKey.Pid to "PID",
)

@Composable
fun ProcessScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    scrollBehavior: ScrollBehavior,
) {
    var detailProcess by remember { mutableStateOf<ProcessInfo?>(null) }
    var pendingSingle by remember { mutableStateOf<Pair<ProcessInfo, KillAction>?>(null) }
    var pendingBatch by remember { mutableStateOf<KillAction?>(null) }

    LaunchedEffect(Unit) {
        viewModel.onProcessScreenVisible(true)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.onProcessScreenVisible(false) }
    }

    Box(Modifier.fillMaxSize()) {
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
                onToggle = viewModel::toggleSelection,
                onLongPress = viewModel::toggleSelection,
            )
        }

        if (state.selectionMode) {
            BatchActionBar(
                count = state.selectedPids.size,
                onStop = { pendingBatch = KillAction.Stop },
                onKill = { pendingBatch = KillAction.Kill },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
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
        summary = single?.let { (process, action) ->
            val warning = if (action == KillAction.Kill) {
                "强制结束会让进程立即丢失未保存的数据。"
            } else {
                "优雅结束会向窗口发送 WM_CLOSE，仅对带顶层窗口的 GUI 进程有效。"
            }
            "确定要结束 “${process.name}”（PID ${process.pid}）吗？\n\n$warning"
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

    val batch = pendingBatch
    ConfirmDialog(
        show = batch != null,
        title = if (batch == KillAction.Kill) "批量强制结束" else "批量优雅结束",
        summary = "确定要对已选择的 ${state.selectedPids.size} 个进程执行" +
            (if (batch == KillAction.Kill) "强制结束" else "优雅结束") +
            "吗？\n\n" +
            (if (batch == KillAction.Kill) {
                "未保存的数据可能丢失。"
            } else {
                "没有顶层窗口的进程可能无法通过这种方式结束。"
            }),
        confirmText = if (batch == KillAction.Kill) "强制结束" else "结束",
        destructive = batch == KillAction.Kill,
        onConfirm = {
            batch?.let { viewModel.batchAction(it, state.selectedPids.toList()) }
        },
        onDismiss = { pendingBatch = null },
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
        if (state.selectionMode) {
            Text(
                text = "点击进程可加选或取消，长按同样有效",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 6.dp),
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
    onToggle: (Long) -> Unit,
    onLongPress: (Long) -> Unit,
) {
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()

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
                bottom = if (state.selectionMode) 96.dp else 24.dp,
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
                            selectionMode = state.selectionMode,
                            selected = process.pid in state.selectedPids,
                            onClick = {
                                if (state.selectionMode) onToggle(process.pid) else onOpen(process)
                            },
                            onLongPress = { onLongPress(process.pid) },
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
    selectionMode: Boolean,
    selected: Boolean,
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
            if (selectionMode) {
                Checkbox(
                    state = ToggleableState(selected),
                    onClick = null,
                )
                Spacer(Modifier.width(10.dp))
            }

            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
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

            if (!selectionMode) {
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
}

@Composable
private fun BatchActionBar(
    count: Int,
    onStop: () -> Unit,
    onKill: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "已选 $count 个进程",
                modifier = Modifier.weight(1f),
                style = MiuixTheme.textStyles.body1,
            )
            TextButton(
                text = "优雅结束",
                onClick = onStop,
                enabled = count > 0,
            )
            TextButton(
                text = "强制结束",
                onClick = onKill,
                enabled = count > 0,
                colors = ButtonDefaults.textButtonColorsPrimary(),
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
            Text(
                text = "“优雅结束”会发送 WM_CLOSE，相当于点击窗口关闭按钮；控制台或服务进程通常只能强制结束。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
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
            Spacer(Modifier.height(4.dp))
            Text(
                text = when {
                    !connected -> "连接成功后会显示进程列表"
                    hasSearch -> "试试其他关键词或清空搜索"
                    else -> "下拉即可刷新"
                },
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
