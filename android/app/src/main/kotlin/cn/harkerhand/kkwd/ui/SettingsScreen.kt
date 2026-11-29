// 设置页：服务器管理与刷新策略。

package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.ScreenCapture
import top.yukonga.miuix.kmp.icon.extended.Timer
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val SuccessColor = Color(0xFF34C759)
private val WarningColor = Color(0xFFFF9F0A)

@Composable
fun SettingsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    scrollBehavior: ScrollBehavior,
) {
    var showServerDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var showIntervalDialog by remember { mutableStateOf(false) }
    var showAddressDialog by remember { mutableStateOf(false) }

    val server = state.currentServer

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = PaddingValues(bottom = 120.dp),
    ) {
        item {
            DeviceCard(state = state, onReconnect = viewModel::reconnect)
        }

        item { SectionHeader("服务器") }
        item {
            KkwdCard(insideMargin = PaddingValues(0.dp)) {
                SettingsRow(
                    title = server?.label ?: "未配置服务器",
                    summary = when (state.connection) {
                        ConnectionState.Connected -> "当前服务器 · 已连接"
                        ConnectionState.Connecting -> "当前服务器 · 连接中"
                        ConnectionState.Disconnected -> "当前服务器 · 未连接"
                    },
                    startIcon = MiuixIcons.ScreenCapture,
                    onClick = if (state.settings.servers.size > 1) {
                        { showServerDialog = true }
                    } else {
                        null
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingsRow(
                    title = "修改服务器地址",
                    summary = "当前 ${server?.host}:${server?.port}，不会更换密钥",
                    startIcon = MiuixIcons.Edit,
                    onClick = if (server != null) {
                        { showAddressDialog = true }
                    } else {
                        null
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingsRow(
                    title = "添加服务器",
                    summary = "扫描另一台电脑的配对二维码",
                    startIcon = MiuixIcons.Add,
                    onClick = viewModel::openScanner,
                )
                if (server != null) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SettingsRow(
                        title = "移除当前服务器",
                        summary = "从本机删除地址与令牌",
                        startIcon = MiuixIcons.Delete,
                        onClick = { showRemoveConfirm = true },
                    )
                }
            }
        }

        item { SectionHeader("刷新") }
        item {
            KkwdCard(insideMargin = PaddingValues(0.dp)) {
                SwitchRow(
                    title = "自动刷新",
                    summary = "停留在进程页时按间隔自动刷新",
                    checked = state.settings.autoRefresh,
                    onCheckedChange = viewModel::setAutoRefresh,
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                SettingsRow(
                    title = "刷新间隔",
                    summary = if (state.settings.autoRefresh) {
                        "当前每 ${state.settings.refreshIntervalMs / 1000} 秒刷新一次"
                    } else {
                        "自动刷新已关闭，仍可下拉手动刷新"
                    },
                    trailingText = "${state.settings.refreshIntervalMs / 1000} 秒",
                    startIcon = MiuixIcons.Timer,
                    onClick = { showIntervalDialog = true },
                )
            }
        }

    }

    if (state.settings.servers.size > 1) {
        OptionDialog(
            show = showServerDialog,
            title = "切换服务器",
            options = state.settings.servers.map { stored ->
                DialogOption(
                    value = stored,
                    title = stored.label,
                    summary = if (stored.token == server?.token) "当前服务器" else null,
                )
            },
            selected = server,
            onSelect = { viewModel.selectServer(it.token) },
            onDismiss = { showServerDialog = false },
        )
    }

    OptionDialog(
        show = showIntervalDialog,
        title = "刷新间隔",
        options = listOf(1000L, 2000L, 3000L, 5000L, 10_000L).map { interval ->
            DialogOption(
                value = interval,
                title = "${interval / 1000} 秒",
                summary = if (interval == 1000L) "更实时，流量也更高" else null,
            )
        },
        selected = state.settings.refreshIntervalMs,
        onSelect = viewModel::setRefreshInterval,
        onDismiss = { showIntervalDialog = false },
    )

    if (server != null) {
        AddressEditDialog(
            show = showAddressDialog,
            initialHost = server.host,
            initialPort = server.port,
            onDismiss = { showAddressDialog = false },
            onSave = { host, port ->
                viewModel.updateServerAddress(server, host, port)
            },
        )
    }

    ConfirmDialog(
        show = showRemoveConfirm && server != null,
        title = "移除服务器",
        summary = "将从本机删除 ${server?.label.orEmpty()} 的地址与令牌，之后需要重新配对才能连接。",
        confirmText = "移除",
        destructive = true,
        onConfirm = { server?.let(viewModel::removeServer) },
        onDismiss = { showRemoveConfirm = false },
    )
}

@Composable
private fun DeviceCard(state: MainUiState, onReconnect: () -> Unit) {
    val info = state.serverInfo
    val (title, color) = when (state.connection) {
        ConnectionState.Connected -> "已连接" to SuccessColor
        ConnectionState.Connecting -> "正在连接" to WarningColor
        ConnectionState.Disconnected -> "未连接" to MiuixTheme.colorScheme.error
    }

    KkwdCard(modifier = Modifier.padding(top = 8.dp)) {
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
                    text = listOfNotNull(info?.osName, info?.osVersion)
                        .joinToString(" ")
                        .ifBlank { state.currentServer?.label ?: "等待连接" },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.connectionError != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = state.connectionError,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            StatusPill(
                text = title,
                contentColor = color,
                containerColor = color.copy(alpha = 0.12f),
            )
        }

        if (state.connection != ConnectionState.Connected) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onReconnect,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(),
            ) {
                Icon(
                    imageVector = MiuixIcons.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("立即重连")
            }
        }
    }
}

@Composable
private fun AddressEditDialog(
    show: Boolean,
    initialHost: String,
    initialPort: Int,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit,
) {
    var host by remember { mutableStateOf(initialHost) }
    var portText by remember { mutableStateOf(initialPort.toString()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(show) {
        if (show) {
            host = initialHost
            portText = initialPort.toString()
            error = null
        }
    }

    OverlayDialog(
        show = show,
        title = "修改服务器地址",
        summary = "只修改主机和端口，配对密钥保持不变。修改后会自动重新连接。",
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth()) {
            TextField(
                value = host,
                onValueChange = {
                    host = it
                    error = null
                },
                label = "主机名或 IP",
                useLabelAsPlaceholder = true,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            TextField(
                value = portText,
                onValueChange = { value ->
                    if (value.length <= 5 && value.all(Char::isDigit)) {
                        portText = value
                        error = null
                    }
                },
                label = "端口",
                useLabelAsPlaceholder = true,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )

            if (error != null) {
                Text(
                    text = error.orEmpty(),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Text("取消")
                }
                Button(
                    onClick = {
                        val trimmed = host.trim()
                        val port = portText.toIntOrNull()
                        when {
                            trimmed.isBlank() -> error = "服务器地址不能为空"
                            port == null || port !in 1..65535 -> error = "端口必须在 1–65535 之间"
                            else -> {
                                onSave(trimmed, port)
                                onDismiss()
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text("保存")
                }
            }
        }
    }
}
