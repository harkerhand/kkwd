package cn.harkerhand.kkwd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.harkerhand.kkwd.ui.floating.FloatingBottomBar
import cn.harkerhand.kkwd.ui.floating.FloatingBottomBarItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val BarHeight = 64.dp

@Composable
internal fun FloatingTabs(
    selected: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    val items = remember {
        listOf(
            NavigationItem(label = "进程", icon = MiuixIcons.Symbol.ListView.toImageVector()),
            NavigationItem(label = "详情", icon = MiuixIcons.Symbol.Notes.toImageVector()),
            NavigationItem(label = "设置", icon = MiuixIcons.Symbol.AppSettings.toImageVector()),
        )
    }
    // InteractiveHighlight constructs a RuntimeShader, even before the first gesture.
    if (backdrop == null) {
        Row(
            modifier.height(BarHeight).background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f), CircleShape)
                .padding(4.dp).selectableGroup(),
        ) {
            items.forEachIndexed { index, item ->
                val active = selected == index
                val tint = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface
                Icon(
                    imageVector = item.icon,
                    contentDescription = item.label,
                    tint = tint,
                    modifier = Modifier.defaultMinSize(minWidth = 76.dp).height(56.dp)
                        .background(if (active) tint.copy(alpha = 0.15f) else Color.Transparent, CircleShape)
                        .selectable(active, role = Role.Tab, onClick = { onSelect(index) }).padding(16.dp),
                )
            }
        }
        return
    }

    FloatingBottomBar(
        modifier = modifier.pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 28.dp),
        selectedIndex = selected,
        onSelected = onSelect,
        backdrop = backdrop,
        tabsCount = items.size,
        isBlurEnabled = true,
    ) { activateTab ->
        items.forEachIndexed { index, item ->
            FloatingBottomBarItem(
                selected = selected == index,
                onClick = { activateTab(index) },
                modifier = Modifier.defaultMinSize(minWidth = 76.dp),
            ) {
                Icon(imageVector = item.icon, contentDescription = item.label)
                Text(
                    text = item.label,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                )
            }
        }
    }
}
