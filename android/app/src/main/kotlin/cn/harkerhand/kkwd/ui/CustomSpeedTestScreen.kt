package cn.harkerhand.kkwd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import top.yukonga.miuix.kmp.basic.SliderDefaults
import cn.harkerhand.kkwd.speedTestAddresses
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.harkerhand.kkwd.data.StoredServer
import cn.harkerhand.kkwd.holdRemoteIperf
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt
import cn.harkerhand.kkwd.CustomDirection
import cn.harkerhand.kkwd.customSpeedTest
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.*
import top.yukonga.miuix.kmp.glass.*

private val durations = listOf(1, 2, 3, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600, 900, 1800, 3600)

@Composable
internal fun CustomSpeedTestScreen(server: StoredServer?, onBack: () -> Unit) {
    val ip = rememberTextFieldState(server?.host.orEmpty())
    var addresses by remember(server) { mutableStateOf(listOfNotNull(server?.host)) }
    LaunchedEffect(server) {
        if (server == null) return@LaunchedEffect
        try {
            addresses = (speedTestAddresses(server.token) + server.host).distinct()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 离线时仍可选择配对地址或手动输入。
        }
    }
    var menuOpen by remember { mutableStateOf(false) }
    var ipBounds by remember { mutableStateOf(Rect.Zero) }
    val port = rememberTextFieldState("5201")
    var streams by rememberSaveable { mutableIntStateOf(1) }
    val extra = rememberTextFieldState()
    var direction by rememberSaveable { mutableIntStateOf(0) }
    val lines = remember { mutableStateListOf<String>() }
    val terminal = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var job by remember { mutableStateOf<Job?>(null) }
    var remote by remember { mutableStateOf<Job?>(null) }
    var listening by remember { mutableStateOf(false) }
    var duration by rememberSaveable { mutableIntStateOf(durations.indexOf(10)) }
    val seconds = durations[duration]
    val leave = {
        job?.cancel()
        remote?.cancel()
        onBack()
    }
    BackHandler(onBack = leave)
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) terminal.scrollToItem(lines.lastIndex)
    }
    val backdrop = rememberPageBackdrop()
    Scaffold(topBar = {
        GlassTopAppBar(
            expandable = false, progressiveBlur = true, backdrop = backdrop,
            title = "自定义测速", navigationIcon = { BackButton(leave) },
        )
    }) { padding ->
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                .imePadding().verticalScroll(rememberScrollState()).padding(padding)
                .padding(12.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val editable = remote == null && job == null
                            GlassTextField(
                                state = ip, label = "服务器 IP", enabled = editable,
                                modifier = Modifier.weight(1f).onGloballyPositioned { ipBounds = it.boundsInWindow() },
                                lineLimits = TextFieldLineLimits.SingleLine,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                trailingIcon = {
                                    if (addresses.isNotEmpty()) {
                                        val tint = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        Canvas(Modifier.size(40.dp).clickable(
                                            enabled = editable, role = Role.Button, onClickLabel = "选择 IP 地址",
                                        ) {
                                            focus.clearFocus()
                                            menuOpen = true
                                        }) {
                                            val tip = center + Offset(0f, 3.dp.toPx())
                                            for (side in listOf(-1, 1)) {
                                                drawLine(tint, center + Offset(side * 6.dp.toPx(), -3.dp.toPx()),
                                                    tip, 2.dp.toPx(), StrokeCap.Round)
                                            }
                                        }
                                    }
                                },
                            )
                            Field(port, "端口", Modifier.width(104.dp), KeyboardType.Number, editable)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassDialogButton(
                                modifier = Modifier.weight(1f),
                                enabled = server != null && remote == null && job == null,
                                onClick = {
                                    focus.clearFocus()
                                    val address = ip.text.toString().trim()
                                    remote = scope.launch {
                                        try {
                                            holdRemoteIperf(requireNotNull(server).token, address) { boundPort ->
                                                port.setTextAndPlaceCursorAtEnd(boundPort.toString())
                                                listening = true
                                                lines.add("远程 iperf3 已启动  $address  端口 $boundPort")
                                            }
                                        } catch (e: CancellationException) {
                                            lines.add("已关闭远程控制连接")
                                            throw e
                                        } catch (e: Exception) {
                                            lines.add("远程 iperf3 · ${e.message ?: "连接失败"}")
                                        } finally {
                                            listening = false
                                            remote = null
                                        }
                                    }
                                },
                            ) { Text(if (remote != null && !listening) "启动中…" else "启动远程服务") }
                            GlassDialogButton(
                                modifier = Modifier.weight(1f),
                                role = GlassDialogButtonRole.Destructive,
                                enabled = remote != null,
                                onClick = { job?.cancel(); remote?.cancel() },
                            ) { Text("停止远程服务") }
                        }
                    }
                }
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val track = rememberLayerBackdrop(backgroundColor = MiuixTheme.colorScheme.surface)
                        Box {
                            Spacer(Modifier.matchParentSize().layerBackdrop(track))
                            GlassSegmentedTabRow(
                                tabs = CustomDirection.entries.map { it.label },
                                selectedIndex = direction,
                                onSelect = { if (job == null) direction = it },
                                backdrop = track, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("测速时长", style = MiuixTheme.textStyles.main)
                            Text(when {
                                seconds == 3600 -> "1 小时"
                                seconds % 60 == 0 -> "${seconds / 60} 分钟"
                                else -> "$seconds 秒"
                            }, color = MiuixTheme.colorScheme.primary)
                        }
                        Slider(
                            value = duration.toFloat(), onValueChange = { duration = it.roundToInt() },
                            valueRange = 0f..durations.lastIndex.toFloat(), steps = durations.size - 2,
                            hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                            enabled = job == null, modifier = Modifier.fillMaxWidth(),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("线程数", style = MiuixTheme.textStyles.main)
                            Text(streams.toString(), color = MiuixTheme.colorScheme.primary)
                        }
                        Slider(
                            value = streams.toFloat(), onValueChange = { streams = it.roundToInt() },
                            valueRange = 1f..128f, steps = 126,
                            hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                            enabled = job == null, modifier = Modifier.fillMaxWidth(),
                        )
                        Field(extra, "额外参数（可选）", enabled = job == null)
                    }
                }
                GlassDialogButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = remote == null || listening,
                    role = if (job == null) GlassDialogButtonRole.Primary else GlassDialogButtonRole.Destructive,
                    onClick = {
                        focus.clearFocus()
                        if (job != null) {
                            job?.cancel()
                        } else {
                            lines.clear()
                            job = scope.launch {
                                try {
                                    customSpeedTest(ip.text.toString().trim(), port.text.toString().trim(),
                                        streams.toString(), CustomDirection.entries[direction],
                                        seconds, extra.text.toString()) { lines.add(it) }
                                } catch (e: CancellationException) {
                                    lines.add("已停止")
                                    throw e
                                } catch (e: Exception) {
                                    lines.add(e.message ?: "无法启动测速")
                                } finally {
                                    job = null
                                }
                            }
                        }
                    },
                ) { Text(if (job == null) "开始测速" else "停止测速") }
                SelectionContainer {
                    LazyColumn(
                        Modifier.fillMaxWidth().height(280.dp)
                            .background(Color(0xff17191c), RoundedCornerShape(18.dp)),
                        state = terminal, contentPadding = PaddingValues(12.dp),
                    ) {
                        items(lines.size.coerceAtLeast(1)) { index ->
                            Text(lines.getOrNull(index) ?: "等待终端输出…", color = Color(0xffdef1e6),
                                fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                    }
                }
            }
            GlassDropdownPopup(
                show = menuOpen, onDismissRequest = { menuOpen = false },
                anchorBounds = ipBounds, backdrop = backdrop,
            ) {
                addresses.forEach { address ->
                    GlassPopupItem(text = address, selected = ip.text.toString() == address, onClick = {
                        ip.setTextAndPlaceCursorAtEnd(address)
                        menuOpen = false
                    })
                }
            }
        }
    }
}

@Composable
private fun Field(state: TextFieldState, label: String, modifier: Modifier = Modifier,
                  keyboard: KeyboardType = KeyboardType.Ascii, enabled: Boolean = true) {
    GlassTextField(
        state = state, label = label, enabled = enabled,
        lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier.fillMaxWidth(),
    )
}
