// 本地设置与已配对服务器。
//
// 令牌本身等同于管理员口令，只保存在应用私有的 DataStore 中；
// 界面只展示主机地址，不展示完整令牌。
//
// 这里使用 Android 自带的 org.json，避免为一个很小的配置结构引入
// kotlinx.serialization 编译器插件。

package cn.harkerhand.kkwd.data

import android.content.Context
import cn.harkerhand.kkwd.SortKey
import cn.harkerhand.kkwd.protocol.SortOrder
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.kkwdDataStore by preferencesDataStore(name = "kkwd_settings")
private val SettingsKey = stringPreferencesKey("sealed_settings")

data class StoredServer(
    val token: String,
    val host: String,
    val port: Int,
    val addedAt: Long = System.currentTimeMillis(),
) {
    val label: String
        get() = "$host:$port"
}

data class AppSettings(
    val servers: List<StoredServer> = emptyList(),
    val selectedToken: String? = null,
    val autoRefresh: Boolean = true,
    val refreshIntervalMs: Long = 1000,
    /** 收藏的可执行文件名关键词，包含匹配并置顶。 */
    val favorites: List<String> = emptyList(),
    val sort: SortKey = SortKey.Smart,
    val order: SortOrder = SortOrder.Desc,
    val hideSystemProcesses: Boolean = true,
    val showExeSuffix: Boolean = false,
) {
    val selectedServer: StoredServer?
        get() = servers.firstOrNull { it.token == selectedToken }
}

/** 读写设置；所有写入都在 DataStore 的事务中完成。 */
class SettingsRepository(private val context: Context) {
    val settings: Flow<AppSettings> = context.kkwdDataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences())
            else throw error
        }
        .map { preferences -> preferences[SettingsKey]?.let(::decode) ?: AppSettings() }
        .flowOn(Dispatchers.IO)

    suspend fun discardUnsealedSettings() {
        context.kkwdDataStore.edit { it.remove(stringPreferencesKey("settings_json")) }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.kkwdDataStore.edit { preferences ->
            val current = preferences[SettingsKey]?.let(::decode) ?: AppSettings()
            preferences[SettingsKey] = SettingsCipher.seal(encode(transform(current)))
        }
    }

    private fun encode(settings: AppSettings): String {
        val servers = JSONArray()
        settings.servers.forEach { server ->
            servers.put(
                JSONObject()
                    .put("token", server.token)
                    .put("host", server.host)
                    .put("port", server.port)
                    .put("addedAt", server.addedAt),
            )
        }
        val favorites = JSONArray()
        settings.favorites.forEach(favorites::put)
        return JSONObject()
            .put("servers", servers)
            .put("selectedToken", settings.selectedToken ?: JSONObject.NULL)
            .put("autoRefresh", settings.autoRefresh)
            .put("refreshIntervalMs", settings.refreshIntervalMs)
            .put("favorites", favorites)
            .put("sort", settings.sort.name)
            .put("order", settings.order.name)
            .put("showSystemProcesses", !settings.hideSystemProcesses)
            .put("showExeSuffix", settings.showExeSuffix)
            .toString()
    }

    private fun decode(raw: String): AppSettings = runCatching {
        val root = JSONObject(SettingsCipher.open(raw))
        val rawServers = root.optJSONArray("servers") ?: JSONArray()
        val servers = buildList {
            for (index in 0 until rawServers.length()) {
                val item = rawServers.optJSONObject(index) ?: continue
                val token = item.optString("token").takeIf { it.isNotBlank() } ?: continue
                val host = item.optString("host").takeIf { it.isNotBlank() } ?: continue
                val port = item.optInt("port", 0)
                if (port !in 1..65535) continue
                add(
                    StoredServer(
                        token = token,
                        host = host,
                        port = port,
                        addedAt = item.optLong("addedAt", System.currentTimeMillis()),
                    ),
                )
            }
        }
        val selected = if (root.isNull("selectedToken")) {
            null
        } else {
            root.optString("selectedToken").takeIf { it.isNotBlank() }
        }
        val rawFavorites = root.optJSONArray("favorites") ?: JSONArray()
        val favorites = mutableListOf<String>()
        for (index in 0 until rawFavorites.length()) {
            val keyword = rawFavorites.optString(index).trim()
            if (
                keyword.isNotEmpty() &&
                favorites.none { it.equals(keyword, ignoreCase = true) }
            ) {
                favorites.add(keyword)
            }
        }

        AppSettings(
            servers = servers,
            selectedToken = selected,
            autoRefresh = root.optBoolean("autoRefresh", true),
            refreshIntervalMs = root.optLong("refreshIntervalMs", 1000)
                .coerceIn(500L, 10_000L),
            favorites = favorites,
            sort = SortKey.entries.find { it.name == root.optString("sort") } ?: SortKey.Smart,
            order = SortOrder.entries.find { it.name == root.optString("order") } ?: SortOrder.Desc,
            hideSystemProcesses = !root.optBoolean("showSystemProcesses", false),
            showExeSuffix = root.optBoolean("showExeSuffix", false),
        )
    }.getOrElse { AppSettings() }
}
