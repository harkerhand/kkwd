package cn.harkerhand.kkwd.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.ConnectionSpeed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MonitorPage
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SortOrder
import cn.harkerhand.kkwd.SortKey
import cn.harkerhand.kkwd.withSnapshot
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.symbol.toImageVector

@Composable
fun MainScreen(state: MainUiState, viewModel: MainViewModel, snackbarHostState: SnackbarHostState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var customTest by rememberSaveable { mutableStateOf(false) }
    var servers by rememberSaveable { mutableStateOf(false) }
    var selected by remember(state.currentServer?.token) { mutableStateOf<ProcessInfo?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    val anchor = rememberGlassPopupAnchor()
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val results = rememberLazyListState()
    var touching by remember { mutableStateOf(false) }
    val interacting = touching || selected != null || list.isScrollInProgress || results.isScrollInProgress
    LaunchedEffect(interacting) {
        if (!interacting) delay(1000)
        viewModel.pauseRanking(interacting)
    }
    DisposableEffect(viewModel) { onDispose { viewModel.pauseRanking(false) } }
    val performance = rememberLazyListState()
    var perCore by rememberSaveable { mutableStateOf(true) }
    val performanceScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val settings = rememberScrollState()
    val processScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val settingsScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val gap = if (inset > 0.dp) inset + 8.dp else 28.dp
    val clearance = gap + GlassNavigationBarDefaults.Height + 12.dp
    val glass = android.os.Build.VERSION.SDK_INT >= 33 && isRuntimeShaderSupported()
    val bottom = rememberPageBackdrop()
    val pageToMonitor = when (tab) {
        0 -> MonitorPage.Processes
        1 -> MonitorPage.Performance
        else -> null
    }
    DisposableEffect(viewModel, pageToMonitor) {
        viewModel.monitor(pageToMonitor)
        onDispose { viewModel.monitor(null) }
    }
    fun open(process: ProcessInfo) {
        focus.clearFocus()
        selected = process
    }
    Scaffold(contentWindowInsets = WindowInsets(0)) { _ ->
    Box(Modifier.fillMaxSize().pointerInput(tab) {
        if (tab != 0) return@pointerInput
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    touching = event.changes.any { it.pressed }
                }
            }
        } finally {
            touching = false
        }
    }) {
        val depth by animateFloatAsState(if (servers || customTest) 1f else 0f, tween(340), label = "serverDepth")
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                translationX = -size.width * 0.16f * depth
                scaleX = 1f - 0.045f * depth
                scaleY = scaleX
                alpha = 1f - 0.3f * depth
            }.then(if (bottom != null) Modifier.layerBackdrop(bottom) else Modifier),
            transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                slideInHorizontally(tween(320)) { it * direction } togetherWith
                    slideOutHorizontally(tween(320)) { -it * direction }
            },
            label = "navigation",
        ) { page ->
            val backdrop = rememberPageBackdrop()
            val scroll = when (page) { 0 -> processScroll; 1 -> performanceScroll; else -> settingsScroll }
            val overlap by remember(page) {
                derivedStateOf {
                    when (page) {
                        0 -> list.canScrollBackward
                        1 -> performance.canScrollBackward
                        else -> settings.canScrollBackward
                    }
                }
            }
            Scaffold(
                contentWindowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal),
                topBar = {
                    val title = when (page) {
                        0 -> "进程"
                        1 -> "性能"
                        else -> "设置"
                    }
                    val expanded = page == 0 && searching
                    val barAlpha by rememberGlassSearchBarAlpha(expanded)
                    Box(Modifier.glassSearchBarTransition(expanded, glass) { barAlpha }) {
                        GlassTopAppBar(
                            title = title,
                            backdrop = backdrop,
                            expandable = true,
                            progressiveBlur = true,
                            isContentScrolled = overlap,
                            backgroundAlpha = { if (overlap) 1f else 0f },
                            scrollBehavior = scroll,
                            actions = {
                                if (page == 0) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GlassIconButton(onClick = { searching = true }) {
                                            Icon(MiuixIcons.Symbol.Search.toImageVector(), "搜索", Modifier.size(28.dp))
                                        }
                                        GlassIconButton(
                                            onClick = { sorting = !sorting },
                                            modifier = Modifier.glassPopupAnchor(anchor, GlassTopAppBarDefaults.ButtonSize / 2, floating = true),
                                        ) {
                                            Icon(MiuixIcons.Symbol.Sort1.toImageVector(), "筛选和排序",
                                                Modifier.size(28.dp).glassPopupAnchorContent(anchor))
                                        }
                                    }
                                }
                            },
                        )
                    }
                },
            ) { padding ->
                val top = padding.calculateTopPadding()
                Box(Modifier.fillMaxSize().padding(horizontal = padding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr))
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)) {
                    when (page) {
                        0 -> ProcessScreen(state, viewModel, top, clearance, scroll, list, ::open, false)
                        1 -> PerformanceScreen(state, viewModel, top, clearance, scroll, performance, perCore, bottom) { perCore = it }
                        else -> SettingsScreen(state, viewModel, top, clearance, scroll, settings, bottom,
                            onCustomTest = { customTest = true }, onServers = { servers = true })
                    }
                }
            }
            if (page == 0) {
                val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
                    GlassSearchOverlayDefaults.BarHeight + GlassSearchOverlayDefaults.VerticalPadding * 2
                GlassSearchOverlay(
                    expanded = searching,
                    onDismissRequest = { searching = false },
                    label = "搜索进程、路径或用户",
                    blurEnabled = glass,
                    modifier = Modifier.navigationBarsPadding(),
                    horizontalInsetsModifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
                    scrollOffset = {
                        when {
                            results.firstVisibleItemIndex > 0 -> Float.MAX_VALUE
                            else -> results.firstVisibleItemScrollOffset.toFloat()
                        }
                    },
                ) { query ->
                    LaunchedEffect(query) { results.scrollToItem(0) }
                    // 搜索层始终覆盖主页，空查询时不创建第二份进程列表。
                    if (query.isNotBlank()) {
                        val filtered = remember(state, query) {
                            state.copy(processFilter = state.processFilter.copy(search = query)).withSnapshot()
                        }
                        ProcessScreen(filtered, viewModel, top, 12.dp, scroll, results, ::open, true)
                    }
                }
            }
        }
        GlassNavigationBar(
            items = remember {
                listOf(
                    GlassNavigationItem(MiuixIcons.Symbol.ListView.run { toImageVector(weight = maxWeight) }, "进程"),
                    GlassNavigationItem(MiuixIcons.Symbol.ConnectionSpeed.run { toImageVector(weight = maxWeight) }, "性能"),
                    GlassNavigationItem(MiuixIcons.Symbol.AppSettings.toImageVector(), "设置"),
                )
            },
            selectedIndex = tab,
            onSelect = { next ->
                sorting = false
                tab = next
            },
            visible = !servers && !customTest && !searching,
            backdrop = bottom,
            defaultWindowInsetsPadding = false,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = gap)
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
                .widthIn(max = 320.dp).padding(horizontal = 16.dp),
        )
        GlassTransformPopup(
            show = sorting,
            onDismissRequest = { sorting = false },
            anchor = anchor,
            backdrop = bottom,
            anchorContent = { Icon(MiuixIcons.Symbol.Sort1.toImageVector(), null, Modifier.size(28.dp)) },
        ) {
            sortLabels.forEach { (key, label) ->
                GlassPopupItem(text = label, selected = state.processFilter.sort == key, onClick = {
                    viewModel.setSort(key)
                    sorting = false
                })
            }
            HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            if (state.processFilter.sort != SortKey.Smart) {
                GlassPopupItem(text = "降序", selected = state.processFilter.order == SortOrder.Desc,
                    onClick = { viewModel.toggleOrder(); sorting = false })
            }
            SwitchRow("显示 .exe 后缀", checked = state.settings.showExeSuffix, onCheckedChange = viewModel::setShowExeSuffix)
            SwitchRow("隐藏系统进程", checked = state.settings.hideSystemProcesses,
                onCheckedChange = viewModel::setHideSystemProcesses)
        }
        AnimatedVisibility(
            visible = servers,
            enter = slideInHorizontally(tween(340)) { it },
            exit = slideOutHorizontally(tween(340)) { it },
        ) {
            ServerScreen(state, viewModel) { servers = false }
        }
        AnimatedVisibility(
            visible = customTest,
            enter = slideInHorizontally(tween(340)) { it },
            exit = slideOutHorizontally(tween(340)) { it },
        ) {
            CustomSpeedTestScreen(state.currentServer) { customTest = false }
        }
        ProcessDialog(state, selected, viewModel, bottom) { selected = null }
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter).padding(bottom = clearance))
    }
    }
}
