// 主界面状态与连接管理。
//
// 所有网络请求都在 IO 线程执行；界面只订阅 StateFlow。
// 同一个 KkwdClient 上的请求由协议层串行化，轮询和手动操作可以安全共用。

package cn.harkerhand.kkwd

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.harkerhand.kkwd.data.AppSettings
import cn.harkerhand.kkwd.data.SettingsRepository
import cn.harkerhand.kkwd.data.StoredServer
import cn.harkerhand.kkwd.data.ThemeMode
import cn.harkerhand.kkwd.protocol.BatchRequest
import cn.harkerhand.kkwd.protocol.KillAction
import cn.harkerhand.kkwd.protocol.KkwdClient
import cn.harkerhand.kkwd.protocol.KkwdProtocolException
import cn.harkerhand.kkwd.protocol.PairingTokens
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.ProcessQuery
import cn.harkerhand.kkwd.protocol.Request
import cn.harkerhand.kkwd.protocol.Response
import cn.harkerhand.kkwd.protocol.ServerInfo
import cn.harkerhand.kkwd.protocol.SortKey
import cn.harkerhand.kkwd.protocol.SortOrder
import cn.harkerhand.kkwd.protocol.SystemResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val PAGE_SIZE = 50

enum class ConnectionState {
    Disconnected,
    Connecting,
    Connected,
}

data class ProcessFilter(
    val search: String = "",
    val sort: SortKey = SortKey.Cpu,
    val order: SortOrder = SortOrder.Desc,
)

