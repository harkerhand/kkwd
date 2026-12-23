// 通用 Miuix 组件与对话框。

package cn.harkerhand.kkwd.ui

import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.blur.*

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun KkwdCard(
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        insideMargin = insideMargin,
        content = content,
    )
}

/** 圆角进度条，用于 CPU / 内存等指标。 */
@Composable
fun MetricBar(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        label = "MetricBarProgress",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(MiuixTheme.colorScheme.surfaceContainerHighest),
    ) {
        Box(
            Modifier
                .fillMaxWidth(animated)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(color),
        )
    }
}

@Composable
fun InfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MiuixTheme.colorScheme.onSurface,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.width(88.dp),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            style = MiuixTheme.textStyles.body2,
            color = valueColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun SettingsRow(
    title: String,
    summary: String? = null,
    trailingText: String? = null,
    startIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    endActions: (@Composable () -> Unit)? = null,
) {
    BasicComponent(
        title = title,
        summary = summary,
        onClick = onClick,
        startAction = if (startIcon == null) {
            null
        } else {
            {
                Icon(
                    imageVector = startIcon,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = 14.dp)
                        .size(22.dp),
                    tint = MiuixTheme.colorScheme.primary,
                )
            }
        },
        endActions = {
            if (trailingText != null) {
                Text(
                    text = trailingText,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.width(4.dp))
            }
            if (endActions != null) {
                endActions()
            } else if (onClick != null) {
                Icon(
                    imageVector = MiuixIcons.Symbol.ChevronForward.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                )
            }
        },
    )
}

@Composable
fun SwitchRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        onClick = { onCheckedChange(!checked) },
        endActions = {
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        },
    )
}

@Composable
internal fun rememberPageBackdrop() =
    if (android.os.Build.VERSION.SDK_INT >= 33 && top.yukonga.miuix.kmp.material.isRuntimeShaderSupported())
        rememberLayerBackdrop(backgroundColor = MiuixTheme.colorScheme.surface)
    else null

@Composable
fun ConfirmDialog(
    backdrop: Backdrop?,
    show: Boolean,
    title: String,
    summary: String,
    confirmText: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        backdrop = backdrop,
        show = show,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
        largeScreen = false,
        outsideMargin = androidx.compose.ui.unit.DpSize(12.dp, 0.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassDialogButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text("取消")
            }
            GlassDialogButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                modifier = Modifier.weight(1f),
                role = if (destructive) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
            ) {
                Text(confirmText)
            }
        }
    }
}

/** 小圆点状态标记。 */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(color),
    )
}

/** 统一样式的胶囊标签。 */
@Composable
fun StatusPill(
    text: String,
    contentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color = contentColor, size = 6.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2,
            color = contentColor,
        )
    }
}
