package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.KkwdClient
import cn.harkerhand.kkwd.protocol.ProcessId
import cn.harkerhand.kkwd.protocol.Request
import cn.harkerhand.kkwd.protocol.Response
import cn.harkerhand.kkwd.protocol.SystemResponse
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/** 状态和命令队列只在主线程访问。每次握手拥有独立队列，断线后绝不重放操作。 */
internal class ConnectionManager(
    private val scope: CoroutineScope,
    private val update: ((MainUiState) -> MainUiState) -> Unit,
    private val message: (String) -> Unit,
    private val connect: (String) -> Session = { token ->
        val client = KkwdClient.connect(token, 6000, 10000)
        object : Session {
            override fun request(command: Request) = client.request(command)
            override fun close() = client.close()
        }
    },
) {
    interface Session : Closeable {
        fun request(command: Request): Response
    }

    private data class IconTask(val id: ProcessId, val result: CompletableDeferred<ByteArray?>)
    private var icons: Channel<IconTask>? = null

    suspend fun icon(server: String, id: ProcessId): ByteArray? {
        val queue = icons?.takeIf { server == token } ?: return null
        val task = IconTask(id, CompletableDeferred())
        return try {
            if (queue.trySend(task).isSuccess) task.result.await() else null
        } finally {
            task.result.cancel()
        }
    }

    private suspend fun Session.fetchIcons(first: IconTask, queue: Channel<IconTask>) {
        val batch = mutableListOf<IconTask>()
        var next = first
        while (true) {
            if (next.result.isActive) batch.add(next)
            if (batch.size == 8) break
            next = queue.tryReceive().getOrNull() ?: break
        }
        if (batch.isEmpty()) return
        try {
            val reply = exchange(Request.Icons(batch.map { it.id })) as Response.Icons
            check(reply.images.size == batch.size)
            batch.forEachIndexed { i, task -> task.result.complete(reply.images[i]) }
        } finally {
            batch.forEach { it.result.complete(null) }
        }
    }

    private var job: Job? = null
    private var commands: Channel<Request>? = null
    private var token: String? = null
    private var visible = false
    private var auto = true
    private var interval = 1000L

    fun configure(enabled: Boolean, intervalMs: Long) {
        val changed = enabled != auto || interval != intervalMs
        auto = enabled
        interval = intervalMs
        if (changed && visible && auto) commands?.trySend(Request.Processes)
    }

    fun showProcesses(show: Boolean) {
        visible = show
        if (show) commands?.trySend(Request.Processes)
    }

    fun select(next: String?, force: Boolean = false) {
        if (next == token && !force) return
        val keep = next != null && next == token
        token = next
        job?.cancel()
        icons = null
        commands = null
        update { state ->
            state.copy(
                connection = if (next == null) ConnectionState.Disconnected else ConnectionState.Connecting,
                connectionError = null,
                serverInfo = state.serverInfo.takeIf { keep },
                samples = emptyList(),
                smartRanks = if (keep) state.smartRanks else emptyMap(),
                processLoading = next != null && !keep,
                refreshing = false,
            ).withSnapshot(if (keep) state.snapshot else emptyList())
        }
        job = next?.let { scope.launch { maintain(it) } }
    }

    fun submit(request: Request) {
        val queue = commands ?: return message("尚未连接服务器")
        if (!queue.trySend(request).isSuccess) return message("请求处理中，请稍后再试")
        if (request == Request.Processes) update { it.copy(refreshing = true) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun maintain(server: String) {
        var retry = 1000L
        while (currentCoroutineContext().isActive) {
            var opened: Session? = null
            val queue = Channel<Request>(8)
            val iconQueue = Channel<IconTask>(64, onUndeliveredElement = { it.result.complete(null) })
            try {
                val client = withContext(Dispatchers.IO) {
                    connect(server).also { opened = it }
                }
                val info = (client.exchange(Request.ServerInfo) as Response.ServerInfo).info
                val ranking = SmartRanking(info.logicalCores)
                commands = queue
                icons = iconQueue
                update { it.copy(connection = ConnectionState.Connected, serverInfo = info, connectionError = null, samples = emptyList()) }
                if (visible) queue.trySend(Request.Processes)
                var lastPoll = System.nanoTime()
                while (currentCoroutineContext().isActive) {
                    val polling = visible && auto
                    // 图标队列优先级最低，不能因连续滚动而推迟采样。
                    val elapsed = (System.nanoTime() - lastPoll) / 1_000_000
                    val request = select<Request?> {
                        queue.onReceive { it }
                        onTimeout((if (polling) interval else 30000L) - elapsed) {
                            if (visible && auto) Request.Processes else Request.Ping
                        }
                        iconQueue.onReceive {
                            client.fetchIcons(it, iconQueue)
                            null
                        }
                    } ?: continue
                    val response = try {
                        client.exchange(request)
                    } catch (error: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (request is Request.Kill || request is Request.Stop) {
                            message("连接中断，操作结果未知，请刷新确认")
                        }
                        throw error
                    }
                    lastPoll = System.nanoTime()
                    when (response) {
                        is Response.Processes -> {
                            val page = response.processes
                            val (groups, ranks) = withContext(Dispatchers.Default) {
                                val grouped = groupProcesses(page.processes)
                                grouped to ranking.update(page.copy(processes = grouped.rows))
                            }
                            val sample = SystemResponse(page.seq, page.timestampMs, page.system)
                            update { state ->
                                val ready = state.copy(processLoading = false, refreshing = false)
                                if ((state.samples.lastOrNull()?.seq ?: -1L) >= page.seq) ready
                                else ready.copy(
                                    samples = (state.samples + sample).takeLast(60),
                                    smartRanks = ranks,
                                ).withSnapshot(page.processes, groups)
                            }
                        }
                        is Response.Action -> {
                            message(response.result.message)
                            queue.trySend(Request.Processes)
                        }
                        Response.Pong -> Unit
                        else -> error("服务端响应异常")
                    }
                    retry = 1000L
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                update {
                    it.copy(connection = ConnectionState.Disconnected, connectionError = error.message,
                        refreshing = false, processLoading = false)
                }
            } finally {
                if (commands === queue) commands = null
                if (icons === iconQueue) icons = null
                iconQueue.cancel()
                queue.cancel()
                withContext(NonCancellable + Dispatchers.IO) { runCatching { opened?.close() } }
            }
            delay(retry)
            retry = (retry * 2).coerceAtMost(10000L)
        }
    }

    private suspend fun Session.exchange(command: Request): Response = withContext(Dispatchers.IO) {
        val response = request(command)
        if (response is Response.Error) error(response.message)
        response
    }
}
