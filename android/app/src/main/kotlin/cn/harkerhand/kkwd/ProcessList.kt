package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessInfo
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

private val visibleTools = setOf("explorer.exe", "cmd.exe", "conhost.exe", "openconsole.exe", "powershell.exe", "pwsh.exe")

internal val ProcessInfo.hideableSystemProcess: Boolean
    get() = windowsComponent && name.lowercase() !in visibleTools

internal fun ProcessInfo.matchesQuery(query: String) =
    name.contains(query, true) || displayName?.contains(query, true) == true ||
        exe?.contains(query, true) == true || user?.contains(query, true) == true

internal fun MainUiState.withSnapshot(
    source: List<ProcessInfo>,
    grouped: ProcessGroups = groupProcesses(source),
): MainUiState = copy(snapshot = source, groups = grouped).withSnapshot()

internal fun MainUiState.withSnapshot(): MainUiState {
    val filter = processFilter
    if (filter.showHidden != groups.includeHidden) {
        return copy(groups = groupProcesses(snapshot, filter.showHidden)).withSnapshot()
    }
    val needle = filter.search.trim()
    val byMetric = when (filter.sort) {
        SortKey.Cpu -> compareBy<ProcessInfo> { it.cpuUsage }
        SortKey.Memory -> compareBy { it.memory }
        SortKey.Name -> compareBy(String.CASE_INSENSITIVE_ORDER) { p: ProcessInfo -> p.displayName ?: p.name }
        SortKey.Pid -> compareBy { it.pid }
        SortKey.Smart -> compareBy { smartRanks[it.identity] ?: Int.MAX_VALUE }
        SortKey.RunTime -> compareBy { it.runTime }
    }
    val order = if (filter.sort != SortKey.Smart && filter.order == SortOrder.Desc) byMetric.reversed() else byMetric
    val (pinned, others) = groups.rows.filter {
        if (!filter.showHidden && it.creationTime == 0L) return@filter false
        if (settings.hideSystemProcesses && it.hideableSystemProcess) return@filter false
        needle.isEmpty() || it.matchesQuery(needle) ||
            groups.members[it.identity]?.any { member -> member.matchesQuery(needle) } == true
    }.partition { it.matchesFavorite(settings.favorites) }
    if (rankingPaused && filter.sort == SortKey.Smart) {
        val remaining = (pinned + others).associateByTo(linkedMapOf()) { it.identity }
        val held = processes.mapNotNull { remaining.remove(it.identity) }
        return copy(processes = held + remaining.values)
    }
    val stable = order.thenBy { it.pid }
    return copy(processes = pinned.sortedWith(stable) + others.sortedWith(stable))
}
