package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.protocol.NetworkInfo
import cn.harkerhand.kkwd.protocol.SystemResponse
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ConnectionSpeed
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.symbol.toImageVector
import java.util.Locale
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun PerformanceScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    top: Dp,
    bottom: Dp,
    scroll: ScrollBehavior,
    list: LazyListState,
    perCore: Boolean,
    onModeChange: (Boolean) -> Unit,
) {
    val connected = state.connection == ConnectionState.Connected
    val stats = state.samples.lastOrNull()?.system
    val padding = PaddingValues(top = top + 6.dp, bottom = bottom)
    PullToRefresh(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refreshNow,
        pullToRefreshState = rememberPullToRefreshState(),
        contentPadding = padding,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新完成"),
    ) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            contentPadding = padding,
            overscrollEffect = null,
        ) {
            if (!connected || stats == null) {
                item {
                    KkwdCard(Modifier.padding(bottom = 12.dp)) {
                        Text(when {
                            state.currentServer == null -> "请先在设置中添加服务器"
                            connected -> "正在读取性能数据…"
                            stats != null -> "连接中断 · 显示上次刷新结果"
                            else -> "正在连接服务器…"
                        })
                    }
                }
            }
            if (stats != null) {
                item("cpu") {
                    val color = MiuixTheme.colorScheme.primary
                    val hasCores = stats.perCoreUsage.isNotEmpty()
                    MetricCard("CPU", state.serverInfo?.cpuBrand, null, color, action = {
                        if (hasCores) {
                            GlassIconButton(onClick = { onModeChange(!perCore) }) {
                                val icon = if (perCore) MiuixIcons.Symbol.ConnectionSpeed else MiuixIcons.Symbol.GridView
                                Icon(
                                    icon.toImageVector(),
                                    if (perCore) "切换到总体" else "切换到分核",
                                    Modifier.size(24.dp),
                                )
                            }
                        }
                    }) {
                        val clocks = stats.perCoreMhz.filter { it > 0 }
                        val frequency = if (clocks.isEmpty()) null else "%.2f GHz".us(clocks.average() / 1000)
                        SensorLine(frequency, stats.cpuTemperatureC, stats.cpuPowerW)
                        if (perCore && hasCores) {
                            CoreGrid(state.samples, color)
                        } else {
                            Trend(state.samples.map { it.system.cpuUsage }, color)
                        }
                        Capacity("内存", stats.memoryUsed, stats.memoryTotal, color)
                    }
                }
                stats.gpus.forEachIndexed { index, gpu ->
                    item("gpu-$index") {
                        val color = Color(0xFF0CA482)
                        val title = if (stats.gpus.size == 1) "GPU" else "GPU $index"
                        MetricCard(title, gpu.model ?: gpu.vendor, gpu.usage, color) {
                            SensorLine(gpu.clockMhz?.let { "$it MHz" }, gpu.temperatureC, gpu.powerW)
                            val values = state.samples.asReversed().map {
                                it.system.gpus.getOrNull(index)?.takeIf { old -> old.model == gpu.model }?.usage
                            }.takeWhile { it != null }.filterNotNull().asReversed()
                            if (values.isNotEmpty()) Trend(values, color)
                            Capacity("显存", gpu.usedMemory, gpu.totalMemory, color)
                        }
                    }
                }
                stats.networks.forEach { network ->
                    item("network-${network.mac}-${network.name}") {
                        NetworkCard(network, state.samples)
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkCard(network: NetworkInfo, samples: List<SystemResponse>) {
    val download = MiuixTheme.colorScheme.primary
    val upload = Color(0xFF0CA482)
    var expanded by rememberSaveable(network.name, network.mac) { mutableStateOf(false) }
    val history = remember(samples, network.name, network.mac) {
        samples.asReversed().map { sample ->
            sample.system.networks.find { it.name == network.name && it.mac == network.mac }
        }.takeWhile { it?.downloadBps != null && it.uploadBps != null }.filterNotNull().asReversed()
    }
    val peak = history.maxOfOrNull { maxOf(it.downloadBps ?: 0L, it.uploadBps ?: 0L) } ?: 0L
    // 两个方向共用同一纵轴，以 2 的幂向上取整，避免轻微波动时反复缩放。
    val scale = if (peak <= 1024L) 1024L else java.lang.Long.highestOneBit(peak - 1) * 2
    KkwdCard(Modifier.padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().clickable(
            onClickLabel = if (expanded) "收起网卡地址" else "查看网卡地址",
        ) { expanded = !expanded }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("网络", style = MiuixTheme.textStyles.title3)
                Spacer(Modifier.width(12.dp))
                Text(network.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (expanded) "收起" else "地址", color = download, style = MiuixTheme.textStyles.footnote2)
            }
            if (network.model.isNotBlank() && network.model != network.name) {
                Text(network.model, style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        if (expanded) {
            InfoRow("IP", network.ip ?: "—")
            InfoRow("MAC", network.mac)
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Text("↓ " + formatRate(network.downloadBps), Modifier.weight(1f), color = download,
                style = MiuixTheme.textStyles.headline1)
            Text("↑ " + formatRate(network.uploadBps), Modifier.weight(1f), color = upload,
                style = MiuixTheme.textStyles.headline1)
        }
        Trend(
            values = history.map { (it.downloadBps ?: 0L) * 100f / scale },
            color = download,
            secondary = history.map { (it.uploadBps ?: 0L) * 100f / scale },
            secondaryColor = upload,
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text("已接收 " + formatBytes(network.received), Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2)
            Text("已发送 " + formatBytes(network.sent), Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2)
        }
    }
}

private fun formatRate(bytes: Long?) = bytes?.let { formatBytes(it) + "/s" } ?: "—"

private fun String.us(value: Number) = String.format(Locale.US, this, value)

@Composable
private fun MetricCard(
    title: String,
    model: String?,
    usage: Float?,
    color: Color,
    action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    KkwdCard(Modifier.padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MiuixTheme.textStyles.title3)
            usage?.let { Text(formatPercent(it), color = color, style = MiuixTheme.textStyles.title3) }
            action()
        }
        if (!model.isNullOrBlank()) {
            Text(model, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        content()
    }
}

@Composable
private fun SensorLine(clock: String?, temperature: Float?, power: Float?) {
    val metrics = listOfNotNull(clock, temperature?.let { "%.1f °C".us(it) }, power?.let { "%.1f W".us(it) })
    if (metrics.isNotEmpty()) Text(metrics.joinToString("   ·   "), Modifier.padding(top = 8.dp))
}

@Composable
private fun Capacity(label: String, used: Long?, total: Long?, color: Color) {
    if (used == null || total == null || total <= 0) return
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, Modifier.weight(1f))
        Text("${formatBytes(used)} / ${formatBytes(total)}")
    }
    MetricBar(used.toFloat() / total, color)
}

@Composable
private fun CoreGrid(samples: List<SystemResponse>, color: Color) {
    val stats = samples.last().system
    val histories = remember(samples) {
        stats.perCoreUsage.indices.map { i ->
            samples.mapNotNull { it.system.perCoreUsage.getOrNull(i) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        val columns = ((maxWidth + 6.dp) / 82.dp).toInt().coerceIn(1, 8)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            stats.perCoreUsage.indices.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { i ->
                        val mhz = stats.perCoreMhz.getOrNull(i)?.takeIf { it > 0 }
                        Column(
                            Modifier.weight(1f)
                                .background(color.copy(alpha = 0.065f), RoundedCornerShape(12.dp))
                                .padding(top = 6.dp, bottom = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(mhz?.let { "$it MHz" } ?: "—", style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            Trend(histories[i], color, height = 38.dp, compact = true)
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

// 横轴为最近 60 次采样，纵轴固定为 0–100%，缺少历史时从右侧开始绘制。
@Composable
private fun Trend(
    values: List<Float>,
    color: Color,
    height: Dp = 96.dp,
    compact: Boolean = false,
    secondary: List<Float> = emptyList(),
    secondaryColor: Color = color,
) {
    Canvas(Modifier.fillMaxWidth().padding(top = if (compact) 2.dp else 12.dp).height(height)) {
        val w = size.width - 6.dp.toPx()
        val h = size.height - 6.dp.toPx()
        val inset = 3.dp.toPx()
        val divisions = 2
        for (i in 0..divisions) {
            val y = inset + h * i / divisions
            drawLine(color.copy(alpha = 0.13f), Offset(inset, y), Offset(w + inset, y), 1.dp.toPx())
        }
        fun series(values: List<Float>, color: Color) {
            if (values.isEmpty()) return
            val line = Path()
            val start = inset + w * (60 - values.size) / 59
            var end = Offset.Zero
            values.forEachIndexed { i, value ->
                end = Offset(start + w * i / 59, inset + h * (1f - value.coerceIn(0f, 100f) / 100f))
                if (i == 0) line.moveTo(end.x, end.y) else line.lineTo(end.x, end.y)
            }
            drawPath(line, color, style = Stroke(if (compact) 1.25.dp.toPx() else 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            line.lineTo(end.x, inset + h)
            line.lineTo(start, inset + h)
            line.close()
            drawPath(line, Brush.verticalGradient(listOf(color.copy(alpha = 0.24f), Color.Transparent)))
            drawCircle(color, if (compact) 1.75.dp.toPx() else inset, end)
        }
        series(values, color)
        series(secondary, secondaryColor)
    }
}
