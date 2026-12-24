// 端到端互操作测试：Kotlin → JNI → Rust shared → 真实 TCP 服务端。
//
// Gradle 会先运行 cargo build，并通过系统属性传入本机动态库和测试服务端路径。
// 如果直接在 IDE 里运行而缺少这些属性，测试会被跳过。

package cn.harkerhand.kkwd.protocol

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class NativeInteropTest {
    @Test
    fun `与 Rust 服务端完成握手并收发所有消息`() {
        val libraryPath = System.getProperty("kkwd.nativeLib")
        val serverPath = System.getProperty("kkwd.interopServer")
        assumeTrue("未提供 kkwd.nativeLib", !libraryPath.isNullOrBlank())
        assumeTrue("未提供 kkwd.interopServer", !serverPath.isNullOrBlank())
        assumeTrue("Rust 动态库不存在", File(libraryPath!!).isFile)
        assumeTrue("Rust 测试服务端不存在", File(serverPath!!).isFile)

        val process = ProcessBuilder(serverPath)
            .redirectErrorStream(true)
            .start()
        val outputLines = mutableListOf<String>()

        try {
            val reader = process.inputStream.bufferedReader()
            val tokenLine = reader.readLine()
            val portLine = reader.readLine()
            assertNotNull("测试服务端未输出令牌", tokenLine)
            assertNotNull("测试服务端未输出端口", portLine)
            outputLines += tokenLine!!
            outputLines += portLine!!

            val token = tokenLine.removePrefix("TOKEN ")
            val port = portLine.removePrefix("PORT ").toInt()
            val pairing = PairingTokens.decode(token)
            assertEquals("127.0.0.1", pairing.host)
            assertEquals(port, pairing.port)

            KkwdClient.connect(token, timeoutMs = 5_000).use { client ->
                assertTrue(client.request(Request.Ping) is Response.Pong)

                // 超过 32 KiB 的字段用于验证分块重组。
                val info = (client.request(Request.ServerInfo) as Response.ServerInfo).info
                assertEquals("KKWD-测试主机", info.hostname)
                assertEquals(16, info.logicalCores)
                assertTrue(info.iperf3Enabled)
                assertEquals(Response.SpeedTest(5201), client.request(Request.SpeedTest("127.0.0.1")))
                assertTrue(info.cpuBrand.length > 100_000)
                assertTrue(info.cpuBrand.endsWith("测试 CPU"))

                val system = (client.request(Request.System) as Response.System).system
                assertEquals(42L, system.seq)
                assertEquals(42.5f, system.system.cpuUsage)
                assertEquals(8, system.system.perCoreUsage.size)
                assertEquals(37.25f, system.system.gpus.single().usage)
                assertEquals("测试显卡厂商", system.system.gpus.single().vendor)

                val page = (client.request(Request.Processes) as Response.Processes).processes
                val processInfo = page.processes.single()
                assertEquals(4242L, processInfo.pid)
                assertEquals(133000000000000001L, processInfo.creationTime)
                assertEquals("C:\\测试 目录\\进程.exe", processInfo.exe)
                assertEquals("测试用户", processInfo.user)
                assertEquals("测试程序", processInfo.displayName)
                assertTrue(processInfo.windowsComponent)

                // 混合缺失图标和跨帧图片，检查批量响应顺序。
                val id = ProcessId(processInfo.pid, processInfo.creationTime)
                val icons = client.request(Request.Icons(listOf(id, id.copy(creationTime = 1), id))) as Response.Icons
                assertEquals(listOf(17000, 0, 17000), icons.images.map { it.size })
                assertTrue(icons.images.last().all { it == 0x89.toByte() })

                val stopped = (client.request(Request.Stop(ProcessId(1234, 300))) as Response.Action).result
                assertTrue(stopped.success)
                assertEquals(1234L, stopped.pid)
                assertTrue(stopped.message.contains("WM_CLOSE"))

                val kill = (client.request(Request.Kill(ProcessId(999, 123))) as Response.Action).result
                assertFalse(kill.success)

                // 一万个 PID 的请求会跨越多个 32 KiB 分块；响应同样包含大量结果。
                val pids = (0 until 10_000).map { ProcessId(it.toLong(), 300) }
                val batch = (client.request(
                    Request.Batch(BatchRequest(KillAction.Kill, pids)),
                ) as Response.Batch).response
                assertEquals(10_000, batch.results.size)
                assertEquals(0L, batch.results.first().pid)
                assertEquals(9_999L, batch.results.last().pid)
                assertTrue(batch.results.first().message.contains("Kill"))

                assertTrue(client.request(Request.Ping) is Response.Pong)
            }
        } finally {
            process.destroy()
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
            }
        }
    }
}
