package cn.harkerhand.kkwd.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PostcardTest {
    private fun String.hexToBytes(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun `请求编码与 Rust 一致`() {
        val vectors = mapOf(
            "00" to Request.ServerInfo,
            "01" to Request.System,
            "06" to Request.Ping,
            "03e121" to Request.Stop(4321),
            "04bd44" to Request.Kill(8765),
            "0501040102ac02f0a204" to Request.Batch(
                BatchRequest(KillAction.Kill, listOf(1, 2, 300, 70_000)),
            ),
            "02010be6b58be8af95207465737402013264010a6368726f6d652e657865" to Request.Processes(
                ProcessQuery(
                    q = "测试 test",
                    sort = SortKey.Cpu,
                    order = SortOrder.Desc,
                    limit = 50,
                    offset = 100,
                    favorites = listOf("chrome.exe"),
                ),
            ),
        )

        vectors.forEach { (expected, request) ->
            assertEquals(expected, encodeRequest(request).toHex())
        }
    }

    @Test
    fun `解析 ServerInfo 响应`() {
        val hex = "000101074b4b57442d5043010757696e646f7773010a57696e646f7773203131000f" +
            "546573742043505520e6b58be8af95010810e80780bcaaa2b931"
        val info = (decodeResponse(hex.hexToBytes()) as Response.ServerInfo).info

        assertEquals(1, info.protocolVersion)
        assertEquals("KKWD-PC", info.hostname)
        assertEquals("Windows", info.osName)
        assertEquals("Windows 11", info.osVersion)
        assertNull(info.kernelVersion)
        assertEquals("Test CPU 测试", info.cpuBrand)
        assertEquals(8, info.physicalCores)
        assertEquals(16, info.logicalCores)
        assertEquals(1000, info.intervalMs)
        assertEquals(1_699_000_000_000, info.startedAtMs)
    }

    @Test
    fun `解析 System 响应`() {
        val hex = "012a80d095ffbc3100002a4203000020410000a0410000f0418080808080018080808030" +
            "80808080208080808004c0c407010106e58e82e595860108546573742047505501000015" +
            "42018080808060018080808018"
        val response = (decodeResponse(hex.hexToBytes()) as Response.System).system

        assertEquals(42, response.seq)
        assertEquals(1_700_000_000_000, response.timestampMs)
        assertEquals(42.5f, response.system.cpuUsage)
        assertEquals(listOf(10f, 20f, 30f), response.system.perCoreUsage)
        assertEquals(32L * 1024 * 1024 * 1024, response.system.memoryTotal)
        assertEquals(12L * 1024 * 1024 * 1024, response.system.memoryUsed)
        assertEquals(123_456, response.system.uptimeSecs)
        val gpu = response.system.gpus.single()
        assertEquals("厂商", gpu.vendor)
        assertEquals("Test GPU", gpu.model)
        assertEquals(37.25f, gpu.usage)
        assertEquals(24L * 1024 * 1024 * 1024, gpu.totalMemory)
    }

    @Test
    fun `解析进程列表响应`() {
        val hex = "020781d095ffbc317b0192210010e6b58be8af95e8bf9be7a88b2e6578650114433a5c" +
            "e6b58be8af955ce8bf9be7a88b2e6578650352756e00004c418080808002808080800880" +
            "a0f8fa05901c00"
        val response = (decodeResponse(hex.hexToBytes()) as Response.Processes).processes

        assertEquals(7, response.seq)
        assertEquals(123, response.total)
        val process = response.processes.single()
        assertEquals(4242, process.pid)
        assertNull(process.parentPid)
        assertEquals("测试进程.exe", process.name)
        assertEquals("C:\\测试\\进程.exe", process.exe)
        assertEquals("Run", process.status)
        assertEquals(12.75f, process.cpuUsage)
        assertEquals(512L * 1024 * 1024, process.memory)
        assertEquals(3600, process.runTime)
        assertNull(process.user)
    }

    @Test
    fun `解析操作与批量响应`() {
        val actionHex = "039221010ce6b58be8af95e8bf9be7a88b0112e5b7b2e58f91e9808120574d5f434c4f5345"
        val action = (decodeResponse(actionHex.hexToBytes()) as Response.Action).result
        assertEquals(4242, action.pid)
        assertEquals("测试进程", action.name)
        assertTrue(action.success)
        assertEquals("已发送 WM_CLOSE", action.message)

        val batchHex = "0402010001026f6b020101780006e5a4b1e8b4a5"
        val batch = (decodeResponse(batchHex.hexToBytes()) as Response.Batch).response
        assertEquals(2, batch.results.size)
        assertEquals(1, batch.results[0].pid)
        assertTrue(batch.results[0].success)
        assertEquals(2, batch.results[1].pid)
        assertEquals("x", batch.results[1].name)
        assertFalse(batch.results[1].success)
        assertEquals("失败", batch.results[1].message)
    }

    @Test
    fun `解析 Pong 与错误响应`() {
        assertTrue(decodeResponse("05".hexToBytes()) is Response.Pong)
        val error = decodeResponse("0606e99499e8afaf".hexToBytes()) as Response.Error
        assertEquals("错误", error.message)
    }

    @Test
    fun `拒绝截断或多余数据`() {
        assertThrows(KkwdProtocolException::class.java) {
            decodeResponse("00ff".hexToBytes())
        }
        assertThrows(KkwdProtocolException::class.java) {
            decodeResponse(byteArrayOf(0x02))
        }
        assertThrows(KkwdProtocolException::class.java) {
            decodeResponse(byteArrayOf(0x7F))
        }
        assertThrows(PairingTokenException::class.java) {
            PairingTokens.decode("kkwd1_AQ")
        }
    }
}
