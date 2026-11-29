// 首次启动的配对页面。

package cn.harkerhand.kkwd.ui

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.harkerhand.kkwd.MainViewModel
import cn.harkerhand.kkwd.protocol.PairingTokens
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Scan
import top.yukonga.miuix.kmp.icon.extended.ScreenCapture
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun PairingScreen(
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
) {
    var token by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    fun pasteFromClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val pasted = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()
            .orEmpty()
        if (pasted.isNotBlank()) {
            token = pasted.trim()
            error = null
        }
    }

    fun connect() {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            error = "请先粘贴配对令牌"
            return
        }
        val result = runCatching { PairingTokens.decode(trimmed) }
        if (result.isFailure) {
            error = result.exceptionOrNull()?.message ?: "配对令牌无效"
            return
        }
        error = null
        viewModel.addServer(trimmed)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.ScreenCapture,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MiuixTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "连接你的电脑",
                        style = MiuixTheme.textStyles.title2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "kkwd 通过局域网加密通道监控 Windows 进程",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            item {
                KkwdCard {
                    Text(
                        text = "配对步骤",
                        style = MiuixTheme.textStyles.headline1,
                    )
                    Spacer(Modifier.height(10.dp))
                    StepRow("1", "在电脑上运行 kkwd pair")
                    StepRow("2", "复制以 kkwd1_ 开头的令牌")
                    StepRow("3", "粘贴到下方并点击连接")
                }
            }

            item {
                KkwdCard {
                    Button(
                        onClick = viewModel::openScanner,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Scan,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("扫描电脑上的二维码")
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "二维码包含电脑的全部局域网地址。扫码后会逐个测试连接，并让你选择可用的一个。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            item {
                KkwdCard {
                    Text(
                        text = "或手动输入令牌",
                        style = MiuixTheme.textStyles.headline1,
                    )
                    Spacer(Modifier.height(12.dp))
                    TextField(
                        value = token,
                        onValueChange = {
                            token = it
                            error = null
                        },
                        label = "kkwd1_…",
                        useLabelAsPlaceholder = true,
                        minLines = 3,
                        maxLines = 6,
                        textStyle = MiuixTheme.textStyles.footnote2.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            text = "从剪贴板粘贴",
                            onClick = { pasteFromClipboard() },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                        if (token.isNotEmpty()) {
                            TextButton(
                                text = "清空",
                                onClick = {
                                    token = ""
                                    error = null
                                },
                            )
                        }
                    }
                    if (error != null) {
                        Text(
                            text = error.orEmpty(),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.error,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { connect() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = token.isNotBlank(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text("连接")
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    insideMargin = PaddingValues(16.dp),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.tertiaryContainer,
                        contentColor = MiuixTheme.colorScheme.onTertiaryContainer,
                    ),
                ) {
                    Icon(
                        imageVector = MiuixIcons.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = MiuixTheme.colorScheme.onTertiaryContainer,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "令牌等同于管理员口令",
                        style = MiuixTheme.textStyles.body1,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "任何拿到令牌的设备都能查看并结束这台电脑上的进程。请勿截图或分享，只在可信局域网中使用。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.75f),
                    )
                }
            }

            item {
                Text(
                    text = "协议 v1 · 客户端 0.1.0",
                    modifier = Modifier.fillMaxWidth(),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun StepRow(index: String, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = index,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.size(10.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}
