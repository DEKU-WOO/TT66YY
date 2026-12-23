package com.tt66yy.reader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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
 * 基于 DataStore Preferences 的全动态域名与镜像持久化存储：
 * - `CURRENT_SCHEMA_VERSION = 4`：迁移时清理历史可能混入的非论坛发布页/跳转页脏数据，
 *   本地仅保留 `https://t66y.com` 作为唯一永久锚点与用户手动自定义域名，并动态记录已识别的发布页 host 防回流。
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
        val KNOWN_PUBLISH_HOSTS = stringPreferencesKey("known_publish_hosts_json")
        val LAST_MIRROR_REFRESH_AT = longPreferencesKey("last_mirror_refresh_at")
        val CUSTOM_USER_AGENT = stringPreferencesKey("custom_user_agent")
    }

    /**
     * 检查并执行一次性配置迁移：当本地 schema_version < 4 时，
     * 清空历史自动抓取镜像池并重置非自定义的激活地址（防止旧版误写入的非论坛跳转页残留），
     * 触发冷启动按新版三跳引擎重新抓取纯净论坛镜像。
     */
    suspend fun ensureMigrated() {
        context.domainDataStore.edit { prefs ->
            val currentVersion = prefs[Keys.KEY_SCHEMA_VERSION] ?: 0
            if (currentVersion < CURRENT_SCHEMA_VERSION) {
                val cleanedCustom = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
                    .filterNot { isLegacyDirtyDomain(it) }
                    .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
                val previousActive = normalizeBaseUrl(prefs[Keys.ACTIVE_BASE_URL])
                    ?.takeUnless { isLegacyDirtyDomain(it) }
                val preservedActive = previousActive
                    ?.takeIf { active -> cleanedCustom.any { it.equals(active, ignoreCase = true) } }
                    ?: DomainState.PERMANENT_BASE_URL

                prefs[Keys.DISCOVERED_MIRRORS] = json.encodeToString(emptyList<String>())
                prefs[Keys.CUSTOM_DOMAINS] = json.encodeToString(cleanedCustom)
                prefs[Keys.KNOWN_PUBLISH_HOSTS] = json.encodeToString(emptyList<String>())
                prefs[Keys.ACTIVE_BASE_URL] = preservedActive
                prefs[Keys.LAST_MIRROR_REFRESH_AT] = 0L
                prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            }
        }
    }

    val knownPublishHostsFlow: Flow<Set<String>> = context.domainDataStore.data.map { prefs ->
        decodeHostList(prefs[Keys.KNOWN_PUBLISH_HOSTS]).toSet()
    }

    suspend fun getKnownPublishHosts(): Set<String> = knownPublishHostsFlow.first()

    val domainStateFlow: Flow<DomainState> = context.domainDataStore.data.map { prefs ->
        val schemaVersion = prefs[Keys.KEY_SCHEMA_VERSION] ?: 0
        if (schemaVersion < CURRENT_SCHEMA_VERSION) {
            DomainState(
                activeBaseUrl = DomainState.PERMANENT_BASE_URL,
                discoveredMirrors = emptyList(),
                customDomains = emptyList(),
                lastMirrorRefreshAt = 0L,
            )
        } else {
            val publishHosts = decodeHostList(prefs[Keys.KNOWN_PUBLISH_HOSTS]).toSet()
            val custom = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
                .filterNot { isLegacyDirtyDomain(it) }
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            val mirrors = decodeUrlList(prefs[Keys.DISCOVERED_MIRRORS])
                .filterNot { isLegacyDirtyDomain(it) }
                .filterNot { isHostMatchingSet(it, publishHosts) }
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            val savedActive = normalizeBaseUrl(prefs[Keys.ACTIVE_BASE_URL])
                ?.takeUnless { isLegacyDirtyDomain(it) }
                ?.takeUnless { active ->
                    val isCustom = custom.any { it.equals(active, ignoreCase = true) }
                    !isCustom && isHostMatchingSet(active, publishHosts)
                }
            val active = savedActive ?: mirrors.firstOrNull() ?: DomainState.PERMANENT_BASE_URL
            val lastRefreshAt = prefs[Keys.LAST_MIRROR_REFRESH_AT] ?: 0L

            DomainState(
                activeBaseUrl = active,
                discoveredMirrors = mirrors,
                customDomains = custom,
                lastMirrorRefreshAt = lastRefreshAt,
            )
        }
    }

    suspend fun getCurrentState(): DomainState = domainStateFlow.first()

    val customUserAgentFlow: Flow<String> = context.domainDataStore.data.map { prefs ->
        prefs[Keys.CUSTOM_USER_AGENT].orEmpty().trim()
    }

    suspend fun getCustomUserAgent(): String = customUserAgentFlow.first()

    suspend fun setCustomUserAgent(rawUa: String): String {
        val cleaned = rawUa.trim().replace("\r", "").replace("\n", "")
        context.domainDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_USER_AGENT] = cleaned
        }
        return cleaned
    }

    suspend fun setActiveBaseUrl(rawUrl: String): String {
        val normalized = normalizeBaseUrl(rawUrl) ?: DomainState.PERMANENT_BASE_URL
        context.domainDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_BASE_URL] = normalized
            prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
        return normalized
    }

    /**
     * 完整覆盖替换动态镜像池并更新刷新时间戳（自动淘汰已过期失效的旧镜像及已知非论坛发布页域名）。
     */
    suspend fun replaceDiscoveredMirrors(
        mirrors: List<String>,
        refreshedAt: Long = System.currentTimeMillis(),
        newActiveBaseUrl: String? = null,
    ) {
        context.domainDataStore.edit { prefs ->
            val publishHosts = decodeHostList(prefs[Keys.KNOWN_PUBLISH_HOSTS]).toSet()
            val normalizedList = mirrors
                .mapNotNull { normalizeBaseUrl(it) }
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
                .filterNot { isLegacyDirtyDomain(it) }
                .filterNot { isHostMatchingSet(it, publishHosts) }
                .distinct()
            prefs[Keys.DISCOVERED_MIRRORS] = json.encodeToString(normalizedList)
            prefs[Keys.LAST_MIRROR_REFRESH_AT] = refreshedAt
            if (!newActiveBaseUrl.isNullOrBlank()) {
                val safeActive = normalizeBaseUrl(newActiveBaseUrl)
                    ?.takeUnless { isLegacyDirtyDomain(it) }
                    ?.takeUnless { isHostMatchingSet(it, publishHosts) }
                if (safeActive != null) {
                    prefs[Keys.ACTIVE_BASE_URL] = safeActive
                }
            }
            prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
    }

    /**
     * 记录抓取链路中识别到的发布页/中间跳转页域名，并同步清理已混入 discoveredMirrors / activeBaseUrl 的脏数据。
     */
    suspend fun recordPublishPageHostsAndPurge(hostsOrUrls: Collection<String>): DomainState {
        val incomingHosts = hostsOrUrls
            .mapNotNull { extractNormalizedHost(it) }
            .filterNot { it == "t66y.com" || it.endsWith(".t66y.com") }
            .distinct()
        if (incomingHosts.isEmpty()) return getCurrentState()

        context.domainDataStore.edit { prefs ->
            val existingHosts = decodeHostList(prefs[Keys.KNOWN_PUBLISH_HOSTS])
            val mergedHosts = (incomingHosts + existingHosts)
                .distinct()
                .take(MAX_KNOWN_PUBLISH_HOSTS)
            val publishHostSet = mergedHosts.toSet()
            prefs[Keys.KNOWN_PUBLISH_HOSTS] = json.encodeToString(mergedHosts)

            val custom = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
                .filterNot { isLegacyDirtyDomain(it) }
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            val cleanedMirrors = decodeUrlList(prefs[Keys.DISCOVERED_MIRRORS])
                .filterNot { isLegacyDirtyDomain(it) }
                .filterNot { isHostMatchingSet(it, publishHostSet) }
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            prefs[Keys.DISCOVERED_MIRRORS] = json.encodeToString(cleanedMirrors)

            val savedActive = normalizeBaseUrl(prefs[Keys.ACTIVE_BASE_URL])
            val activeIsCustom = savedActive != null && custom.any { it.equals(savedActive, ignoreCase = true) }
            if (savedActive != null && !activeIsCustom &&
                (isLegacyDirtyDomain(savedActive) || isHostMatchingSet(savedActive, publishHostSet))
            ) {
                prefs[Keys.ACTIVE_BASE_URL] = cleanedMirrors.firstOrNull() ?: DomainState.PERMANENT_BASE_URL
            }
            prefs[Keys.KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
        return getCurrentState()
    }

    suspend fun addCustomDomain(rawUrl: String): String? {
        val normalized = normalizeBaseUrl(rawUrl) ?: return null
        val addedHost = extractNormalizedHost(normalized)
        context.domainDataStore.edit { prefs ->
            val current = decodeUrlList(prefs[Keys.CUSTOM_DOMAINS])
            val updated = (listOf(normalized) + current)
                .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
                .distinct()
            prefs[Keys.CUSTOM_DOMAINS] = json.encodeToString(updated)
            if (addedHost != null) {
                val filteredPublishHosts = decodeHostList(prefs[Keys.KNOWN_PUBLISH_HOSTS])
                    .filterNot { isSameHostIgnoringWww(it, addedHost) }
                prefs[Keys.KNOWN_PUBLISH_HOSTS] = json.encodeToString(filteredPublishHosts)
            }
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

    private fun decodeHostList(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(rawJson)
                .mapNotNull { extractNormalizedHost(it) }
                .distinct()
        }.getOrDefault(emptyList())
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 4
        private const val MAX_KNOWN_PUBLISH_HOSTS = 32

        private val LEGACY_DIRTY_HOST_KEYWORDS = listOf(
            "diawi.com",
            "cydiaimpactor.com",
            "maiyun1688.com",
            "torproject.org",
            "tor.eff.org",
            "github.com",
        )

        fun isLegacyDirtyDomain(url: String): Boolean {
            val lower = url.lowercase()
            return LEGACY_DIRTY_HOST_KEYWORDS.any { lower.contains(it) }
        }

        fun extractNormalizedHost(raw: String?): String? {
            val normalized = normalizeBaseUrl(raw) ?: return null
            val host = normalized.substringAfter("://")
                .substringBefore('/')
                .substringBefore(':')
                .lowercase()
                .trimEnd('.')
            return host.takeIf { it.isNotBlank() && it.contains('.') }
        }

        fun isSameHostIgnoringWww(a: String, b: String): Boolean {
            val left = a.lowercase().removePrefix("www.")
            val right = b.lowercase().removePrefix("www.")
            return left == right
        }

        fun isHostMatchingSet(urlOrHost: String, hostSet: Set<String>): Boolean {
            if (hostSet.isEmpty()) return false
            val host = extractNormalizedHost(urlOrHost) ?: return false
            return hostSet.any { isSameHostIgnoringWww(host, it) }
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
