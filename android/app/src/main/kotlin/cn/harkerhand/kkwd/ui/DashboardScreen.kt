// 概览页：设备信息、CPU、内存、GPU 与运行状态。

package cn.harkerhand.kkwd.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.protocol.GpuInfo
import cn.harkerhand.kkwd.protocol.ServerInfo
import cn.harkerhand.kkwd.protocol.SystemStats
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.ScreenCapture
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val WarningColor = Color(0xFFFF9F0A)
private val SuccessColor = Color(0xFF34C759)

@Composable
fun DashboardScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    scrollBehavior: ScrollBehavior,
) {
    val pullToRefreshState = rememberPullToRefreshState()

    PullToRefresh(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refreshNow,
        pullToRefreshState = pullToRefreshState,
        topAppBarScrollBehavior = scrollBehavior,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新完成"),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item {
                ConnectionBanner(
                    state = state.connection,
                    error = state.connectionError,
                    onRetry = viewModel::reconnect,
                )
            }

            item {
                ServerOverviewCard(state)
            }

            val stats = state.system?.system
            if (stats != null) {
                item { SectionHeader("处理器") }
                item { CpuCard(stats) }

                item { SectionHeader("内存") }
                item { MemoryCard(stats) }

                if (stats.gpus.isNotEmpty()) {
                    item { SectionHeader("显卡") }
                    items(stats.gpus) { gpu ->
                        GpuCard(gpu)
                    }
                }

                item { SectionHeader("运行信息") }
                item { RuntimeInfoCard(state) }
            } else if (state.connection == ConnectionState.Connecting) {
                item {
                    KkwdCard(
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                size = 22.dp,
                                strokeWidth = 2.dp,
                                colors = top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
                                    .progressIndicatorColors(
                                        foregroundColor = MiuixTheme.colorScheme.primary,
                                    ),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = "正在获取系统指标…",
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ServerOverviewCard(state: MainUiState) {
    val info = state.serverInfo
    val stats = state.system?.system

    KkwdCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MiuixIcons.ScreenCapture,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MiuixTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = info?.hostname?.takeIf { it.isNotBlank() } ?: "Windows 电脑",
                    style = MiuixTheme.textStyles.title3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(
                        info?.osName,
                        info?.osVersion,
                    ).joinToString(" ").ifBlank { state.currentServer?.label ?: "等待连接" },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            ConnectionPill(state.connection)
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))

        InfoRow(
            label = "处理器",
            value = info?.cpuBrand?.takeIf { it.isNotBlank() } ?: "—",
        )
        InfoRow(
            label = "核心数",
            value = info?.let {
                "${it.physicalCores ?: it.logicalCores} 物理 / ${it.logicalCores} 逻辑"
            } ?: "—",
        )
        InfoRow(
            label = "开机时长",
            value = stats?.let { formatUptime(it.uptimeSecs) } ?: "—",
        )
        InfoRow(
            label = "服务启动",
            value = formatTimestamp(info?.startedAtMs),
        )
    }
}

@Composable
private fun ConnectionPill(connection: ConnectionState) {
    val (text, color) = when (connection) {
        ConnectionState.Connected -> "已连接" to SuccessColor
        ConnectionState.Connecting -> "连接中" to WarningColor
        ConnectionState.Disconnected -> "未连接" to MiuixTheme.colorScheme.error
    }
    StatusPill(
        text = text,
        contentColor = color,
        containerColor = color.copy(alpha = 0.12f),
    )
}

@Composable
private fun CpuCard(stats: SystemStats) {
    val usageColor = usageColor(stats.cpuUsage)

    KkwdCard {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = formatPercent(stats.cpuUsage),
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Medium,
                        color = usageColor,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "整机",
                        modifier = Modifier.padding(bottom = 6.dp),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Text(
                    text = "CPU 使用率",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                text = "${stats.perCoreUsage.size} 核",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        Spacer(Modifier.height(14.dp))
        MetricBar(
            progress = stats.cpuUsage / 100f,
            color = usageColor,
            height = 10.dp,
        )

        if (stats.perCoreUsage.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "每核负载",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            CoreBars(stats.perCoreUsage)
        }
    }
}

@Composable
private fun CoreBars(cores: List<Float>) {
    val rows = cores.chunked(16)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                row.forEach { load ->
                    CoreBar(
                        load = load,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
                repeat(16 - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CoreBar(load: Float, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState(
        targetValue = (load / 100f).coerceIn(0.04f, 1f),
        label = "CoreBar",
    )
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Bottom,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(fraction)
                .clip(RoundedCornerShape(3.dp))
                .background(usageColor(load).copy(alpha = 0.85f)),
        )
    }
}

@Composable
private fun MemoryCard(stats: SystemStats) {
    val ratio = if (stats.memoryTotal > 0) {
        stats.memoryUsed.toFloat() / stats.memoryTotal.toFloat()
    } else {
        0f
    }

    KkwdCard {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = formatBytes(stats.memoryUsed),
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.primary,
                )
                Text(
                    text = "已用 / 共 ${formatBytes(stats.memoryTotal)}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                text = formatPercent(ratio * 100f),
                style = MiuixTheme.textStyles.title3,
                color = MiuixTheme.colorScheme.primary,
            )
        }

        Spacer(Modifier.height(12.dp))
        MetricBar(
            progress = ratio,
            color = MiuixTheme.colorScheme.primary,
            height = 10.dp,
        )

        if (stats.swapTotal > 0) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            InfoRow(
                label = "交换分区",
                value = "${formatBytes(stats.swapUsed)} / ${formatBytes(stats.swapTotal)}",
            )
        }
    }
}

@Composable
private fun GpuCard(gpu: GpuInfo) {
    KkwdCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MiuixIcons.GridView,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MiuixTheme.colorScheme.onTertiaryContainer,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = gpu.model ?: "GPU",
                    style = MiuixTheme.textStyles.headline1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = gpu.vendor ?: "显卡",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                text = gpu.usage?.let(::formatPercent) ?: "—",
                style = MiuixTheme.textStyles.title3,
                color = MiuixTheme.colorScheme.primary,
            )
        }

        val totalMemory = gpu.totalMemory
        if (totalMemory != null && totalMemory > 0) {
            val ratio = (gpu.usedMemory ?: 0L).toFloat() / totalMemory.toFloat()
            Spacer(Modifier.height(12.dp))
            MetricBar(
                progress = ratio,
                color = MiuixTheme.colorScheme.primary,
                height = 8.dp,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "显存 ${formatBytes(gpu.usedMemory ?: 0L)} / ${formatBytes(totalMemory)}",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun RuntimeInfoCard(state: MainUiState) {
    val info: ServerInfo? = state.serverInfo
    KkwdCard {
        InfoRow(
            label = "最后更新",
            value = formatTimestamp(state.lastUpdatedMs),
        )
        InfoRow(
            label = "采集间隔",
            value = info?.let { "${it.intervalMs} ms" } ?: "—",
        )
        InfoRow(
            label = "协议版本",
            value = info?.let { "v${it.protocolVersion}" } ?: "—",
        )
        InfoRow(
            label = "服务器",
            value = state.currentServer?.label ?: "—",
        )
        InfoRow(
            label = "内核",
            value = listOfNotNull(info?.osName, info?.kernelVersion).joinToString(" ").ifBlank { "—" },
        )
    }
}

private fun usageColor(usage: Float): Color = when {
    usage >= 85f -> Color(0xFFE94634)
    usage >= 60f -> WarningColor
    else -> Color(0xFF3482FF)
}
