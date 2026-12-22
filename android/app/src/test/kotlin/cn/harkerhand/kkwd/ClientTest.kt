package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.data.AppSettings
import cn.harkerhand.kkwd.protocol.*
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ClientTest {
    private fun process(pid: Long, name: String, cpu: Float) =
        ProcessInfo(pid, 123, null, name, "C:/Tools/$name", "Run", cpu, 10, 10, 1, 1, "Alice")

    @Test
    fun localSearchAndPinnedSort() {
        val rows = listOf(process(3, "b.exe", 20f), process(1, "IDE.exe", 0f), process(2, "a.exe", 20f))
        val state = MainUiState(settings = AppSettings(favorites = listOf("ide"))).withSnapshot(rows)
        assertEquals(listOf(1L, 2L, 3L), state.processes.map { it.pid })
        for (q in listOf("TOOLS", "alice")) {
            assertEquals(3, state.copy(processFilter = ProcessFilter(search = q)).withSnapshot().processes.size)
        }
        assertEquals(3L, state.copy(processFilter = ProcessFilter(search = "b.exe")).withSnapshot().processes.single().pid)
    }

    @Test
    fun manualFailureReconnectsWithoutReplayingAction() = runBlocking {
        var state = MainUiState()
        val opens = AtomicInteger()
        val actions = AtomicInteger()
        val manager = ConnectionManager(this, { state = it(state) }, {}) {
            opens.incrementAndGet()
            object : ConnectionManager.Session {
                override fun close() {}
                override fun request(command: Request): Response = when (command) {
                    Request.ServerInfo -> Response.ServerInfo(ServerInfo("pc", null, null, null, "", null, 1, 1000, 0, "", emptyList()))
                    is Request.Stop -> {
                        actions.incrementAndGet()
                        error("disconnected")
                    }
                    else -> Response.Pong
                }
            }
        }
        try {
            manager.select("pc")
            withTimeout(5000) {
                while (state.connection != ConnectionState.Connected) delay(10)
                manager.configure(false, 5000)
                manager.submit(Request.Stop(ProcessId(2, 123)))
                while (opens.get() < 2 || state.connection != ConnectionState.Connected) delay(10)
            }
            assertEquals(2, opens.get())
            assertEquals(1, actions.get())
        } finally {
            manager.select(null)
        }
        assertTrue(state.snapshot.isEmpty())
    }

    @Test
    fun switchingServerDiscardsLateSnapshot() = runBlocking {
        var state = MainUiState()
        val started = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val manager = ConnectionManager(this, { state = it(state) }, {}) { server ->
            object : ConnectionManager.Session {
                override fun close() {
                    if (server == "old") closed.complete(Unit)
                }

                override fun request(command: Request): Response {
                    if (command == Request.ServerInfo) {
                        return Response.ServerInfo(ServerInfo(server, null, null, null, "", null, 1, 1000, 0, "", emptyList()))
                    }
                    if (server == "old") {
                        started.complete(Unit)
                        release.await()
                    }
                    val rows = listOf(process(1, server, 0f))
                    return Response.Processes(ProcessListResponse(1, 0, rows))
                }
            }
        }
        try {
            withTimeout(5000) {
                manager.configure(false, 1000)
                manager.showProcesses(true)
                manager.select("old")
                started.await()
                manager.select("new")
                while (state.snapshot.isEmpty()) delay(10)
                release.countDown()
                closed.await()
                assertEquals("new", state.snapshot.single().name)
                assertEquals("new", state.serverInfo?.hostname)
            }
        } finally {
            release.countDown()
            manager.select(null)
        }
    }
}
