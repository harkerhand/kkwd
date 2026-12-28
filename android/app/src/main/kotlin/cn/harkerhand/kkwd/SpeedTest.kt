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
    val binary = iperfBinary()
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

private fun iperfBinary(): File {
    val systemDirs = listOf("/system/bin", "/system/xbin", "/system_ext/bin", "/product/bin", "/vendor/bin")
    return (systemDirs + System.getenv("PATH").orEmpty().split(':'))
        .distinct().filter { it.startsWith('/') }
        .map { File(it, "iperf3") }.firstOrNull { it.isFile && it.canExecute() }
        ?: error("手机未提供可供应用执行的 iperf3")
}

internal enum class CustomDirection(val label: String, val option: String?) {
    Download("下载", "-R"), Upload("上传", null), Both("双向", "--bidir")
}

private fun extraOptions(input: String): List<String> = buildList {
    val word = StringBuilder()
    var quote: Char? = null
    var escaped = false
    fun flush() {
        if (word.isEmpty()) return
        val arg = word.toString()
        val reserved = setOf("--client", "--server", "--daemon", "--port", "--parallel",
            "--time", "--reverse", "--bidir", "--logfile", "--pidfile", "--file", "--forceflush")
        require(arg.substringBefore('=') !in reserved &&
            !(arg.startsWith("-") && arg.getOrNull(1) in "tcspPRDIF".toList())) {
            "参数 $arg 与测速设置冲突或不支持"
        }
        add(arg)
        word.clear()
    }
    for (ch in input) {
        when {
            escaped -> { word.append(ch); escaped = false }
            ch == '\\' && quote != '\'' -> escaped = true
            ch == quote -> quote = null
            quote != null -> word.append(ch)
            ch == '"' || ch == '\'' -> quote = ch
            ch.isWhitespace() -> flush()
            else -> word.append(ch)
        }
    }
    require(!escaped && quote == null) { "额外参数的引号或转义不完整" }
    flush()
}

internal suspend fun customSpeedTest(
    ip: String, port: String, streams: String, direction: CustomDirection, seconds: Int, extra: String,
    printLine: (String) -> Unit,
) = withContext(Dispatchers.IO) {
    val family = if (':' in ip) OsConstants.AF_INET6 else OsConstants.AF_INET
    require(Os.inet_pton(family, ip) != null) { "请输入有效的 IPv4 或 IPv6 地址" }
    require((port.toIntOrNull() ?: 0) in 1..65535) { "端口范围为 1–65535" }
    require((streams.toIntOrNull() ?: 0) in 1..128) { "线程数范围为 1–128" }
    val args = listOf(iperfBinary().path, "-c", ip, "-p", port, "-P", streams, "-t", seconds.toString(), "--forceflush") +
        listOfNotNull(direction.option) + extraOptions(extra)
    suspend fun emit(line: String) = withContext(Dispatchers.Main) { printLine(line) }
    emit(args.joinToString(" ") { if (' ' in it) "\"$it\"" else it })
    val process = ProcessBuilder(args).redirectErrorStream(true).start()
    try {
        val output = async {
            process.inputStream.bufferedReader().use { reader ->
                while (isActive) emit(reader.readLine() ?: break)
            }
        }
        while (process.isAlive) delay(100)
        output.await()
        emit("退出码 ${process.exitValue()}")
    } finally {
        if (process.isAlive) process.destroyForcibly()
        process.inputStream.close()
    }
}

// 本连接独占远端监听，关闭连接即停止。用户输入的额外参数只传给手机进程。
internal suspend fun holdRemoteIperf(token: String, ip: String, ready: (Int) -> Unit) =
    withContext(Dispatchers.IO) {
        KkwdClient.connect(token, 4000, 6000).use { client ->
            ensureActive()
            when (val response = client.request(Request.ManualSpeedTest(ip))) {
                is Response.SpeedTest -> withContext(Dispatchers.Main) { ready(response.port) }
                is Response.Error -> error(response.message)
                else -> error("电脑未返回测速端口")
            }
            while (isActive) {
                delay(5000)
                when (val reply = client.request(Request.Ping)) {
                    Response.Pong -> Unit
                    is Response.Error -> error(reply.message)
                    else -> error("远程测速连接中断")
                }
            }
        }
    }

// 设置页不订阅性能刷新，打开测速页时单独读取一次网卡列表。
internal suspend fun speedTestAddresses(token: String) = withContext(Dispatchers.IO) {
    KkwdClient.connect(token, 4000, 6000).use { client ->
        val response = client.request(Request.System) as? Response.System
        response?.system?.system?.networks.orEmpty().mapNotNull { it.ip }
    }
}
