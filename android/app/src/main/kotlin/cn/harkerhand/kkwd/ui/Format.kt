// 界面展示用的格式化函数。

package cn.harkerhand.kkwd.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val byteUnits = arrayOf("B", "KB", "MB", "GB", "TB", "PB")

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < byteUnits.lastIndex) {
        value /= 1024
        unit++
    }
    return if (unit == 0) {
        "${value.toLong()} ${byteUnits[unit]}"
    } else {
        String.format(Locale.US, "%.1f %s", value, byteUnits[unit])
    }
}

fun formatPercent(value: Float): String =
    String.format(Locale.US, "%.1f%%", value.coerceAtLeast(0f))

fun formatUptime(seconds: Long): String {
    if (seconds <= 0) return "—"
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3_600
    val minutes = (seconds % 3_600) / 60
    return buildString {
        if (days > 0) append("${days} 天 ")
        if (days > 0 || hours > 0) append("${hours} 小时 ")
        append("${minutes} 分")
    }.trim()
}

fun formatStartTime(epochSeconds: Long): String {
    if (epochSeconds <= 0) return "—"
    return runCatching {
        Instant.ofEpochSecond(epochSeconds)
            .atZone(ZoneId.systemDefault())
            .format(timeFormatter)
    }.getOrDefault("—")
}

fun formatTimestamp(epochMs: Long?): String {
    if (epochMs == null || epochMs <= 0) return "—"
    return runCatching {
        Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(timeFormatter)
    }.getOrDefault("—")
}
