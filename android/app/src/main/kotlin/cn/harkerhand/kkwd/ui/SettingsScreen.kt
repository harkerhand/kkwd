// 设置页：服务器管理与刷新策略。

package cn.harkerhand.kkwd.ui

import top.yukonga.miuix.kmp.glass.*
import androidx.compose.foundation.text.input.*
import top.yukonga.miuix.kmp.blur.*

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.activity.compose.BackHandler
import androidx.compose.ui.state.ToggleableState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.graphics.graphicsLayer
import cn.harkerhand.kkwd.data.StoredServer
import top.yukonga.miuix.kmp.basic.Scaffold
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.harkerhand.kkwd.ConnectionState
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.PairingMode
import cn.harkerhand.kkwd.MainViewModel
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.Ram
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.icon.symbol.Timer
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SettingsScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    topClearance: Dp,
    bottomClearance: Dp,
    scrollBehavior: ScrollBehavior,
    scrollState: ScrollState,
    backdrop: Backdrop?,
    onCustomTest: () -> Unit,
    onServers: () -> Unit,
) {
    val intervals = listOf(0L, 1000L, 2000L, 3000L, 5000L, 10000L)
    val current = if (state.settings.autoRefresh) state.settings.refreshIntervalMs else 0L
    Column(
        Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)
            .verticalScroll(scrollState).padding(top = topClearance + 12.dp, bottom = bottomClearance)
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DeviceCard(state, viewModel::reconnect, onServers)
        GlassCard(Modifier.fillMaxWidth()) {
            GlassDropdownPreference(
                title = "自动刷新",
                items = intervals.map { if (it == 0L) "关" else "${it / 1000} 秒" },
                selectedIndex = intervals.indexOf(current).coerceAtLeast(0),
                onSelectedIndexChange = { viewModel.setRefreshInterval(intervals[it]) },
                backdrop = backdrop,
            )
            SettingsRow(title = "自定义测速", onClick = onCustomTest)
            if (state.connection != ConnectionState.Connected) {
                SettingsRow(title = "服务器列表", onClick = onServers)
            }
        }
    }
}

