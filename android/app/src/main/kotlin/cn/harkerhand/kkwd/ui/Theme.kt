// Miuix 主题。固定跟随系统深浅色，默认使用 HyperOS 蓝色配色。

package cn.harkerhand.kkwd.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@Composable
fun KkwdTheme(content: @Composable () -> Unit) {
    val controller = remember {
        ThemeController(colorSchemeMode = ColorSchemeMode.System)
    }
    MiuixTheme(controller = controller, content = content)
}