data class MainUiState(
    val loadingSettings: Boolean = true,
    val settings: AppSettings = AppSettings(),
    val connection: ConnectionState = ConnectionState.Disconnected,
    val connectionError: String? = null,
    val serverInfo: ServerInfo? = null,
    val system: SystemResponse? = null,
    val processes: List<ProcessInfo> = emptyList(),
    val processTotal: Int = 0,
    val processFilter: ProcessFilter = ProcessFilter(),
    val processLoading: Boolean = false,
    val loadingMore: Boolean = false,
    val refreshing: Boolean = false,
    val selectedPids: Set<Long> = emptySet(),
    val selectionMode: Boolean = false,
    val lastUpdatedMs: Long? = null,
    val showScanner: Boolean = false,
) {
    val currentServer: StoredServer?
        get() = settings.selectedServer ?: settings.servers.firstOrNull()

    val hasMore: Boolean
        get() = processes.size < processTotal
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = SettingsRepository(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState = _uiState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages = _messages.asSharedFlow()

    @Volatile
    private var settings = AppSettings()

    @Volatile
    private var client: KkwdClient? = null

    private var pollJob: Job? = null

    @Volatile
    private var activeServerToken: String? = null

    @Volatile
    private var appActive = false

    @Volatile
    private var processScreenVisible = false

    private var searchJob: Job? = null
    private val processMutex = Mutex()

    init {
        viewModelScope.launch {
            repository.settings.collect { newSettings ->
                val previous = settings
                settings = newSettings
                _uiState.update { it.copy(loadingSettings = false, settings = newSettings) }

                if (!appActive) return@collect
                val server = newSettings.selectedServer ?: newSettings.servers.firstOrNull()
                if (server == null) {
                    stopConnection()
                    return@collect
                }

                val selectionChanged = server.token != activeServerToken
                val autoRefreshChanged = newSettings.autoRefresh != previous.autoRefresh
                if (selectionChanged || autoRefreshChanged || pollJob?.isActive != true) {
                    restartPolling(server)
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // 生命周期与连接
    // -----------------------------------------------------------------------

    /** 应用进入前台时开始轮询，退到后台时主动断开，避免无意义耗电。 */
    fun setActive(active: Boolean) {
        if (appActive == active) return
        appActive = active
        if (!active) {
            stopConnection()
            return
        }
        val server = settings.selectedServer ?: settings.servers.firstOrNull()
        if (server != null) restartPolling(server)
    }

    fun reconnect() {
        val server = settings.selectedServer ?: settings.servers.firstOrNull() ?: return
        restartPolling(server)
    }

    private fun restartPolling(server: StoredServer) {
        if (!appActive) return
        activeServerToken = server.token
        pollJob?.cancel()
        pollJob = null

        val previous = client
        client = null
        if (previous != null) {
            viewModelScope.launch(Dispatchers.IO) { runCatching { previous.close() } }
        }

        _uiState.update {
            it.copy(
                connection = ConnectionState.Connecting,
                connectionError = null,
                serverInfo = null,
                system = null,
                processes = emptyList(),
                processTotal = 0,
                processLoading = false,
                loadingMore = false,
                selectedPids = emptySet(),
                selectionMode = false,
                lastUpdatedMs = null,
            )
        }

        pollJob = viewModelScope.launch(Dispatchers.IO) { pollingLoop(server) }
    }

    private fun stopConnection() {
        activeServerToken = null
        pollJob?.cancel()
        pollJob = null

        val previous = client
        client = null
        if (previous != null) {
            viewModelScope.launch(Dispatchers.IO) { runCatching { previous.close() } }
        }

        _uiState.update {
            it.copy(
                connection = ConnectionState.Disconnected,
                connectionError = null,
                serverInfo = null,
                system = null,
                processes = emptyList(),
                processTotal = 0,
                processLoading = false,
                loadingMore = false,
                refreshing = false,
                selectedPids = emptySet(),
                selectionMode = false,
                lastUpdatedMs = null,
            )
        }
    }

    private suspend fun pollingLoop(server: StoredServer) {
        var backoffMs = 1_000L

        while (currentCoroutineContext().isActive) {
            var local: KkwdClient? = null
            try {
                _uiState.update {
                    it.copy(connection = ConnectionState.Connecting, connectionError = null)
                }

                local = KkwdClient.connect(server.token, timeoutMs = 6_000)
                if (!currentCoroutineContext().isActive) {
                    local.close()
                    return
                }
                client = local

                val info = fetchServerInfo(local)
                _uiState.update {
                    it.copy(
                        connection = ConnectionState.Connected,
                        connectionError = null,
                        serverInfo = info,
                    )
                }
                backoffMs = 1_000L

                fetchSystem(local)
                if (processScreenVisible) {
                    fetchProcesses(local, append = false, reset = true, showLoading = true)
                }

                while (currentCoroutineContext().isActive) {
                    delay(settings.refreshIntervalMs.coerceIn(500L, 10_000L))
                    // 手动请求失败时会把 client 置空；即使关闭了自动刷新，
                    // 也要在下一个 tick 退出内层循环并由外层重新连接。
                    if (client !== local) return
                    if (!settings.autoRefresh) continue

                    fetchSystem(local)
                    if (processScreenVisible) {
                        fetchProcesses(local, append = false, reset = false, showLoading = false)
                    }
                }
            } catch (cancel: CancellationException) {
                runCatching { local?.close() }
                throw cancel
            } catch (error: Exception) {
                if (client === local) client = null
                _uiState.update {
                    it.copy(
                        connection = ConnectionState.Disconnected,
                        connectionError = error.message ?: "连接失败",
                        processLoading = false,
                        loadingMore = false,
                    )
                }
                runCatching { local?.close() }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(10_000L)
            }
        }
    }

    private fun fetchServerInfo(connection: KkwdClient): ServerInfo =
        when (val response = connection.request(Request.ServerInfo)) {
            is Response.ServerInfo -> response.info
            is Response.Error -> throw KkwdProtocolException("服务端错误：${response.message}")
            else -> throw KkwdProtocolException("服务端返回了意外的响应")
        }

    private fun fetchSystem(connection: KkwdClient) {
        when (val response = connection.request(Request.System)) {
            is Response.System -> _uiState.update {
                it.copy(system = response.system, lastUpdatedMs = System.currentTimeMillis())
            }

            is Response.Error -> throw KkwdProtocolException("服务端错误：${response.message}")
            else -> throw KkwdProtocolException("服务端返回了意外的响应")
        }
    }

    private suspend fun fetchProcesses(
        connection: KkwdClient,
        append: Boolean,
        reset: Boolean,
        showLoading: Boolean,
    ) = processMutex.withLock {
        val snapshot = _uiState.value
        val filter = snapshot.processFilter
        val offset = if (append) snapshot.processes.size else 0
        val limit = when {
            append -> PAGE_SIZE
            reset -> PAGE_SIZE
            else -> maxOf(PAGE_SIZE, snapshot.processes.size)
        }

        if (append) {
            _uiState.update { it.copy(loadingMore = true) }
        } else if (showLoading) {
            _uiState.update { it.copy(processLoading = true) }
        }

        try {
            val query = ProcessQuery(
                q = filter.search.trim().ifBlank { null },
                sort = filter.sort,
                order = filter.order,
                limit = limit,
                offset = offset,
            )
            when (val response = connection.request(Request.Processes(query))) {
                is Response.Processes -> {
                    val page = response.processes
                    _uiState.update { state ->
                        val merged = if (append) {
                            (state.processes + page.processes).distinctBy { it.pid }
                        } else {
                            page.processes
                        }
                        state.copy(
                            processes = merged,
                            processTotal = page.total,
                            processLoading = false,
                            loadingMore = false,
                            lastUpdatedMs = System.currentTimeMillis(),
                        )
                    }
                }

                is Response.Error -> throw KkwdProtocolException("服务端错误：${response.message}")
                else -> throw KkwdProtocolException("服务端返回了意外的响应")
            }
        } catch (error: Exception) {
            _uiState.update { it.copy(processLoading = false, loadingMore = false) }
            throw error
        }
    }

    // -----------------------------------------------------------------------
    // 服务器管理
    // -----------------------------------------------------------------------

    fun addServer(token: String) {
        val trimmed = token.trim()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pairing = PairingTokens.decode(trimmed)
                val stored = StoredServer(
                    token = trimmed,
                    host = pairing.host,
                    port = pairing.port,
                )
                repository.update { current ->
                    val others = current.servers.filterNot { it.token == stored.token }
                    current.copy(
                        servers = others + stored,
                        selectedToken = stored.token,
                    )
                }
                emitMessage("已添加 ${stored.label}")
            } catch (error: Exception) {
                emitMessage(error.message ?: "配对令牌无效")
            }
        }
    }

    fun selectServer(token: String) {
        if (token == settings.selectedToken) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { it.copy(selectedToken = token) }
        }
    }

    fun removeServer(server: StoredServer) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { current ->
                val remaining = current.servers.filterNot { it.token == server.token }
                val selected = if (current.selectedToken == server.token) {
                    remaining.firstOrNull()?.token
                } else {
                    current.selectedToken
                }
                current.copy(servers = remaining, selectedToken = selected)
            }
        }
    }

    fun setAutoRefresh(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { it.copy(autoRefresh = enabled) }
        }
    }

    fun setRefreshInterval(intervalMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { it.copy(refreshIntervalMs = intervalMs.coerceIn(500L, 10_000L)) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { it.copy(themeMode = mode) }
        }
    }

    /** 修改已保存服务器的地址，保留原有密钥并重新编码令牌。 */
    fun updateServerAddress(server: StoredServer, host: String, port: Int) {
        val normalizedHost = host.trim().let {
            if (it.startsWith("[") && it.endsWith("]")) it.substring(1, it.length - 1) else it
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val newToken = PairingTokens.rehost(server.token, normalizedHost, port)
                repository.update { current ->
                    val wasSelected = current.selectedToken == server.token
                    val remaining = current.servers.filterNot {
                        it.token == server.token || it.token == newToken
                    }
                    current.copy(
                        servers = remaining + StoredServer(
                            token = newToken,
                            host = normalizedHost,
                            port = port,
                            addedAt = server.addedAt,
                        ),
                        selectedToken = if (wasSelected) newToken else current.selectedToken,
                    )
                }
                emitMessage("地址已更新，正在重新连接…")
            } catch (error: Exception) {
                emitMessage(error.message ?: "无法修改服务器地址")
            }
        }
    }

    fun openScanner() {
        _uiState.update { it.copy(showScanner = true) }
    }

    fun closeScanner() {
        _uiState.update { it.copy(showScanner = false) }
    }

    // -----------------------------------------------------------------------
    // 数据刷新
    // -----------------------------------------------------------------------

    fun refreshNow() {
        val current = client
        if (current == null) {
            emitMessage("正在连接服务器…")
            return
        }
        if (_uiState.value.refreshing) return

        // PullToRefresh 要求 onRefresh 中同步把 isRefreshing 置为 true。
        _uiState.update { it.copy(refreshing = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                fetchSystem(current)
                if (processScreenVisible) {
                    fetchProcesses(current, append = false, reset = true, showLoading = false)
                }
            } catch (error: Exception) {
                emitMessage(error.message ?: "刷新失败")
                invalidateConnection(current, error)
            } finally {
                _uiState.update { it.copy(refreshing = false) }
            }
        }
    }

    fun onProcessScreenVisible(visible: Boolean) {
        processScreenVisible = visible
        if (!visible) return
        val current = client ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                fetchProcesses(current, append = false, reset = true, showLoading = true)
            }.onFailure { error ->
                emitMessage(error.message ?: "加载进程失败")
                invalidateConnection(current, error)
            }
        }
    }

    fun updateSearch(text: String) {
        _uiState.update { it.copy(processFilter = it.processFilter.copy(search = text)) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(300)
            refreshProcessList(reset = true)
        }
    }

    fun setSort(sort: SortKey) {
        val filter = _uiState.value.processFilter
        val next = if (filter.sort == sort) {
            filter.copy(order = filter.order.opposite())
        } else {
            val defaultOrder = when (sort) {
                SortKey.Name, SortKey.Pid -> SortOrder.Asc
                else -> SortOrder.Desc
            }
            filter.copy(sort = sort, order = defaultOrder)
        }
        _uiState.update { it.copy(processFilter = next) }
        viewModelScope.launch(Dispatchers.IO) { refreshProcessList(reset = true) }
    }

    fun toggleOrder() {
        _uiState.update {
            it.copy(processFilter = it.processFilter.copy(order = it.processFilter.order.opposite()))
        }
        viewModelScope.launch(Dispatchers.IO) { refreshProcessList(reset = true) }
    }

    fun loadMore() {
        val state = _uiState.value
        val current = client ?: return
        if (state.processLoading || state.loadingMore || !state.hasMore) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                fetchProcesses(current, append = true, reset = false, showLoading = false)
            }.onFailure { error ->
                emitMessage(error.message ?: "加载更多失败")
                invalidateConnection(current, error)
            }
        }
    }

    private suspend fun refreshProcessList(reset: Boolean) {
        val current = client ?: return
        runCatching {
            fetchProcesses(current, append = false, reset = reset, showLoading = true)
        }.onFailure { error ->
            emitMessage(error.message ?: "刷新进程失败")
            invalidateConnection(current, error)
        }
    }

    // -----------------------------------------------------------------------
    // 选择与进程操作
    // -----------------------------------------------------------------------

    fun beginSelectionMode() {
        _uiState.update { it.copy(selectionMode = true) }
    }

    fun toggleSelection(pid: Long) {
        _uiState.update { state ->
            val selected = state.selectedPids
            val next = if (pid in selected) selected - pid else selected + pid
            state.copy(selectedPids = next, selectionMode = true)
        }
    }

    fun selectAllLoaded() {
        _uiState.update {
            it.copy(
                selectedPids = it.processes.map(ProcessInfo::pid).toSet(),
                selectionMode = true,
            )
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPids = emptySet(), selectionMode = false) }
    }

    fun stopProcess(pid: Long) = requestAction(Request.Stop(pid))

    fun killProcess(pid: Long) = requestAction(Request.Kill(pid))

    fun batchAction(action: KillAction, pids: List<Long>) {
        if (pids.isEmpty()) return
        val current = client
        if (current == null) {
            emitMessage("尚未连接服务器")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (val response = current.request(Request.Batch(BatchRequest(action, pids)))) {
                    is Response.Batch -> {
                        val results = response.response.results
                        val succeeded = results.count { it.success }
                        emitMessage("批量操作完成：成功 $succeeded / ${results.size} 个")
                    }

                    is Response.Error -> emitMessage("服务端错误：${response.message}")
                    else -> emitMessage("服务端返回了意外的响应")
                }
                clearSelection()
                refreshAfterAction(current)
            } catch (error: Exception) {
                emitMessage(error.message ?: "批量操作失败")
                invalidateConnection(current, error)
            }
        }
    }

    private fun requestAction(request: Request) {
        val current = client
        if (current == null) {
            emitMessage("尚未连接服务器")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (val response = current.request(request)) {
                    is Response.Action -> emitMessage(response.result.message)
                    is Response.Error -> emitMessage("服务端错误：${response.message}")
                    else -> emitMessage("服务端返回了意外的响应")
                }
                refreshAfterAction(current)
            } catch (error: Exception) {
                emitMessage(error.message ?: "操作失败")
                invalidateConnection(current, error)
            }
        }
    }

    private suspend fun refreshAfterAction(current: KkwdClient) {
        runCatching { fetchSystem(current) }
        if (processScreenVisible) {
            runCatching {
                fetchProcesses(current, append = false, reset = false, showLoading = false)
            }
        }
    }

    /**
     * 请求异常时丢弃当前连接。轮询协程会在下一个 tick 发现 client 已变化，
     * 退出内层循环并由外层重新握手；即使自动刷新关闭也能恢复。
     */
    private fun invalidateConnection(connection: KkwdClient, error: Throwable) {
        if (client !== connection) return
        client = null
        viewModelScope.launch(Dispatchers.IO) { runCatching { connection.close() } }
        _uiState.update {
            it.copy(
                connection = ConnectionState.Disconnected,
                connectionError = error.message ?: "连接已断开",
                processLoading = false,
                loadingMore = false,
            )
        }
    }

    private fun emitMessage(text: String) {
        _messages.tryEmit(text)
    }
}

private fun SortOrder.opposite(): SortOrder = when (this) {
    SortOrder.Asc -> SortOrder.Desc
    SortOrder.Desc -> SortOrder.Asc
}
