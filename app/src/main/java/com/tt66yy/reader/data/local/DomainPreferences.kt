package com.tt66yy.reader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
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
 * 基于 DataStore Preferences 的域名与镜像持久化存储。
 */
class DomainPreferences(
    private val context: Context,
    private val json: Json,
) {
    private object Keys {
        val ACTIVE_BASE_URL = stringPreferencesKey("active_base_url")
        val DISCOVERED_MIRRORS = stringPreferencesKey("discovered_mirrors_json")
        val CUSTOM_DOMAINS = stringPreferencesKey("custom_domains_json")
    }

    val domainStateFlow: Flow<DomainState> = context.domainDataStore.data.map { prefs ->
        val savedMirrors = decodeUrlList(prefs[Keys.DISCOVERED_MIRRORS])
        val effectiveMirrors = if (savedMirrors.isNotEmpty()) {
            savedMirrors
        } else {
            DomainState.DEFAULT_MIRRORS
        }
        val active = normalizeBaseUrl(prefs[Keys.ACTIVE_BASE_URL])
            ?: effectiveMirrors.firstOrNull()
            ?: DomainState.DEFAULT_ACTIVE_BASE_URL
        val custom = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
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
        }
        return normalized
    }

    suspend fun saveDiscoveredMirrors(mirrors: List<String>) {
        val normalizedList = mirrors
            .mapNotNull { normalizeBaseUrl(it) }
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .distinct()
        context.domainDataStore.edit { prefs ->
            prefs[Keys.DISCOVERED_MIRRORS] = json.encodeToString(normalizedList)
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

            // 只保留 scheme://host(:port)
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
