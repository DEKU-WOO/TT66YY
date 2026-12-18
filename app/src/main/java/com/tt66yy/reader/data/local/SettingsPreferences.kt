package com.tt66yy.reader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tt66yy.reader.data.update.UpdateConfig
import com.tt66yy.reader.data.update.UpdateMirrorOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "tt66yy_settings_prefs",
)

@Serializable
data class PersistedCookie(
    val name: String,
    val value: String,
    val path: String = "/",
    val expiresAt: Long = Long.MAX_VALUE,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
)

data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val folder: String = DEFAULT_FOLDER,
) {
    val isConfigured: Boolean
        get() = url.isNotBlank() && username.isNotBlank() && password.isNotBlank()

    companion object {
        const val DEFAULT_FOLDER = "/TT66YY"
    }
}

data class CachePolicyConfig(
    val retentionDays: Int = DEFAULT_RETENTION_DAYS,
    val imageCacheMaxMb: Int = DEFAULT_IMAGE_CACHE_MAX_MB,
) {
    val imageCacheMaxBytes: Long
        get() = imageCacheMaxMb.toLong() * 1024L * 1024L

    companion object {
        const val DEFAULT_RETENTION_DAYS = 30
        const val DEFAULT_IMAGE_CACHE_MAX_MB = 1024
        val RETENTION_DAY_OPTIONS = listOf(7, 30, 90)
        val IMAGE_CACHE_MB_OPTIONS = listOf(500, 1024, 2048)
    }
}

data class AuthSessionState(
    val username: String = "",
    val isLoggedIn: Boolean = false,
    val activeCookieNames: List<String> = emptyList(),
)

/**
 * 统一持久化配置存储：草榴登录态 Cookie、飞牛 WebDAV 配置、1GB 留新清旧缓存策略。
 */
