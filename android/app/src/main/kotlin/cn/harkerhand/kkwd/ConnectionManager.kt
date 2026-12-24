package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.KkwdClient
import cn.harkerhand.kkwd.protocol.ProcessId
import cn.harkerhand.kkwd.protocol.Request
import cn.harkerhand.kkwd.protocol.Response
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

internal enum class MonitorPage(val request: Request) {
    Processes(Request.Processes),
    Performance(Request.System),
}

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
        val queue = icons?.takeIf { server == token && page == MonitorPage.Processes } ?: return null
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
    private var page: MonitorPage? = null
    // 切页和刷新只通知一次，真正发送时再读取当前页，避免积压旧页的请求。
    private var refreshes: Channel<Unit>? = null
    private var auto = true
    private var interval = 1000L

    fun configure(enabled: Boolean, intervalMs: Long) {
        val changed = enabled != auto || interval != intervalMs
        auto = enabled
        interval = intervalMs
        if (changed && page != null && auto) refreshes?.trySend(Unit)
    }

    fun show(next: MonitorPage?) {
        if (page == next) return
        page = next
        update { it.copy(refreshing = false) }
        refreshes?.trySend(Unit)
    }

    fun refresh() {
        if (page != null && refreshes?.trySend(Unit)?.isSuccess == true) {
            update { it.copy(refreshing = true) }
        }
    }

    fun select(next: String?, force: Boolean = false) {
        if (next == token && !force) return
        val keep = next != null && next == token
        token = next
        job?.cancel()
        refreshes = null
        icons = null
        commands = null
        update { state ->
            state.copy(
                connection = if (next == null) ConnectionState.Disconnected else ConnectionState.Connecting,
                connectionError = null,
                serverInfo = state.serverInfo.takeIf { keep },
                samples = emptyList(),
                processSeq = null,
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
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun maintain(server: String) {
        var retry = 1000L
        while (currentCoroutineContext().isActive) {
            var opened: Session? = null
            val queue = Channel<Request>(8)
            val refresh = Channel<Unit>(Channel.CONFLATED)
            val iconQueue = Channel<IconTask>(64, onUndeliveredElement = { it.result.complete(null) })
            try {
                val client = withContext(Dispatchers.IO) {
                    connect(server).also { opened = it }
                }
                val info = (client.exchange(Request.ServerInfo) as Response.ServerInfo).info
                val ranking = SmartRanking(info.logicalCores)
                commands = queue
                icons = iconQueue
                refreshes = refresh
                update { it.copy(connection = ConnectionState.Connected, serverInfo = info, connectionError = null, samples = emptyList(), processSeq = null) }
                if (page != null) refresh.trySend(Unit)
                var lastPoll = System.nanoTime()
                while (currentCoroutineContext().isActive) {
                    val polling = page != null && auto
                    // 图标队列优先级最低，不能因连续滚动而推迟采样。
                    val elapsed = (System.nanoTime() - lastPoll) / 1_000_000
                    val request = select<Request?> {
                        queue.onReceive { it }
                        refresh.onReceive { page?.request }
                        onTimeout((if (polling) interval else 30000L) - elapsed) {
                            if (auto) page?.request ?: Request.Ping else Request.Ping
                        }
                        iconQueue.onReceive {
                            if (page == MonitorPage.Processes) client.fetchIcons(it, iconQueue)
                            else it.result.complete(null)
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
                        is Response.System -> {
                            val sample = response.system
                            update { state ->
                                val ready = state.copy(refreshing = false)
                                if ((state.samples.lastOrNull()?.seq ?: -1L) >= sample.seq) ready
                                else ready.copy(samples = (state.samples + sample).takeLast(60))
                            }
                        }
                        is Response.Processes -> {
                            if (page != MonitorPage.Processes) continue
                            val snapshot = response.processes
                            val (groups, ranks) = withContext(Dispatchers.Default) {
                                val grouped = groupProcesses(snapshot.processes)
                                grouped to ranking.update(snapshot.copy(processes = grouped.rows))
                            }
                            update { state ->
                                val ready = state.copy(processLoading = false, refreshing = false)
                                if ((state.processSeq ?: -1L) >= snapshot.seq) ready
                                else ready.copy(
                                    processSeq = snapshot.seq,
                                    smartRanks = ranks,
                                ).withSnapshot(snapshot.processes, groups)
                            }
                        }
                        is Response.Action -> {
                            message(response.result.message)
                            if (page == MonitorPage.Processes) refresh.trySend(Unit)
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
                if (refreshes === refresh) refreshes = null
                refresh.cancel()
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
