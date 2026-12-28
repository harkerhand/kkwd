package cn.harkerhand.kkwd

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.harkerhand.kkwd.data.AppSettings
import cn.harkerhand.kkwd.data.SettingsRepository
import cn.harkerhand.kkwd.data.StoredServer
import cn.harkerhand.kkwd.protocol.PairingCandidate
import cn.harkerhand.kkwd.protocol.PairingTokens
import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.protocol.ProcessId
import cn.harkerhand.kkwd.protocol.Request
import cn.harkerhand.kkwd.protocol.ServerInfo
import cn.harkerhand.kkwd.protocol.SystemResponse
import cn.harkerhand.kkwd.protocol.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ConnectionState {
    Disconnected,
    Connecting,
    Connected,
}

sealed interface PairingMode {
    data object Scan : PairingMode
    data object Text : PairingMode
    data class Choosing(val candidates: List<PairingCandidate>) : PairingMode
}

enum class SortKey { Smart, Cpu, Memory, Name, Pid, RunTime }

data class ProcessFilter(
    val search: String = "",
    val sort: SortKey = SortKey.Smart,
    val order: SortOrder = SortOrder.Desc,
)

data class MainUiState(
    val loadingSettings: Boolean = true,
    val settings: AppSettings = AppSettings(),
    val connection: ConnectionState = ConnectionState.Disconnected,
    val connectionError: String? = null,
    val serverInfo: ServerInfo? = null,
    val processSeq: Long? = null,
    val samples: List<SystemResponse> = emptyList(),
    val processes: List<ProcessInfo> = emptyList(),
    val smartRanks: Map<ProcessId, Int> = emptyMap(),
    val rankingPaused: Boolean = false,
    val groups: ProcessGroups = ProcessGroups(),
    val snapshot: List<ProcessInfo> = emptyList(),
    val processFilter: ProcessFilter = ProcessFilter(),
    val processLoading: Boolean = false,
    val refreshing: Boolean = false,
    /** 全量重置列表时递增，界面据此回到顶部。 */
    val processListResetToken: Long = 0,
    val pairing: PairingMode? = null,
) {
    val currentServer: StoredServer?
        get() = settings.selectedServer ?: settings.servers.firstOrNull()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = SettingsRepository(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState = _uiState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages = _messages.asSharedFlow()

    private val connection = ConnectionManager(viewModelScope, { _uiState.update(it) }, ::emitMessage)
    internal val processIcons = ProcessIcons(application.cacheDir, connection)
    private var active = false
    private val settings get() = _uiState.value.settings

    init {
        viewModelScope.launch {
            try {
                repository.discardUnsealedSettings()
            } catch (error: java.io.IOException) {
                emitMessage("无法清理本地设置，请检查存储空间")
            }
            repository.settings.collect { next ->
                _uiState.update { state ->
                    val initial = if (state.loadingSettings) {
                        state.processFilter.copy(sort = next.sort, order = next.order)
                    } else state.processFilter
                    state.copy(loadingSettings = false, settings = next, processFilter = initial).withSnapshot()
                }
                connection.configure(next.autoRefresh, next.refreshIntervalMs)
                if (active) connection.select(_uiState.value.currentServer?.token)
            }
        }
    }

    fun setActive(active: Boolean) {
        this.active = active
        connection.select(if (active) _uiState.value.currentServer?.token else null)
    }

    fun reconnect() {
        if (active) connection.select(_uiState.value.currentServer?.token, force = true)
    }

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

    fun setRefreshInterval(intervalMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update {
                it.copy(autoRefresh = intervalMs > 0, refreshIntervalMs = intervalMs.takeIf { ms -> ms > 0 } ?: it.refreshIntervalMs)
            }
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

    fun openScanner() = _uiState.update { it.copy(pairing = PairingMode.Scan) }
    fun openTextPairing() = _uiState.update { it.copy(pairing = PairingMode.Text) }
    fun chooseAddress(candidates: List<PairingCandidate>) =
        _uiState.update { it.copy(pairing = PairingMode.Choosing(candidates)) }
    fun closePairing() = _uiState.update { it.copy(pairing = null) }

    fun refreshNow() {
        if (_uiState.value.connection != ConnectionState.Connected) reconnect()
        else if (!_uiState.value.refreshing) connection.refresh()
    }

    internal fun monitor(page: MonitorPage?) = connection.show(page)

    private fun filter(next: ProcessFilter) = _uiState.update {
        it.copy(processFilter = next, processListResetToken = it.processListResetToken + 1).withSnapshot()
    }

    fun setHideSystemProcesses(hide: Boolean) {
        viewModelScope.launch {
            repository.update { it.copy(hideSystemProcesses = hide) }
        }
    }

    fun setShowExeSuffix(show: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { it.copy(showExeSuffix = show) }
        }
    }

    fun pauseRanking(paused: Boolean) = _uiState.update {
        if (it.rankingPaused == paused) it
        else if (paused) it.copy(rankingPaused = true)
        else it.copy(rankingPaused = false).withSnapshot()
    }

    private fun applySort(next: ProcessFilter) {
        filter(next)
        viewModelScope.launch {
            repository.update { it.copy(sort = next.sort, order = next.order) }
        }
    }

    fun setSort(sort: SortKey) {
        if (sort == SortKey.Smart && _uiState.value.processFilter.sort == sort) return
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
        applySort(next)
    }

    fun toggleOrder() {
        val current = _uiState.value.processFilter
        applySort(current.copy(order = current.order.opposite()))
    }

    private fun editFavorites(change: (List<String>) -> List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update { it.copy(favorites = change(it.favorites)) }
        }
    }

    fun toggleFavorite(process: ProcessInfo) {
        val name = executableFileName(process).trim()
        if (name.isEmpty()) return
        editFavorites { current ->
            if (process.matchesFavorite(current)) current.filterNot { name.contains(it, true) }
            else current + name
        }
    }

    fun addFavorite(keyword: String) {
        val name = keyword.trim()
        if (name.isNotEmpty()) editFavorites { current ->
            if (current.any { it.equals(name, true) }) current else current + name
        }
    }

    fun removeFavorite(keyword: String) = editFavorites { current ->
        current.filterNot { it.equals(keyword, true) }
    }

    fun stopProcess(process: ProcessInfo) = act(process, Request.Stop(process.identity))
    fun killProcess(process: ProcessInfo) = act(process, Request.Kill(process.identity))

    private fun act(process: ProcessInfo, request: Request) {
        if (process.creationTime == 0L || _uiState.value.snapshot.none { it.identity == process.identity }) {
            emitMessage("进程已变化，请刷新列表")
            return
        }
        connection.submit(request)
    }

    private fun emitMessage(text: String) {
        _messages.tryEmit(text)
    }
}

private fun SortOrder.opposite(): SortOrder = when (this) {
    SortOrder.Asc -> SortOrder.Desc
    SortOrder.Desc -> SortOrder.Asc
}
