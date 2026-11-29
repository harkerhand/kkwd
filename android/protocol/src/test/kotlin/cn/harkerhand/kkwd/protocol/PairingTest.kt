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
}
