package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessId
import cn.harkerhand.kkwd.protocol.ProcessInfo

/** 汇总值只用于列表展示和排名。成员包含主进程，保留每个 PID 的原始数据。 */
data class ProcessGroups(
    val rows: List<ProcessInfo> = emptyList(),
    val includeHidden: Boolean = false,
    val members: Map<ProcessId, List<ProcessInfo>> = emptyMap(),
)

// 同一解释器的父子进程也可能运行完全不同的任务。
private val taskHosts = Regex(
    """(?:pythonw?[\d.]*|py|javaw?|node|deno|bun|dotnet|ruby|perl|php|cmd|powershell|pwsh|bash|sh|wscript|cscript|rundll32|svchost|dllhost)(?:\.exe)?""",
    RegexOption.IGNORE_CASE,
)

internal val ProcessInfo.isServiceHost: Boolean
    get() = windowsComponent && name.equals("svchost.exe", ignoreCase = true)

internal fun groupProcesses(source: List<ProcessInfo>, includeHidden: Boolean = false): ProcessGroups {
    val byPid = source.associateBy { it.pid }
    val roots = mutableMapOf<Long, ProcessInfo>()
    val families = mutableMapOf<ProcessId, MutableList<ProcessInfo>>()

    // 服务宿主通常是兄弟进程，跨账户汇总。最早启动的可验证实例用于稳定定位。
    val hosts = source.filter { it.isServiceHost && (includeHidden || it.creationTime != 0L) }
        .sortedWith(compareBy<ProcessInfo> { it.creationTime == 0L }.thenBy { it.creationTime }.thenBy { it.pid })
    if (hosts.size > 1) {
        val root = hosts.first()
        families[root.identity] = hosts.toMutableList()
        for (host in hosts.drop(1)) roots[host.pid] = root
    }

    // 按创建时间处理，保证父进程先确定归属。时间不明或相同时保守地分开。
    for (child in source.sortedBy { it.creationTime }) {
        val parent = child.parentPid?.let(byPid::get) ?: continue
        if (parent.creationTime <= 0 || parent.creationTime >= child.creationTime) continue
        if (child.user.isNullOrBlank() || !child.user.equals(parent.user, ignoreCase = true)) continue
        val path = child.exe ?: continue
        if ('/' !in path && '\\' !in path) continue
        if (!path.equals(parent.exe, ignoreCase = true) || taskHosts.matches(executableFileName(child))) continue
        val root = roots[parent.pid] ?: parent
        roots[child.pid] = root
        families.getOrPut(root.identity) { mutableListOf(root) }.add(child)
    }
    if (families.isEmpty()) return ProcessGroups(source, includeHidden)
    val rows = source.mapNotNull { process ->
        if (process.pid in roots) return@mapNotNull null
        val family = families[process.identity] ?: return@mapNotNull process
        process.copy(
            displayName = if (process.isServiceHost) "服务主机" else process.displayName,
            user = if (process.isServiceHost) null else process.user,
            cpuUsage = family.sumOf { it.cpuUsage.toDouble() }.toFloat(),
            memory = family.sumOf { it.memory },
        )
    }
    return ProcessGroups(rows, includeHidden, families)
}