class SettingsPreferences(
    private val context: Context,
    private val json: Json,
) {
    private object Keys {
        val AUTH_COOKIES_JSON = stringPreferencesKey("auth_cookies_json")
        val AUTH_USERNAME = stringPreferencesKey("auth_username")
        val WEBDAV_URL = stringPreferencesKey("webdav_url")
        val WEBDAV_USERNAME = stringPreferencesKey("webdav_username")
        val WEBDAV_PASSWORD = stringPreferencesKey("webdav_password")
        val WEBDAV_FOLDER = stringPreferencesKey("webdav_folder")
        val CACHE_RETENTION_DAYS = intPreferencesKey("cache_retention_days")
        val IMAGE_CACHE_MAX_MB = intPreferencesKey("image_cache_max_mb")
        val UPDATE_AUTO_CHECK = booleanPreferencesKey("update_auto_check")
        val UPDATE_USE_MIRROR = booleanPreferencesKey("update_use_mirror")
        val UPDATE_SELECTED_MIRROR_ID = stringPreferencesKey("update_selected_mirror_id")
        val UPDATE_CUSTOM_MIRROR_PREFIX = stringPreferencesKey("update_custom_mirror_prefix")
    }

    val webDavConfigFlow: Flow<WebDavConfig> = context.settingsDataStore.data.map { prefs ->
        WebDavConfig(
            url = prefs[Keys.WEBDAV_URL].orEmpty(),
            username = prefs[Keys.WEBDAV_USERNAME].orEmpty(),
            password = prefs[Keys.WEBDAV_PASSWORD].orEmpty(),
            folder = prefs[Keys.WEBDAV_FOLDER]?.ifBlank { WebDavConfig.DEFAULT_FOLDER }
                ?: WebDavConfig.DEFAULT_FOLDER,
        )
    }

    val cachePolicyFlow: Flow<CachePolicyConfig> = context.settingsDataStore.data.map { prefs ->
        CachePolicyConfig(
            retentionDays = prefs[Keys.CACHE_RETENTION_DAYS] ?: CachePolicyConfig.DEFAULT_RETENTION_DAYS,
            imageCacheMaxMb = prefs[Keys.IMAGE_CACHE_MAX_MB] ?: CachePolicyConfig.DEFAULT_IMAGE_CACHE_MAX_MB,
        )
    }

    val updateConfigFlow: Flow<UpdateConfig> = context.settingsDataStore.data.map { prefs ->
        UpdateConfig(
            autoCheckUpdate = prefs[Keys.UPDATE_AUTO_CHECK] ?: true,
            useMirror = prefs[Keys.UPDATE_USE_MIRROR] ?: true,
            selectedMirror = UpdateMirrorOption.fromId(prefs[Keys.UPDATE_SELECTED_MIRROR_ID]),
            customMirrorPrefix = prefs[Keys.UPDATE_CUSTOM_MIRROR_PREFIX].orEmpty(),
        )
    }

    val authSessionFlow: Flow<AuthSessionState> = context.settingsDataStore.data.map { prefs ->
        val username = prefs[Keys.AUTH_USERNAME].orEmpty()
        val cookies = decodeCookies(prefs[Keys.AUTH_COOKIES_JSON])
        val cookieNames = cookies.map { it.name }.distinct()
        val hasLoginCookie = cookieNames.any {
            it.contains("winduser", ignoreCase = true) ||
                it.contains("groupid", ignoreCase = true)
        }
        AuthSessionState(
            username = username,
            isLoggedIn = username.isNotBlank() || hasLoginCookie,
            activeCookieNames = cookieNames,
        )
    }

    suspend fun getWebDavConfig(): WebDavConfig = webDavConfigFlow.first()

    suspend fun saveWebDavConfig(config: WebDavConfig) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.WEBDAV_URL] = config.url.trim()
            prefs[Keys.WEBDAV_USERNAME] = config.username.trim()
            prefs[Keys.WEBDAV_PASSWORD] = config.password
            prefs[Keys.WEBDAV_FOLDER] = config.folder.trim().ifBlank { WebDavConfig.DEFAULT_FOLDER }
        }
    }

    suspend fun getCachePolicy(): CachePolicyConfig = cachePolicyFlow.first()

    fun getImageCacheMaxBytesBlocking(): Long = runCatching {
        runBlocking { getCachePolicy().imageCacheMaxBytes }
    }.getOrDefault(CachePolicyConfig.DEFAULT_IMAGE_CACHE_MAX_MB.toLong() * 1024L * 1024L)

    suspend fun setCacheRetentionDays(days: Int) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.CACHE_RETENTION_DAYS] = days
        }
    }

    suspend fun setImageCacheMaxMb(maxMb: Int) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.IMAGE_CACHE_MAX_MB] = maxMb
        }
    }

    suspend fun loadAuthCookies(): List<PersistedCookie> {
        val raw = context.settingsDataStore.data.first()[Keys.AUTH_COOKIES_JSON]
        return decodeCookies(raw)
    }

    suspend fun saveAuthCookies(cookies: List<PersistedCookie>) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.AUTH_COOKIES_JSON] = json.encodeToString(cookies)
        }
    }

    suspend fun saveAuthUsername(username: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.AUTH_USERNAME] = username.trim()
        }
    }

    suspend fun clearAuthSession() {
        context.settingsDataStore.edit { prefs ->
            prefs.remove(Keys.AUTH_COOKIES_JSON)
            prefs.remove(Keys.AUTH_USERNAME)
        }
    }

    suspend fun getUpdateConfig(): UpdateConfig = updateConfigFlow.first()

    suspend fun setAutoCheckUpdate(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.UPDATE_AUTO_CHECK] = enabled
        }
    }

    suspend fun setUseMirror(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.UPDATE_USE_MIRROR] = enabled
        }
    }

    suspend fun setSelectedMirror(option: UpdateMirrorOption) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.UPDATE_SELECTED_MIRROR_ID] = option.id
        }
    }

    suspend fun setCustomMirrorPrefix(prefix: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.UPDATE_CUSTOM_MIRROR_PREFIX] = prefix.trim()
        }
    }

    private fun decodeCookies(rawJson: String?): List<PersistedCookie> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val now = System.currentTimeMillis()
        return runCatching {
            json.decodeFromString<List<PersistedCookie>>(rawJson)
                .filter { it.expiresAt > now && it.name.isNotBlank() }
        }.getOrDefault(emptyList())
    }
}
