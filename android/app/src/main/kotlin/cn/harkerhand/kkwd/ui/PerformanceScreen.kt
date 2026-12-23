package cn.harkerhand.kkwd.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import cn.harkerhand.kkwd.matchesFavorite
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SystemStats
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
    open: (ProcessInfo) -> Unit,
) {
    val connected = state.connection == ConnectionState.Connected
    val stats = state.samples.lastOrNull()?.system
    val padding = PaddingValues(top = top + 6.dp, bottom = bottom)
    val favorites = remember(state.snapshot, state.processFilter.showHidden, state.settings.favorites) {
        state.snapshot.filter {
            (state.processFilter.showHidden || it.creationTime != 0L) && it.matchesFavorite(state.settings.favorites)
        }.sortedBy { it.pid }
    }
    var expanded by rememberSaveable(state.currentServer?.token) { mutableStateOf(false) }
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
                    MetricCard("CPU", state.serverInfo?.cpuBrand, stats.cpuUsage, color) {
                        val clocks = stats.perCoreMhz.filter { it > 0 }
                        SensorLine(
                            if (clocks.isEmpty()) null else "平均 %.2f GHz".us(clocks.average() / 1000),
                            stats.cpuTemperatureC, stats.cpuPowerW,
                        )
                        Trend(state.samples.map { it.system.cpuUsage }, color)
                        if (stats.perCoreUsage.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(top = 12.dp)) {
                                Text("${stats.perCoreUsage.size} 个逻辑处理器", Modifier.weight(1f))
                                Text(if (expanded) "收起" else "展开", color = color)
                            }
                            AnimatedVisibility(expanded) { CoreGrid(stats, color) }
                        }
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
                if (stats.memoryTotal > 0) {
                    item("memory") {
                        val color = Color(0xFF9170E8)
                        val percent = 100f * stats.memoryUsed / stats.memoryTotal
                        MetricCard("内存", state.serverInfo?.memoryDescription, percent, color) {
                            Capacity("已用", stats.memoryUsed, stats.memoryTotal, color)
                        }
                    }
                }
                item {
                    Text("收藏进程", Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        style = MiuixTheme.textStyles.headline1)
                }
                if (favorites.isEmpty()) {
                    item { KkwdCard { Text("暂无运行中的收藏进程", color = MiuixTheme.colorScheme.onSurfaceVariantSummary) } }
                }
                items(favorites, key = { "${it.pid}-${it.creationTime}" }) { process ->
                    ProcessCard(process, state.settings.showExeSuffix, true,
                        onClick = { if (connected) open(process) },
                        onLongPress = { viewModel.toggleFavorite(process) })
                }
            }
        }
    }
}

private fun String.us(value: Number) = String.format(Locale.US, this, value)

@Composable
private fun MetricCard(
    title: String,
    model: String?,
    usage: Float?,
    color: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    KkwdCard(Modifier.padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MiuixTheme.textStyles.title3)
            usage?.let { Text(formatPercent(it), color = color, style = MiuixTheme.textStyles.title3) }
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
private fun CoreGrid(stats: SystemStats, color: Color) {
    Column {
        stats.perCoreUsage.indices.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                pair.forEach { i ->
                    Column(Modifier.weight(1f)) {
                        val load = stats.perCoreUsage[i]
                        val mhz = stats.perCoreMhz.getOrNull(i)?.takeIf { it > 0 }
                        Text("#$i   " + formatPercent(load) + (mhz?.let { "   $it MHz" } ?: ""),
                            style = MiuixTheme.textStyles.footnote2)
                        MetricBar(load / 100f, color, Modifier.padding(top = 4.dp), height = 4.dp)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

// 横轴为最近 60 次采样，纵轴固定为 0–100%，缺少历史时从右侧开始绘制。
@Composable
private fun Trend(values: List<Float>, color: Color) {
    Canvas(Modifier.fillMaxWidth().padding(top = 12.dp).height(72.dp)) {
        val w = size.width - 6.dp.toPx()
        val h = size.height - 6.dp.toPx()
        val inset = 3.dp.toPx()
        for (i in 0..4) {
            val y = inset + h * i / 4
            drawLine(color.copy(alpha = 0.13f), Offset(inset, y), Offset(w + inset, y), 1.dp.toPx())
        }
        val line = Path()
        val start = inset + w * (60 - values.size) / 59
        var end = Offset.Zero
        values.forEachIndexed { i, value ->
            end = Offset(start + w * i / 59, inset + h * (1f - value.coerceIn(0f, 100f) / 100f))
            if (i == 0) line.moveTo(end.x, end.y) else line.lineTo(end.x, end.y)
        }
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        line.lineTo(end.x, inset + h)
        line.lineTo(start, inset + h)
        line.close()
        drawPath(line, Brush.verticalGradient(listOf(color.copy(alpha = 0.24f), Color.Transparent)))
        drawCircle(color, inset, end)
    }
}
