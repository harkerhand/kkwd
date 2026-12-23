package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessId
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.ProcessListResponse
import kotlin.math.expm1

internal val ProcessInfo.identity get() = ProcessId(pid, creationTime)

private enum class Owner { User, Background, System }

private val serviceAccounts = setOf("system", "local service", "network service", "localsystem",
    "s-1-5-18", "s-1-5-19", "s-1-5-20", "root")

private fun String.isService() = substringAfterLast('\\') in serviceAccounts ||
    startsWith("nt service\\") || startsWith("nt authority\\")

private fun ProcessInfo.owner(byPid: Map<Long, ProcessInfo>): Owner {
    if (hideableSystemProcess) return Owner.System
    val account = user?.trim()?.lowercase().orEmpty()
    val path = exe?.replace('\\', '/')?.lowercase().orEmpty()
    val parent = parentPid?.let(byPid::get)?.takeIf {
        it.creationTime > 0 && it.creationTime <= creationTime && it.pid != pid
    }
    val parentAccount = parent?.user?.trim()?.lowercase().orEmpty()
    val systemPath = path.contains("/windows/") || path.startsWith("/usr/sbin/")
    val profile = path.contains("/users/") || path.startsWith("/home/")
    return when {
        account.isService() && (systemPath || parentAccount.isService()) -> Owner.System
        account.isService() -> Owner.Background
        account.isNotEmpty() && (profile || account == parentAccount ||
            (path.isNotEmpty() && !systemPath && !parentAccount.isService())) -> Owner.User
        profile && parentAccount.isNotEmpty() && !parentAccount.isService() -> Owner.User
        else -> Owner.Background
    }
}

/** 每次连接独立维护。所有负载阈值均以整机 CPU 百分比计。 */
internal class SmartRanking(private val cores: Int) {
    private class Entry(val id: ProcessId, var mean: Double) {
        var group = 2
        var active = false
        var boosted = false
        var spike = false
        var highSince: Long? = null
        var lowSince: Long? = null

        fun sample(owner: Owner, cpu: Double, now: Long, alpha: Double) {
            mean += alpha * (cpu - mean)
            active = if (active) mean >= 0.1 else mean > 0.3
            highSince = if (cpu > 10) highSince ?: now else null
            lowSince = if (cpu < 5) lowSince ?: now else null
            if ((cpu > 25 && spike) || now - (highSince ?: now) >= 5000) boosted = true
            if (now - (lowSince ?: now) >= 8000) boosted = false
            spike = cpu > 25
            group = when {
                owner == Owner.User -> if (active) 0 else 1
                boosted -> 0
                owner == Owner.System -> 3
                else -> 2
            }
        }
    }

    private var seq = -1L
    private var timestamp = 0L
    private var lastSort = 0L
    private val entries = mutableMapOf<ProcessId, Entry>()
    private val order = mutableListOf<Entry>()
    private var ranks = emptyMap<ProcessId, Int>()

    fun update(page: ProcessListResponse): Map<ProcessId, Int> {
        if (page.seq <= seq) return ranks
        seq = page.seq
        val now = maxOf(timestamp, page.timestampMs)
        val alpha = -expm1(-(now - timestamp) / 3000.0)
        timestamp = now
        val byPid = page.processes.associateBy { it.pid }
        order.removeAll { entry ->
            val gone = byPid[entry.id.pid]?.creationTime != entry.id.creationTime
            if (gone) entries.remove(entry.id)
            gone
        }
        val fresh = mutableListOf<Entry>()
        for (p in page.processes) {
            val cpu = p.cpuUsage.toDouble() / cores.coerceAtLeast(1)
            val id = p.identity
            val entry = entries.getOrPut(id) { Entry(id, cpu).also(fresh::add) }
            entry.sample(p.owner(byPid), cpu, now, alpha)
        }

        // 换位门槛不具传递性，只对相邻项做判断，不能用作通用排序比较器。
        val initial = order.isEmpty()
        if (initial || now - lastSort >= 2000) {
            lastSort = now
            for (i in 1 until order.size) {
                val next = order[i]
                var j = i
                while (j > 0) {
                    val prev = order[j - 1]
                    if (next.group > prev.group) break
                    if (next.group == prev.group &&
                        (next.mean <= prev.mean * 1.15 || next.mean - prev.mean <= 0.3)) break
                    order[j--] = prev
                }
                order[j] = next
            }
        }
        val metric = compareBy<Entry> { it.group }.thenByDescending { it.mean }.thenBy { it.id.pid }
        fresh.sortWith(metric)
        if (initial) order.addAll(fresh)
        else for (entry in fresh) {
            val index = order.indexOfFirst { metric.compare(entry, it) < 0 }
            order.add(if (index < 0) order.size else index, entry)
        }
        ranks = order.withIndex().associate { it.value.id to it.index }
        return ranks
    }
}
