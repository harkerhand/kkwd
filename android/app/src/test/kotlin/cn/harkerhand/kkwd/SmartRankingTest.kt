package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.ProcessListResponse
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SmartRankingTest {
    private fun user(pid: Long, cpu: Float) = ProcessInfo(
        pid, 1, null, "tool.exe", "C:/Tools/tool.exe", "Run", cpu, 1, 1, 0, 0, "Alice"
    )

    private val service = user(2, 0f).copy(user = "SYSTEM", exe = "C:/Windows/System32/service.exe")

    @Test fun replayMinute() {
        val random = Random(42)
        val ranking = SmartRanking(8)
        val frames = (0L..60L).map { sec ->
            val rows = (1L..20L).map { pid ->
                val load = 16f + pid + random.nextFloat() * 10 + if (pid == 1L && sec >= 30) 64 else 0
                user(pid, load)
            }
            val ranks = ranking.update(ProcessListResponse(sec, sec * 1000, rows))
            MainUiState(smartRanks = ranks).withSnapshot(rows)
        }
        fun changes(sort: SortKey): Int {
            val tops = frames.map { frame ->
                frame.copy(processFilter = ProcessFilter(sort = sort)).withSnapshot().processes.take(10).map { it.pid }
            }
            return tops.zipWithNext().sumOf { (a, b) -> a.indices.count { a[it] != b[it] } }
        }
        val smart = changes(SortKey.Smart)
        val raw = changes(SortKey.Cpu)
        println("Top ten changed positions per minute: smart=$smart raw=$raw")
        assertTrue(smart < raw)
        assertEquals(1L, frames.last().processes.first().pid)
    }

    @Test fun sustainedLoadAndRecovery() {
        val ranking = SmartRanking(4)
        fun first(sec: Long, cpu: Float, created: Long = 1): Long {
            val rows = listOf(user(1, 0f), service.copy(cpuUsage = cpu, creationTime = created))
            return ranking.update(ProcessListResponse(sec, sec * 1000, rows)).minBy { it.value }.key.pid
        }
        assertEquals(1L, first(0, 110f))
        assertEquals(1L, first(0, 110f))
        assertEquals(1L, first(2, 0f))
        assertEquals(1L, first(4, 50f))
        assertEquals(1L, first(8, 50f))
        assertEquals(2L, first(10, 50f))
        assertEquals(2L, first(12, 0f))
        assertEquals(2L, first(18, 0f))
        assertEquals(1L, first(20, 0f))
        assertEquals(1L, first(22, 110f))
        assertEquals(2L, first(24, 110f))
        assertEquals(1L, first(25, 0f, created = 2))
    }

    @Test fun pausedListUsesFreshValuesAndRemovesExits() {
        val ranking = SmartRanking(1)
        val initial = listOf(user(1, 10f), user(2, 2f), user(3, 1f))
        val next = listOf(user(1, 0f), user(2, 50f), user(4, 1f))
        val state = MainUiState(smartRanks = ranking.update(ProcessListResponse(1, 0, initial))).withSnapshot(initial)
        val held = state.copy(rankingPaused = true,
            smartRanks = ranking.update(ProcessListResponse(2, 4000, next))).withSnapshot(next)
        assertEquals(next, held.processes)
        assertEquals(2L, held.copy(rankingPaused = false).withSnapshot().processes.first().pid)
    }
}
