// kkwd 客户端连接包装。
//
// 加密、握手、分块与消息序列化都在 Rust 的 `shared` crate 中完成，
// 这里只负责把 postcard 请求交给 JNI，并解析返回的 postcard 响应。

package cn.harkerhand.kkwd.protocol

import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 一个已认证、可复用的 kkwd 加密连接。 */
class KkwdClient private constructor(initialHandle: Long) : Closeable {
    private val lock = ReentrantLock()
    private var handle: Long = initialHandle

    /** 发送请求并等待对应响应。同一连接上的请求会被串行化。 */
    fun request(request: Request): Response = lock.withLock {
        val current = handle
        if (current == 0L) {
            throw KkwdProtocolException("连接已关闭")
        }

        val responseBytes = try {
            NativeKkwdClient.request(current, encodeRequest(request))
        } catch (error: Throwable) {
            // 原生层已判定连接不可用，立即释放句柄。
            closeLocked()
            throw KkwdProtocolException(
                error.message ?: "请求失败",
                error,
            )
        }

        try {
            decodeResponse(responseBytes)
        } catch (error: Throwable) {
            closeLocked()
            throw KkwdProtocolException(
                "响应解析失败：${error.message ?: error.javaClass.simpleName}",
                error,
            )
        }
    }

    /** 发送 Ping，验证连接是否仍然可用。 */
    fun ping() {
        if (request(Request.Ping) !is Response.Pong) {
            throw KkwdProtocolException("服务端未返回 Pong")
        }
    }

    override fun close() {
        lock.withLock { closeLocked() }
    }

    private fun closeLocked() {
        val current = handle
        handle = 0L
        if (current != 0L) {
            NativeKkwdClient.close(current)
        }
    }

    companion object {
        /**
         * 使用配对令牌连接服务器。
         *
         * @param timeoutMs TCP 连接超时，实际会被原生层限制在 1–30 秒。
         */
        @JvmStatic
        @JvmOverloads
        fun connect(
            token: String,
            timeoutMs: Int = 5000,
            readTimeoutMs: Int = 30_000,
        ): KkwdClient {
            val handle = try {
                NativeKkwdClient.connect(token, timeoutMs, readTimeoutMs)
            } catch (error: Throwable) {
                throw KkwdProtocolException(
                    error.message ?: "无法连接服务器",
                    error,
                )
            }
            if (handle == 0L) {
                throw KkwdProtocolException("无法连接服务器")
            }
            return KkwdClient(handle)
        }

        @JvmStatic
        @JvmOverloads
        fun connect(
            pairing: PairingInfo,
            timeoutMs: Int = 5000,
            readTimeoutMs: Int = 30_000,
        ): KkwdClient = connect(PairingTokens.encode(pairing), timeoutMs, readTimeoutMs)
    }
}
