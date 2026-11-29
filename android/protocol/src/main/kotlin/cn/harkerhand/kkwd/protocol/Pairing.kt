// 配对令牌编解码：`kkwd1_<base64url(postcard(PairingInfo))>`。
// 令牌包含服务器地址、静态公钥和 PSK，等同于管理员口令，界面层不要打印完整内容。

package cn.harkerhand.kkwd.protocol

import java.util.Base64

object PairingTokens {
    const val PREFIX: String = "kkwd1_"
    const val VERSION: Int = 1

    private val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder: Base64.Decoder = Base64.getUrlDecoder()

    /** 将配对信息编码为令牌。 */
    fun encode(info: PairingInfo): String {
        val payload = encodePairingPayload(info)
        return PREFIX + encoder.encodeToString(payload)
    }

    /**
     * 修改地址 / 端口并重新编码令牌，保留原有服务器公钥与 PSK。
     *
     * @throws PairingTokenException 原令牌无效或新地址 / 端口非法。
     */
    fun rehost(token: String, host: String, port: Int): String {
        val trimmedHost = host.trim()
        if (trimmedHost.isBlank()) {
            throw PairingTokenException("服务器地址不能为空")
        }
        if (port !in 1..65535) {
            throw PairingTokenException("端口必须在 1–65535 之间")
        }
        val info = decode(token)
        return encode(
            PairingInfo(
                version = info.version,
                host = trimmedHost,
                port = port,
                serverPublicKey = info.serverPublicKey,
                psk = info.psk,
            ),
        )
    }

    /**
     * 解析配对令牌。
     *
     * @throws PairingTokenException 令牌格式错误、版本不匹配或内容非法。
     */
    fun decode(token: String): PairingInfo {
        val trimmed = token.trim()
        if (!trimmed.startsWith(PREFIX)) {
            throw PairingTokenException("令牌必须以 $PREFIX 开头")
        }
        val body = trimmed.substring(PREFIX.length)
        val payload = try {
            decoder.decode(body)
        } catch (error: IllegalArgumentException) {
            throw PairingTokenException("令牌不是合法的 Base64URL 编码")
        }
        val info = try {
            decodePairingPayload(payload)
        } catch (error: KkwdProtocolException) {
            throw PairingTokenException("令牌内容无法解析：${error.message}")
        }
        if (info.version != VERSION) {
            throw PairingTokenException(
                "协议版本不匹配：令牌为 v${info.version}，客户端支持 v$VERSION",
            )
        }
        return info
    }
}
