// 设置页：服务器管理、刷新策略、主题与关于信息。

package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.data.ThemeMode
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.ScreenCapture
import top.yukonga.miuix.kmp.icon.extended.Theme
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
    var showAddDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var showIntervalDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showAddressDialog by remember { mutableStateOf(false) }

    val server = state.currentServer

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item {
            ConnectionCard(state = state, onReconnect = viewModel::reconnect)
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
                    summary = "粘贴另一台电脑的配对令牌",
                    startIcon = MiuixIcons.Add,
                    onClick = { showAddDialog = true },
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
                    summary = "前台运行时按间隔拉取系统与进程数据",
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

        item { SectionHeader("外观") }
        item {
            KkwdCard(insideMargin = PaddingValues(0.dp)) {
                SettingsRow(
                    title = "主题",
                    summary = "Miuix / HyperOS 风格",
                    trailingText = when (state.settings.themeMode) {
                        ThemeMode.System -> "跟随系统"
                        ThemeMode.Light -> "浅色"
                        ThemeMode.Dark -> "深色"
                    },
                    startIcon = MiuixIcons.Theme,
                    onClick = { showThemeDialog = true },
                )
            }
        }

        item { SectionHeader("关于") }
        item {
            KkwdCard {
                InfoRow("客户端版本", "0.1.0")
                InfoRow("协议版本", "v1")
                InfoRow("传输加密", "Noise NKpsk2 · ChaCha20-Poly1305")
                InfoRow("网络范围", "仅可信局域网")
            }
        }

        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 12.dp),
                insideMargin = PaddingValues(16.dp),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.tertiaryContainer,
                    contentColor = MiuixTheme.colorScheme.onTertiaryContainer,
                ),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = MiuixIcons.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MiuixTheme.colorScheme.onTertiaryContainer,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "配对令牌等同于管理员口令",
                        style = MiuixTheme.textStyles.body1,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "不要在不可信网络中运行 kkwd，也不要把令牌分享给他人。删除电脑上的配置文件会更换密钥，需要重新配对。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.75f),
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
        show = showThemeDialog,
        title = "主题",
        options = listOf(
            DialogOption(ThemeMode.System, "跟随系统"),
            DialogOption(ThemeMode.Light, "浅色"),
            DialogOption(ThemeMode.Dark, "深色"),
        ),
        selected = state.settings.themeMode,
        onSelect = viewModel::setThemeMode,
        onDismiss = { showThemeDialog = false },
    )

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

    AddServerDialog(
        show = showAddDialog,
        onDismiss = { showAddDialog = false },
        onAdd = viewModel::addServer,
        onScan = viewModel::openScanner,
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
private fun ConnectionCard(state: MainUiState, onReconnect: () -> Unit) {
    val (title, color) = when (state.connection) {
        ConnectionState.Connected -> "已连接" to SuccessColor
        ConnectionState.Connecting -> "正在连接" to WarningColor
        ConnectionState.Disconnected -> "未连接" to MiuixTheme.colorScheme.error
    }

    KkwdCard(modifier = Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "连接状态",
                    style = MiuixTheme.textStyles.headline1,
                )
                Text(
                    text = state.connectionError ?: state.currentServer?.label ?: "尚未配置服务器",
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (state.connectionError != null) {
                        MiuixTheme.colorScheme.error
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    maxLines = 2,
                )
            }
            Spacer(Modifier.width(12.dp))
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
