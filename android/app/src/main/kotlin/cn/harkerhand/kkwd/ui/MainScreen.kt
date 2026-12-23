package cn.harkerhand.kkwd.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.MainUiState
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SortOrder
import cn.harkerhand.kkwd.withSnapshot
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun MainScreen(state: MainUiState, viewModel: MainViewModel, snackbarHostState: SnackbarHostState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var servers by rememberSaveable { mutableStateOf(false) }
    var selected by remember(state.currentServer?.token) { mutableStateOf<ProcessInfo?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sorting by remember { mutableStateOf(false) }
    val anchor = rememberGlassPopupAnchor()
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val results = rememberLazyListState()
    val settings = rememberScrollState()
    val processScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val settingsScroll = MiuixScrollBehavior(rememberTopAppBarState())
    val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val gap = if (inset > 0.dp) inset + 8.dp else 28.dp
    val clearance = gap + BarHeight + 12.dp
    val surface = MiuixTheme.colorScheme.surface
    val glass = android.os.Build.VERSION.SDK_INT >= 33 && isRuntimeShaderSupported()
    val bottom = if (glass) rememberLayerBackdrop(backgroundColor = surface) else null
    val polling = tab != 2
    DisposableEffect(viewModel, polling) {
        viewModel.onProcessScreenVisible(polling)
        onDispose { viewModel.onProcessScreenVisible(false) }
    }
    fun open(process: ProcessInfo) {
        focus.clearFocus()
        selected = process
        tab = 1
    }
    BackHandler(tab == 1 && selected != null) { tab = 0 }
    Scaffold(contentWindowInsets = WindowInsets(0)) { _ ->
    Box(Modifier.fillMaxSize()) {
        val depth by animateFloatAsState(if (servers) 1f else 0f, tween(340), label = "serverDepth")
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
            val backdrop = if (glass) rememberLayerBackdrop(backgroundColor = surface) else null
            val scroll = if (page == 0) processScroll else settingsScroll
            val overlap by remember(page) {
                derivedStateOf { if (page == 0) list.canScrollBackward else settings.canScrollBackward }
            }
            Scaffold(
                contentWindowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal),
                topBar = {
                    if (page == 1) {
                        SmallTopAppBar(title = "详情", navigationIcon = {
                            if (selected != null) BackButton { tab = 0 }
                        })
                    } else {
                        val title = if (page == 0) "进程" else "设置"
                        Box(Modifier.glassSearchBarTransition(page == 0 && searching, glass) { 1f }) {
                            GlassTopAppBar(
                                title = title,
                                titleAlpha = { 0f },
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
                            MovingTitle(title, scroll)
                        }
                    }
                },
            ) { padding ->
                val top = padding.calculateTopPadding()
                Box(Modifier.fillMaxSize().padding(horizontal = padding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr))
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)) {
                    when (page) {
                        0 -> ProcessScreen(state, viewModel, top, clearance, scroll, list, ::open, false)
                        1 -> DetailsPage(state, selected, viewModel, top, clearance) { tab = 0 }
                        else -> SettingsScreen(state, viewModel, top, clearance, scroll, settings, bottom) { servers = true }
                    }
                }
            }
            if (page == 0) {
                val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
                    GlassSearchOverlayDefaults.BarHeight + GlassSearchOverlayDefaults.VerticalPadding * 2
                GlassScreenSearch(
                    expanded = searching,
                    routeActive = tab == 0,
                    query = query,
                    onQueryChange = { query = it; results.requestScrollToItem(0) },
                    onDismiss = { searching = false },
                    onExitFinished = { if (!searching) { query = ""; results.requestScrollToItem(0) } },
                    label = "搜索进程、路径或用户",
                    topInsets = WindowInsets.statusBars,
                    bottomInsets = WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom),
                    horizontalInsets = Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
                    searchPadding = PaddingValues(top = top),
                    searchTopPadding = { 0.dp },
                    focusRequester = remember { FocusRequester() },
                    scrollOffset = {
                        when {
                            query.isBlank() -> 0f
                            results.firstVisibleItemIndex > 0 -> Float.MAX_VALUE
                            else -> results.firstVisibleItemScrollOffset.toFloat()
                        }
                    },
                ) {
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
        AnimatedVisibility(!servers && !(tab == 0 && searching), Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(), exit = fadeOut()) {
            FloatingTabs(tab, { next ->
                if (next == 1) selected = null
                sorting = false
                tab = next
            }, bottom, Modifier.padding(bottom = gap))
        }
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
            GlassPopupItem(text = "降序", selected = state.processFilter.order == SortOrder.Desc,
                onClick = { viewModel.toggleOrder(); sorting = false })
            SwitchRow("显示 .exe 后缀", checked = state.settings.showExeSuffix, onCheckedChange = viewModel::setShowExeSuffix)
            SwitchRow("显示隐藏", checked = state.processFilter.showHidden, onCheckedChange = viewModel::setShowHidden)
        }
        AnimatedVisibility(
            visible = servers,
            enter = slideInHorizontally(tween(340)) { it },
            exit = slideOutHorizontally(tween(340)) { it },
        ) {
            ServerScreen(state, viewModel) { servers = false }
        }
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter).padding(bottom = clearance))
    }
    }
}

@Composable
private fun BoxScope.MovingTitle(title: String, scroll: ScrollBehavior) {
    val style = MiuixTheme.textStyles.title1
    val ratio = MiuixTheme.textStyles.title3.fontSize.value / style.fontSize.value
    // One glyph layer follows the bar's measured height, including the system inset.
    Box(Modifier.matchParentSize().statusBarsPadding()) {
        Text(title, style = style, modifier = Modifier.padding(start = 26.dp).graphicsLayer {
            val fraction = scroll.state.collapsedFraction.coerceIn(0f, 1f)
            transformOrigin = TransformOrigin(0f, 0.5f)
            scaleX = 1f + (ratio - 1f) * fraction
            scaleY = scaleX
            translationX = -6.dp.toPx() * fraction
            translationY = (52.dp.toPx() - size.height) / 2 + (26.dp.toPx() + size.height / 2) * (1f - fraction)
        })
    }
}
