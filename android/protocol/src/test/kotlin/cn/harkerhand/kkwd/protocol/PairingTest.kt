package cn.harkerhand.kkwd.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingTest {
    // 由 Rust 侧 PairingInfo::encode 生成的固定向量。
    private val rustToken =
        "kkwd1_AQsxOTIuMTY4LjEuNZRNAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQGrq6urq6urq6urq6urq6ur" +
            "q6urq6urq6urq6urq6urqw"

    @Test
    fun `解析 Rust 生成的配对令牌`() {
        val info = PairingTokens.decode(rustToken)

        assertEquals(1, info.version)
        assertEquals("192.168.1.5", info.host)
        assertEquals(9876, info.port)
        assertArrayEquals(ByteArray(32) { 0x01 }, info.serverPublicKey)
        assertArrayEquals(ByteArray(32) { 0xAB.toByte() }, info.psk)
    }

    @Test
    fun `重新编码得到相同令牌`() {
        val info = PairingInfo(
            version = 1,
            host = "192.168.1.5",
            port = 9876,
            serverPublicKey = ByteArray(32) { 0x01 },
            psk = ByteArray(32) { 0xAB.toByte() },
        )
        assertEquals(rustToken, PairingTokens.encode(info))
    }

    @Test
    fun `拒绝无效令牌`() {
        assertThrows(PairingTokenException::class.java) {
            PairingTokens.decode("not-a-token")
        }
        assertThrows(PairingTokenException::class.java) {
            PairingTokens.decode("kkwd1_$$$$")
        }
        assertThrows(PairingTokenException::class.java) {
            PairingTokens.decode("kkwd1_")
        }
    }

    // 由 Rust 端 PairingBundle 生成的固定向量。
    private val rustBundle =
        "kkwdb1_AZRNEREREREREREREREREREREREREREREREREREREREREREiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIgIBCeS7peWkque9kQsxOTIuMTY4LjEuNQEFV2ktRmkIMTAuMC4wLjI"
    private val rustToken1 =
        "kkwd1_AQsxOTIuMTY4LjEuNZRNEREREREREREREREREREREREREREREREREREREREREREiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIg"
    private val rustToken2 =
        "kkwd1_AQgxMC4wLjAuMpRNEREREREREREREREREREREREREREREREREREREREREREiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIg"

    @Test
    fun `解析多地址配对二维码`() {
        val bundle = PairingBundles.decode(rustBundle)

        assertEquals(1, bundle.version)
        assertEquals(9876, bundle.port)
        assertArrayEquals(ByteArray(32) { 0x11 }, bundle.serverPublicKey)
        assertArrayEquals(ByteArray(32) { 0x22 }, bundle.psk)
        assertEquals(2, bundle.hosts.size)
        assertEquals("以太网", bundle.hosts[0].name)
        assertEquals("192.168.1.5", bundle.hosts[0].host)
        assertEquals("Wi-Fi", bundle.hosts[1].name)
        assertEquals("10.0.0.2", bundle.hosts[1].host)
    }

    @Test
    fun `多地址二维码为每个地址生成令牌`() {
        val candidates = PairingBundles.parseCandidates(rustBundle)

        assertEquals(2, candidates.size)
        assertEquals("以太网 · 192.168.1.5:9876", candidates[0].label)
        assertEquals(rustToken1, candidates[0].token)
        assertEquals(rustToken2, candidates[1].token)
    }

    @Test
    fun `兼容单个或多个旧令牌`() {
        val single = PairingBundles.parseCandidates(rustToken1)
        assertEquals(1, single.size)
        assertEquals("192.168.1.5", single[0].host)

        val multiple = PairingBundles.parseCandidates("$rustToken1\n$rustToken2")
        assertEquals(2, multiple.size)
        assertEquals("10.0.0.2", multiple[1].host)

        assertThrows(PairingTokenException::class.java) {
            PairingBundles.parseCandidates("https://example.com")
        }
    }

    @Test
    fun `修改地址后重新编码令牌`() {
        val moved = PairingTokens.rehost(rustToken, "10.0.0.2", 9999)
        val info = PairingTokens.decode(moved)

        assertEquals("10.0.0.2", info.host)
        assertEquals(9999, info.port)
        assertArrayEquals(ByteArray(32) { 0x01 }, info.serverPublicKey)
        assertArrayEquals(ByteArray(32) { 0xAB.toByte() }, info.psk)
    }
}