@Composable
internal fun ServerScreen(state: MainUiState, viewModel: MainViewModel, onBack: () -> Unit) {
    var editing by remember { mutableStateOf<StoredServer?>(null) }
    var removing by remember { mutableStateOf<StoredServer?>(null) }
    BackHandler(state.pairing == null && editing == null && removing == null, onBack)
    val backdrop = rememberPageBackdrop()
    Scaffold(topBar = {
        GlassTopAppBar(
            expandable = false, progressiveBlur = true, backdrop = backdrop,
            title = "服务器列表",
            navigationIcon = { BackButton(onBack) },
            actions = {
                GlassIconButton(onClick = viewModel::openTextPairing) {
                    Icon(MiuixIcons.Symbol.Add.toImageVector(), "添加服务器", Modifier.size(28.dp))
                }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
            .verticalScroll(rememberScrollState()).padding(padding)
            .padding(12.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.settings.servers.forEach { server ->
                GlassCard(Modifier.fillMaxWidth()) {
                    val selected = server.token == state.currentServer?.token
                    val select = { viewModel.selectServer(server.token) }
                    BasicComponent(
                        title = server.label,
                        startAction = {
                            Checkbox(
                                state = if (selected) ToggleableState.On else ToggleableState.Off,
                                onClick = select,
                                modifier = Modifier.padding(end = 12.dp),
                            )
                        },
                        onClick = select,
                        endActions = {
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                GlassIconButton(onClick = { editing = server }) {
                                    Icon(MiuixIcons.Symbol.Edit.toImageVector(), "编辑地址", Modifier.size(22.dp))
                                }
                                GlassIconButton(onClick = { removing = server }) {
                                    Icon(MiuixIcons.Symbol.Delete.toImageVector(), "删除服务器", Modifier.size(22.dp),
                                        tint = MiuixTheme.colorScheme.error)
                                }
                            }
                        },
                    )
                }
            }
        }
        TokenDialog(state.pairing == PairingMode.Text, viewModel, backdrop)
        AddressEditDialog(
            backdrop = backdrop,
            show = editing != null,
            initialHost = editing?.host.orEmpty(),
            initialPort = editing?.port ?: 0,
            onDismiss = { editing = null },
            onSave = { host, port -> editing?.let { viewModel.updateServerAddress(it, host, port) } },
        )
        ConfirmDialog(
            backdrop = backdrop,
            show = removing != null,
            title = "删除服务器",
            summary = "确定删除 ${removing?.label.orEmpty()} 吗？",
            confirmText = "删除",
            destructive = true,
            onConfirm = { removing?.let(viewModel::removeServer) },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun DeviceCard(state: MainUiState, onReconnect: () -> Unit, onServers: () -> Unit) {
    var spinning by remember { mutableStateOf(false) }
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(spinning) {
        if (spinning) {
            rotation.snapTo(0f)
            rotation.animateTo(360f, tween(800, easing = LinearEasing))
            spinning = false
        }
    }
    val info = state.serverInfo
    val connected = state.connection == ConnectionState.Connected && !spinning
    val color = when {
        !connected -> MiuixTheme.colorScheme.surfaceContainer
        isSystemInDarkTheme() -> Color(0xFF1A3825)
        else -> Color(0xFFDFFAE4)
    }
    GlassCard(
        modifier = Modifier.fillMaxWidth().height(112.dp),
        pressFeedbackType = PressFeedbackType.Tilt,
        showIndication = true,
        colors = GlassCardDefaults.colors(color = color, contentColor = MiuixTheme.colorScheme.onSurface),
        onClick = {
            if (connected) onServers() else if (!spinning) {
                spinning = true
                onReconnect()
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            if (connected) {
                Canvas(Modifier.align(Alignment.BottomEnd).offset(27.dp, 31.dp).size(110.dp)) {
                    val green = Color(0xFF36D167)
                    val w = size.width
                    drawCircle(green, w * .38f, style = Stroke(w * .075f))
                    val joint = Offset(w * .45f, w * .61f)
                    drawLine(green, Offset(w * .34f, w * .5f), joint, w * .075f, StrokeCap.Round)
                    drawLine(green, joint, Offset(w * .68f, w * .38f), w * .075f, StrokeCap.Round)
                }
                Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 76.dp, top = 14.dp, bottom = 10.dp)) {
                    Text("已连接", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Text(state.currentServer?.label.orEmpty(), fontSize = 15.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    val system = listOfNotNull(info?.hostname, info?.osVersion ?: info?.osName)
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    Text(system.ifBlank { "Windows 电脑" }, Modifier.basicMarquee(),
                        fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            } else {
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                    Icon(MiuixIcons.Symbol.Refresh.toImageVector(), null, Modifier.size(24.dp).graphicsLayer { rotationZ = rotation.value })
                    Spacer(Modifier.width(8.dp))
                    Text("刷新连接", style = MiuixTheme.textStyles.title3)
                }
            }
        }
    }
    if (info != null) {
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                PcParameter(MiuixIcons.Symbol.Processor.toImageVector(), "处理器", info.cpuBrand)
                PcParameter(MiuixIcons.Symbol.Ram.toImageVector(), "内存", info.memoryDescription)
                PcParameter(MiuixIcons.Symbol.Computer.toImageVector(), "GPU", info.gpuModels.joinToString("\n"))
                PcParameter(MiuixIcons.Symbol.Timer.toImageVector(), "服务启动时间", formatTimestamp(info.startedAtMs))
            }
        }
    }
}

@Composable
private fun PcParameter(icon: ImageVector, title: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.padding(end = 12.dp).size(24.dp), tint = MiuixTheme.colorScheme.onSurface)
        Column {
            Text(title, style = MiuixTheme.textStyles.headline1, fontWeight = FontWeight.Medium)
            Text(value.ifBlank { "—" }, Modifier.padding(top = 2.dp), style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun AddressEditDialog(
    backdrop: Backdrop?,
    show: Boolean,
    initialHost: String,
    initialPort: Int,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit,
) {
    val host = rememberTextFieldState()
    val portText = rememberTextFieldState()
    var error by remember(host.text.toString(), portText.text.toString(), show) { mutableStateOf<String?>(null) }

    LaunchedEffect(show, initialHost, initialPort) {
        if (show) {
            host.setTextAndPlaceCursorAtEnd(initialHost)
            portText.setTextAndPlaceCursorAtEnd(initialPort.toString())
        }
    }

    GlassDialog(
        backdrop = backdrop,
        show = show,
        title = "修改服务器地址",
        onDismissRequest = onDismiss,
        largeScreen = false,
        outsideMargin = androidx.compose.ui.unit.DpSize(12.dp, 0.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            GlassTextField(
                state = host,
                label = "主机名或 IP",
                useLabelAsPlaceholder = true,
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            GlassTextField(
                state = portText,
                inputTransformation = InputTransformation {
                    if (length > 5 || !asCharSequence().all(Char::isDigit)) revertAllChanges()
                },
                label = "端口",
                useLabelAsPlaceholder = true,
                lineLimits = TextFieldLineLimits.SingleLine,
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
                GlassDialogButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("取消")
                }
                GlassDialogButton(
                    onClick = {
                        val trimmed = host.text.toString().trim()
                        val port = portText.text.toString().toIntOrNull()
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
                    role = GlassDialogButtonRole.Primary,
                ) {
                    Text("保存")
                }
            }
        }
    }
}
