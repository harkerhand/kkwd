package cn.harkerhand.kkwd

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import cn.harkerhand.kkwd.protocol.ProcessInfo
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 服务器和路径只参与生成文件名，不把令牌、用户名或路径写到缓存目录。 */
internal class ProcessIcons(cacheDir: File, private val connection: ConnectionManager) {
    private val directory = File(cacheDir, "process-icons")
    private class Entry(val image: Bitmap?, val expires: Long)
    private val memory = LruCache<String, Entry>(256)
    private val locks = Array(32) { Mutex() }
    private var writes = 0

    private fun key(server: String, process: ProcessInfo): String? {
        val path = process.exe?.takeIf { it.isNotBlank() } ?: return null
        return MessageDigest.getInstance("SHA-256")
            .digest((server + "\u0000" + path.lowercase()).toByteArray()).toHexString()
    }

    fun peek(server: String, process: ProcessInfo): Bitmap? =
        key(server, process)?.let { memory.get(it)?.image }

    suspend fun load(server: String, process: ProcessInfo, connected: Boolean): Bitmap? {
        val key = key(server, process) ?: return null
        // 同一路径的聚合行、子进程和详情并发出现时只下载一次。
        return locks[key.hashCode() and 31].withLock {
            val now = System.currentTimeMillis()
            val cached = memory.get(key)
            if (cached != null && cached.expires > now) return@withLock cached.image
            val file = File(directory, key)
            val local = withContext(Dispatchers.IO) {
                try {
                    if (file.length() !in 1L..32768L) null
                    else decode(file.readBytes())?.let { Entry(it, file.lastModified() + TTL) }
                } catch (_: IOException) { null }
            }
            if (local != null) memory.put(key, local)
            if (!connected || process.creationTime == 0L || (local != null && local.expires > now)) {
                return@withLock local?.image
            }
            val data = connection.icon(server, process.identity) ?: return@withLock local?.image
            val image = withContext(Dispatchers.IO) {
                decode(data)?.also { save(file, data) }
            }
            // 暂时缺失时继续用旧图标，避免重复请求无图标程序。
            val entry = Entry(image ?: local?.image, now + if (image == null) 600_000L else TTL)
            memory.put(key, entry)
            entry.image
        }
    }

    private fun decode(data: ByteArray): Bitmap? {
        if (data.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth != 64 || bounds.outHeight != 64 || bounds.outMimeType != "image/png") return null
        return BitmapFactory.decodeByteArray(data, 0, data.size)
    }

    @Synchronized
    private fun save(file: File, data: ByteArray) {
        try {
            directory.mkdirs()
            val temp = File.createTempFile("icon", ".tmp", directory)
            try {
                temp.writeBytes(data)
                temp.renameTo(file)
            } finally {
                temp.delete()
            }
            if (writes++ % 32 == 0) {
                directory.listFiles()?.sortedByDescending { it.lastModified() }?.drop(512)?.forEach { it.delete() }
            }
        } catch (_: IOException) {
            // 磁盘不可写时仍保留内存缓存。
        }
    }

    private companion object {
        const val TTL = 7 * 24 * 3600_000L
    }
}
