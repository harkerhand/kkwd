// 二维码中的多地址配对包，对应 Rust 的 `PairingBundle`。
//
// App 扫描二维码后会为每个地址生成一个标准 `kkwd1_` 令牌，
// 然后逐个测试连接，由用户选择最终使用的地址。

package cn.harkerhand.kkwd.protocol

import java.util.Base64

data class PairingHost(
    val name: String?,
    val host: String,
)

data class PairingBundle(
    val version: Int,
    val port: Int,
    val serverPublicKey: ByteArray,
    val psk: ByteArray,
    val hosts: List<PairingHost>,
) {
    fun pairingInfo(host: String): PairingInfo = PairingInfo(
        version = PairingTokens.VERSION,
        host = host,
        port = port,
        serverPublicKey = serverPublicKey,
        psk = psk,
    )
}

/** 一个可测试、可选择的服务器地址。 */
data class PairingCandidate(
    val name: String?,
    val host: String,
    val port: Int,
    val token: String,
) {
    val label: String
        get() = name?.takeIf { it.isNotBlank() }
            ?.let { "$it · $host:$port" }
            ?: "$host:$port"
}

object PairingBundles {
    const val PREFIX: String = "kkwdb1_"
    const val VERSION: Int = 1

    private val decoder: Base64.Decoder = Base64.getUrlDecoder()

    /** 解析 `kkwdb1_` 多地址配对包。 */
    fun decode(raw: String): PairingBundle {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(PREFIX)) {
            throw PairingTokenException("配对二维码必须以 $PREFIX 开头")
        }
        val payload = try {
            decoder.decode(trimmed.substring(PREFIX.length))
        } catch (error: IllegalArgumentException) {
            throw PairingTokenException("配对二维码不是合法的 Base64URL 编码")
        }

        val bundle = try {
            val reader = PostcardReader(payload)
            val version = reader.readU32().toInt()
            val port = reader.readU32().toInt()
            val publicKey = reader.readFixedBytes(32)
            val psk = reader.readFixedBytes(32)
            val hostCount = reader.readCollectionSize()
            val hosts = ArrayList<PairingHost>(hostCount)
            repeat(hostCount) {
                hosts += PairingHost(
                    name = reader.readOptionString(),
                    host = reader.readString(),
                )
            }
            reader.ensureEnd()
            PairingBundle(version, port, publicKey, psk, hosts)
        } catch (error: KkwdProtocolException) {
            throw PairingTokenException("配对二维码内容无法解析：${error.message}")
        }

        if (bundle.version != VERSION) {
            throw PairingTokenException(
                "配对二维码版本不匹配：二维码为 v${bundle.version}，客户端支持 v$VERSION",
            )
        }
        if (bundle.port !in 1..65535) {
            throw PairingTokenException("端口号无效: ${bundle.port}")
        }
        if (bundle.hosts.isEmpty()) {
            throw PairingTokenException("配对二维码中没有服务器地址")
        }
        if (bundle.hosts.any { it.host.isBlank() }) {
            throw PairingTokenException("配对二维码包含空地址")
        }
        return bundle
    }

    /**
     * 解析扫描结果，同时兼容：
     * - `kkwdb1_` 多地址配对包；
     * - 单个或多个 `kkwd1_` 令牌（换行 / 空白分隔）。
     */
    fun parseCandidates(raw: String): List<PairingCandidate> {
        val trimmed = raw.trim()
        if (trimmed.startsWith(PREFIX)) {
            val bundle = decode(trimmed)
            return bundle.hosts
                .map { host ->
                    PairingCandidate(
                        name = host.name,
                        host = host.host,
                        port = bundle.port,
                        token = PairingTokens.encode(bundle.pairingInfo(host.host)),
                    )
                }
                .distinctBy { it.host to it.port }
        }

        val candidates = trimmed
            .split(Regex("\\s+"))
            .map(String::trim)
            .filter { it.startsWith(PairingTokens.PREFIX) }
            .mapNotNull { token ->
                runCatching { PairingTokens.decode(token) }.getOrNull()?.let { info ->
                    PairingCandidate(
                        name = null,
                        host = info.host,
                        port = info.port,
                        token = token,
                    )
                }
            }
            .distinctBy { it.host to it.port }

        if (candidates.isEmpty()) {
            throw PairingTokenException("二维码中没有有效的 kkwd 配对信息")
        }
        return candidates
    }
}
