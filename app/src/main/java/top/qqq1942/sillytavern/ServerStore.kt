package top.qqq1942.sillytavern

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ServerProfile(
    val id: String,
    val name: String,
    val url: String
)

object ServerStore {
    private const val PREFS_NAME = "st_prefs"
    private const val KEY_LEGACY_URL = "server_url"
    private const val KEY_SERVERS_JSON = "servers_json"
    private const val KEY_ACTIVE_SERVER_ID = "active_server_id"
    private const val KEY_KEEP_ALIVE_ENABLED = "keep_alive_enabled"
    private const val KEY_FAB_HIDDEN = "fab_hidden"
    private const val KEY_FAB_X = "fab_x"
    private const val KEY_FAB_Y = "fab_y"

    private const val DEFAULT_ID = "default_server"
    private const val DEFAULT_NAME = "默认酒馆"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getServers(context: Context): MutableList<ServerProfile> {
        val p = prefs(context)
        val raw = p.getString(KEY_SERVERS_JSON, null)
        val list = mutableListOf<ServerProfile>()

        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.optString("id")
                    val name = obj.optString("name")
                    val url = obj.optString("url")
                    if (id.isNotBlank() && url.isNotBlank()) {
                        list.add(ServerProfile(id, name.ifBlank { url }, url))
                    }
                }
            }
        }

        if (list.isEmpty()) {
            // 兼容从 v1.0.0 升级保留已改过的地址
            val legacyUrl = p.getString(KEY_LEGACY_URL, null)
                ?.takeIf { it.isNotBlank() }
                ?: BuildConfig.DEFAULT_SERVER_URL
            val defaultProfile = ServerProfile(DEFAULT_ID, DEFAULT_NAME, legacyUrl)
            list.add(defaultProfile)
            if (legacyUrl != BuildConfig.DEFAULT_SERVER_URL) {
                list.add(
                    ServerProfile(
                        UUID.randomUUID().toString(),
                        "原始地址",
                        BuildConfig.DEFAULT_SERVER_URL
                    )
                )
            }
            saveServers(context, list)
            setActiveServerId(context, defaultProfile.id)
        }

        return list
    }

    fun saveServers(context: Context, servers: List<ServerProfile>) {
        val arr = JSONArray()
        for (s in servers) {
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("url", s.url)
            })
        }
        prefs(context).edit().putString(KEY_SERVERS_JSON, arr.toString()).apply()
    }

    fun getActiveServer(context: Context): ServerProfile {
        val servers = getServers(context)
        val activeId = prefs(context).getString(KEY_ACTIVE_SERVER_ID, null)
        return servers.firstOrNull { it.id == activeId } ?: servers.first().also {
            setActiveServerId(context, it.id)
        }
    }

    fun setActiveServerId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_ACTIVE_SERVER_ID, id).apply()
    }

    fun addOrUpdateServer(
        context: Context,
        id: String?,
        name: String,
        url: String,
        activate: Boolean = true
    ): ServerProfile {
        val servers = getServers(context)
        val normalizedUrl = normalizeUrl(url)
        val finalName = name.trim().ifBlank { normalizedUrl }

        val result = if (id != null) {
            val idx = servers.indexOfFirst { it.id == id }
            val updated = ServerProfile(id, finalName, normalizedUrl)
            if (idx >= 0) {
                servers[idx] = updated
            } else {
                servers.add(updated)
            }
            updated
        } else {
            val created = ServerProfile(UUID.randomUUID().toString(), finalName, normalizedUrl)
            servers.add(created)
            created
        }

        saveServers(context, servers)
        if (activate) {
            setActiveServerId(context, result.id)
        }
        return result
    }

    fun deleteServer(context: Context, id: String): ServerProfile {
        val servers = getServers(context)
        servers.removeAll { it.id == id }
        if (servers.isEmpty()) {
            servers.add(ServerProfile(DEFAULT_ID, DEFAULT_NAME, BuildConfig.DEFAULT_SERVER_URL))
        }
        saveServers(context, servers)
        val activeId = prefs(context).getString(KEY_ACTIVE_SERVER_ID, null)
        val current = servers.firstOrNull { it.id == activeId } ?: servers.first()
        setActiveServerId(context, current.id)
        return current
    }

    fun resetDefaultServer(context: Context): ServerProfile {
        val servers = getServers(context)
        val existing = servers.firstOrNull { it.url == BuildConfig.DEFAULT_SERVER_URL }
        val target = if (existing != null) {
            existing
        } else {
            val created = ServerProfile(DEFAULT_ID, DEFAULT_NAME, BuildConfig.DEFAULT_SERVER_URL)
            servers.add(0, created)
            saveServers(context, servers)
            created
        }
        setActiveServerId(context, target.id)
        return target
    }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun isKeepAliveEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEEP_ALIVE_ENABLED, true)

    fun setKeepAliveEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_ALIVE_ENABLED, enabled).apply()
    }

    fun isFabHidden(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FAB_HIDDEN, false)

    fun setFabHidden(context: Context, hidden: Boolean) {
        prefs(context).edit().putBoolean(KEY_FAB_HIDDEN, hidden).apply()
    }

    fun getFabPosition(context: Context): Pair<Float, Float>? {
        val p = prefs(context)
        if (!p.contains(KEY_FAB_X) || !p.contains(KEY_FAB_Y)) return null
        return Pair(p.getFloat(KEY_FAB_X, -1f), p.getFloat(KEY_FAB_Y, -1f))
    }

    fun saveFabPosition(context: Context, x: Float, y: Float) {
        prefs(context).edit()
            .putFloat(KEY_FAB_X, x)
            .putFloat(KEY_FAB_Y, y)
            .apply()
    }
}
