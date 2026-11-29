// Miuix 主题。默认使用 Miuix 自带的 HyperOS 蓝色配色。

package cn.harkerhand.kkwd.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import cn.harkerhand.kkwd.data.ThemeMode
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@Composable
fun KkwdTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val controller = remember(mode) {
        ThemeController(
            colorSchemeMode = when (mode) {
                ThemeMode.System -> ColorSchemeMode.System
                ThemeMode.Light -> ColorSchemeMode.Light
                ThemeMode.Dark -> ColorSchemeMode.Dark
            },
        )
    }
    MiuixTheme(controller = controller, content = content)
}
