// Rust 协议核心（libkkwd_core.so）的 JNI 绑定。
//
// Android 上从 APK 的 lib/<abi>/ 加载；JVM 测试可以通过系统属性
// `kkwd.nativeLib` 指向本地 cargo 构建出的动态库。

package cn.harkerhand.kkwd.protocol

internal class NativeKkwdClient private constructor() {
    companion object {
        @Volatile
        private var loaded = false

        @Synchronized
        private fun ensureLoaded() {
            if (loaded) return
            val explicitPath = System.getProperty("kkwd.nativeLib")
            if (explicitPath.isNullOrBlank()) {
                System.loadLibrary("kkwd_core")
            } else {
                System.load(explicitPath)
            }
            loaded = true
        }

        fun connect(token: String, timeoutMs: Int, readTimeoutMs: Int): Long {
            ensureLoaded()
            return nativeConnect(token, timeoutMs, readTimeoutMs)
        }

        fun request(handle: Long, request: ByteArray): ByteArray {
            ensureLoaded()
            return nativeRequest(handle, request)
        }

        fun close(handle: Long) {
            if (!loaded || handle == 0L) return
            nativeClose(handle)
        }

        @JvmStatic
        private external fun nativeConnect(token: String, timeoutMs: Int, readTimeoutMs: Int): Long

        @JvmStatic
        private external fun nativeRequest(handle: Long, request: ByteArray): ByteArray

        @JvmStatic
        private external fun nativeClose(handle: Long)
    }
}
