package com.tt66yy.reader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tt66yy.reader.data.model.DomainState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.domainDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "tt66yy_domain_prefs",
)

/**
 * 基于 DataStore Preferences 的域名与镜像持久化存储：
 * - 内置 `schema_version` 自动迁移机制（CURRENT_SCHEMA_VERSION = 2），
 *   覆盖安装旧版时自动清除脏域名残留并重置为最新实测可用镜像池，无需手动卸载。
 */
class DomainPreferences(
    private val context: Context,
    private val json: Json,
) {
    private object Keys {
        val KEY_SCHEMA_VERSION = intPreferencesKey("schema_version")
        val ACTIVE_BASE_URL = stringPreferencesKey("active_base_url")
        val DISCOVERED_MIRRORS = stringPreferencesKey("discovered_mirrors_json")
        val CUSTOM_DOMAINS = stringPreferencesKey("custom_domains_json")
    }

    /**
     * 检查并执行一次性配置迁移：当本地 schema_version < CURRENT_SCHEMA_VERSION 时，
     * 清理历史旧版本抓取的脏镜像（如 diawi.com / cydiaimpactor.com / 1024jk.com）并重置默认可用池。
     */
    suspend fun ensureMigrated() {
        context.domainDataStore.edit { prefs ->
            val currentVersion = prefs[Keys.KEY_SCHEMA_VERSION] ?: 0
            if (currentVersion < CURRENT_SCHEMA_VERSION) {
                val cleanedCustom = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
                    .filterNot { isLegacyDirtyDomain(it) }
                val currentActive = normalizeBaseUrl(prefs[Keys.ACTIVE_BASE_URL])
                val safeActive = if (currentActive == null ||
                    isLegacyDirtyDomain(currentActive) ||
                    currentActive.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true)
                ) {
                    DomainState.DEFAULT_ACTIVE_BASE_URL
                } else {
                    currentActive
                }

                prefs[Keys.DISCOVERED_MIRRORS] = json.encodeToString(DomainState.DEFAULT_MIRRORS)
                prefs[Keys.CUSTOM_DOMAINS] = json.encodeToString(cleanedCustom)
                prefs[Keys.ACTIVE_BASE_URL] = safeActive
                prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            }
        }
    }

    val domainStateFlow: Flow<DomainState> = context.domainDataStore.data.map { prefs ->
        val schemaVersion = prefs[Keys.KEY_SCHEMA_VERSION] ?: 0
        val rawMirrors = decodeUrlList(prefs[Keys.DISCOVERED_MIRRORS])
            .filterNot { isLegacyDirtyDomain(it) }
        val effectiveMirrors = if (schemaVersion < CURRENT_SCHEMA_VERSION || rawMirrors.isEmpty()) {
            DomainState.DEFAULT_MIRRORS
        } else {
            rawMirrors
        }

        val savedActive = normalizeBaseUrl(prefs[Keys.ACTIVE_BASE_URL])
            ?.takeUnless { isLegacyDirtyDomain(it) }
        val active = if (schemaVersion < CURRENT_SCHEMA_VERSION) {
            DomainState.DEFAULT_ACTIVE_BASE_URL
        } else {
            savedActive ?: effectiveMirrors.firstOrNull() ?: DomainState.DEFAULT_ACTIVE_BASE_URL
        }

        val custom = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
            .filterNot { isLegacyDirtyDomain(it) }

        DomainState(
            activeBaseUrl = active,
            discoveredMirrors = effectiveMirrors,
            customDomains = custom,
        )
    }

    suspend fun getCurrentState(): DomainState = domainStateFlow.first()

    suspend fun setActiveBaseUrl(rawUrl: String): String {
        val normalized = normalizeBaseUrl(rawUrl) ?: DomainState.DEFAULT_ACTIVE_BASE_URL
        context.domainDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_BASE_URL] = normalized
            prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
        return normalized
    }

    suspend fun saveDiscoveredMirrors(mirrors: List<String>) {
        val normalizedList = mirrors
            .mapNotNull { normalizeBaseUrl(it) }
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .filterNot { isLegacyDirtyDomain(it) }
            .distinct()
        context.domainDataStore.edit { prefs ->
            prefs[Keys.DISCOVERED_MIRRORS] = json.encodeToString(normalizedList)
            prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
    }

    suspend fun addCustomDomain(rawUrl: String): String? {
        val normalized = normalizeBaseUrl(rawUrl) ?: return null
        context.domainDataStore.edit { prefs ->
            val current = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
            val updated = (listOf(normalized) + current)
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
                .distinct()
            prefs[Keys.CUSTOM_DOMAINS] = json.encodeToString(updated)
            prefs[Keys.ACTIVE_BASE_URL] = normalized
            prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
        return normalized
    }

    private fun decodeUrlList(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(rawJson)
                .mapNotNull { normalizeBaseUrl(it) }
                .distinct()
        }.getOrDefault(emptyList())
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 2

        private val LEGACY_DIRTY_HOST_KEYWORDS = listOf(
            "diawi.com",
            "cydiaimpactor.com",
            "1024jk.com",
            "maiyun1688.com",
            "torproject.org",
            "tor.eff.org",
            "github.com",
        )

        fun isLegacyDirtyDomain(url: String): Boolean {
            val lower = url.lowercase()
            return LEGACY_DIRTY_HOST_KEYWORDS.any { lower.contains(it) }
        }

        /**
         * 规范化基础域名：自动补全 https://，去除末尾斜杠与路径参数。
         */
        fun normalizeBaseUrl(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var cleaned = raw.trim()
                .replace("\\s+".toRegex(), "")
                .trimEnd('/', '?', '#')
            if (cleaned.isBlank()) return null

            if (!cleaned.startsWith("http://", ignoreCase = true) &&
                !cleaned.startsWith("https://", ignoreCase = true)
            ) {
                cleaned = "https://$cleaned"
            }

            val schemeEnd = cleaned.indexOf("://")
            if (schemeEnd < 0) return null
            val scheme = cleaned.substring(0, schemeEnd).lowercase()
            val afterScheme = cleaned.substring(schemeEnd + 3)
            val hostPart = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            if (hostPart.isBlank() || !hostPart.contains('.')) return null
            return "$scheme://${hostPart.lowercase()}"
        }
    }
}
