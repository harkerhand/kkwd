package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.SortKey
import cn.harkerhand.kkwd.protocol.SortOrder

/** 取进程的可执行文件名；没有 exe 路径时退回进程名。 */
fun executableFileName(process: ProcessInfo): String {
    val path = process.exe?.takeIf { it.isNotBlank() } ?: return process.name
    return path
        .substringAfterLast('\\')
        .substringAfterLast('/')
        .ifBlank { process.name }
}

/** 进程是否命中任意收藏关键词（不区分大小写的包含匹配）。 */
fun ProcessInfo.matchesFavorite(favorites: List<String>): Boolean {
    if (favorites.isEmpty()) return false
    val name = executableFileName(this)
    return favorites.any { keyword ->
        keyword.isNotBlank() && name.contains(keyword, ignoreCase = true)
    }
}

internal fun MainUiState.withSnapshot(source: List<ProcessInfo> = snapshot): MainUiState {
    val filter = processFilter
    val needle = filter.search.trim()
    val byMetric = when (filter.sort) {
        SortKey.Cpu -> compareBy<ProcessInfo> { it.cpuUsage }
        SortKey.Memory -> compareBy { it.memory }
        SortKey.Name -> compareBy(String.CASE_INSENSITIVE_ORDER) { p: ProcessInfo -> p.name }
        SortKey.Pid -> compareBy { it.pid }
        SortKey.StartTime -> compareBy { it.startTime }
        SortKey.RunTime -> compareBy { it.runTime }
    }
    val order = if (filter.order == SortOrder.Desc) byMetric.reversed() else byMetric
    val (pinned, others) = source.filter {
        if (!filter.showHidden && it.creationTime == 0L) return@filter false
        needle.isEmpty() || it.name.contains(needle, true) ||
            it.exe?.contains(needle, true) == true || it.user?.contains(needle, true) == true
    }.partition { it.matchesFavorite(settings.favorites) }
    val stable = order.thenBy { it.pid }
    return copy(snapshot = source, processes = pinned.sortedWith(stable) + others.sortedWith(stable))
}
