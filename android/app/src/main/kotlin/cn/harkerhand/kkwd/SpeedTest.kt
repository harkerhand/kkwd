package cn.harkerhand.kkwd

import android.system.Os
import android.system.OsConstants
import cn.harkerhand.kkwd.protocol.KkwdClient
import cn.harkerhand.kkwd.protocol.Request
import cn.harkerhand.kkwd.protocol.Response
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal enum class Direction { Download, Upload }

// 单独的控制连接管理两次单向测试，关闭连接即释放电脑端的临时监听。
internal suspend fun measureNetwork(
    token: String,
    ip: String,
    progress: (Direction, Double?) -> Unit,
) = withContext(Dispatchers.IO) {
    val family = if (':' in ip) OsConstants.AF_INET6 else OsConstants.AF_INET
    val address = Os.inet_pton(family, ip)
    require(address != null && !address.isLoopbackAddress && !address.isAnyLocalAddress &&
        !address.isMulticastAddress) { "网卡地址无效" }
    val systemDirs = listOf("/system/bin", "/system/xbin", "/system_ext/bin", "/product/bin", "/vendor/bin")
    val binary = (systemDirs + System.getenv("PATH").orEmpty().split(':'))
        .distinct().filter { it.startsWith('/') }
        .map { File(it, "iperf3") }.firstOrNull { it.isFile && it.canExecute() }
        ?: error("手机未提供可供应用执行的 iperf3")
    KkwdClient.connect(token, 4000, 6000).use { client ->
        for (direction in Direction.entries) {
            ensureActive()
            val port = when (val response = client.request(Request.SpeedTest(ip))) {
                is Response.SpeedTest -> response.port
                is Response.Error -> error(response.message)
                else -> error("电脑未返回测速端口")
            }
            ensureActive()
            withContext(Dispatchers.Main) { progress(direction, null) }
            val args = listOf(binary.path, "-c", ip, "-p", port.toString(), "-t", "5", "-J") +
                if (direction == Direction.Download) listOf("-R") else emptyList()
            val speed = runIperf(args)
            withContext(Dispatchers.Main) { progress(direction, speed) }
        }
    }
}

private suspend fun runIperf(args: List<String>): Double = coroutineScope {
    val process = try {
        ProcessBuilder(args).redirectErrorStream(true).start()
    } catch (_: IOException) {
        error("无法运行手机内置的 iperf3，请检查系统执行权限")
    }
    try {
        val output = async(Dispatchers.IO) {
            process.inputStream.bufferedReader().use { it.readText() }
        }
        val code = withTimeoutOrNull(14_000) {
            while (process.isAlive) delay(100)
            process.exitValue()
        } ?: error("测速超时，请检查网卡地址和电脑防火墙")
        val text = output.await()
        // 部分系统构建会在 JSON 前输出链接器警告。
        val result = runCatching { JSONObject(text.substring(text.indexOf('{'))) }.getOrNull()
        if (code != 0 || result == null || result.has("error")) {
            val detail = result?.optString("error")?.take(160).orEmpty()
            error(detail.ifBlank { "测速失败，请检查两端 iperf3 和网卡连通性" })
        }
        val rate = result.optJSONObject("end")?.optJSONObject("sum_received")?.optDouble("bits_per_second")
        check(rate != null && rate.isFinite() && rate >= 0) { "iperf3 未返回有效的接收速率" }
        rate / 1_000_000.0
    } finally {
        if (process.isAlive) process.destroyForcibly()
        process.inputStream.close()
    }
}
