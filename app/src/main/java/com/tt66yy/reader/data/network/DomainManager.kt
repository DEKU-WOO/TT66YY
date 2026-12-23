package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.model.DomainState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 全局动态域名管理器（零硬编码临时镜像）：
 * - 仅保留 `https://t66y.com` 作为唯一永久锚点；
 * - 持有内存热缓存 StateFlow，并与 DataStore 实时同步；
 * - 支持自动判断 12 小时过期刷新，以及覆盖替换动态镜像池。
 */
class DomainManager(
    private val domainPreferences: DomainPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initializedDeferred = CompletableDeferred<Unit>()

    private val _domainState = MutableStateFlow(
        DomainState(
            activeBaseUrl = DomainState.PERMANENT_BASE_URL,
            discoveredMirrors = emptyList(),
            customDomains = emptyList(),
            lastMirrorRefreshAt = 0L,
        ),
    )
    val domainState: StateFlow<DomainState> = _domainState.asStateFlow()

    private val _customUserAgent = MutableStateFlow("")
    val customUserAgent: StateFlow<String> = _customUserAgent.asStateFlow()

    private val _knownPublishHosts = MutableStateFlow<Set<String>>(emptySet())
    val knownPublishHosts: StateFlow<Set<String>> = _knownPublishHosts.asStateFlow()

    val effectiveUserAgent: String
        get() = _customUserAgent.value.trim().ifBlank { NetworkClientFactory.DESKTOP_CHROME_UA }

    init {
        scope.launch {
            domainPreferences.ensureMigrated()
            _knownPublishHosts.value = domainPreferences.getKnownPublishHosts()
            val initial = domainPreferences.getCurrentState()
            _domainState.value = initial
            _customUserAgent.value = domainPreferences.getCustomUserAgent()
            if (!initializedDeferred.isCompleted) {
                initializedDeferred.complete(Unit)
            }
            launch {
                domainPreferences.customUserAgentFlow.collect { ua ->
                    _customUserAgent.value = ua
                }
            }
            launch {
                domainPreferences.knownPublishHostsFlow.collect { hosts ->
                    _knownPublishHosts.value = hosts
                }
            }
            domainPreferences.domainStateFlow.collect { state ->
                _domainState.value = state
            }
        }
    }

    suspend fun awaitInitialized() {
        initializedDeferred.await()
    }

    val currentBaseUrl: String
        get() = _domainState.value.activeBaseUrl.ifBlank { DomainState.PERMANENT_BASE_URL }

    /**
     * 冷启动自动刷新条件：动态镜像池为空，或距离上次刷新超过 12 小时。
     */
    suspend fun shouldAutoRefreshMirrors(nowMs: Long = System.currentTimeMillis()): Boolean {
        awaitInitialized()
        val state = _domainState.value
        if (state.discoveredMirrors.isEmpty()) return true
        return (nowMs - state.lastMirrorRefreshAt) >= AUTO_REFRESH_INTERVAL_MS
    }

    /**
     * 获取自动故障转移候选域名列表：排除当前失败域名，动态镜像与自定义域名优先，永久主站最后兜底。
     */
    fun getFailoverCandidates(excludeBaseUrl: String): List<String> {
        val normalizedExclude = excludeBaseUrl.trimEnd('/').lowercase()
        val publishHosts = _knownPublishHosts.value
        val customSet = _domainState.value.customDomains.map { it.lowercase() }.toSet()
        return _domainState.value.allAvailableDomains.filter { candidate ->
            val lower = candidate.trimEnd('/').lowercase()
            if (lower == normalizedExclude) return@filter false
            if (lower in customSet) return@filter true
            !DomainPreferences.isHostMatchingSet(candidate, publishHosts)
        }
    }

    fun isKnownPublishHost(hostOrUrl: String): Boolean {
        return DomainPreferences.isHostMatchingSet(hostOrUrl, _knownPublishHosts.value)
    }

    fun isKnownSiteHost(host: String): Boolean {
        val lower = host.lowercase()
        if (lower == "t66y.com" || lower.endsWith(".t66y.com")) return true
        return _domainState.value.allAvailableDomains.any { url ->
            url.toHttpUrlOrNull()?.host?.equals(lower, ignoreCase = true) == true
        }
    }

    /**
     * 动态记录发布页/跳转页域名，并立刻从本地 discoveredMirrors 与 activeBaseUrl 剔除这些非论坛脏域名。
     */
    suspend fun recordPublishPageHostsAndPurge(hostsOrUrls: Collection<String>) {
        if (hostsOrUrls.isEmpty()) return
        val updatedState = domainPreferences.recordPublishPageHostsAndPurge(hostsOrUrls)
        _knownPublishHosts.value = domainPreferences.getKnownPublishHosts()
        _domainState.value = updatedState
    }

    suspend fun switchBaseUrl(rawUrl: String): String {
        val normalized = domainPreferences.setActiveBaseUrl(rawUrl)
        _domainState.value = _domainState.value.copy(activeBaseUrl = normalized)
        return normalized
    }

    /**
     * 覆盖替换整个动态镜像池（自动淘汰过期旧镜像与已知发布页/跳转页脏域名），返回是否与旧池不同。
     */
    suspend fun replaceDiscoveredMirrors(
        mirrors: List<String>,
        newActiveBaseUrl: String? = null,
    ): Boolean {
        val publishHosts = _knownPublishHosts.value
        val normalized = mirrors
            .mapNotNull { DomainPreferences.normalizeBaseUrl(it) }
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .filterNot { DomainPreferences.isLegacyDirtyDomain(it) }
            .filterNot { DomainPreferences.isHostMatchingSet(it, publishHosts) }
            .distinct()
        val safeActive = newActiveBaseUrl
            ?.let { DomainPreferences.normalizeBaseUrl(it) }
            ?.takeUnless { DomainPreferences.isLegacyDirtyDomain(it) }
            ?.takeUnless { DomainPreferences.isHostMatchingSet(it, publishHosts) }
            ?: normalized.firstOrNull()
        val oldSet = _domainState.value.discoveredMirrors.map { it.lowercase() }.toSet()
        val newSet = normalized.map { it.lowercase() }.toSet()
        val changed = oldSet != newSet

        val now = System.currentTimeMillis()
        domainPreferences.replaceDiscoveredMirrors(
            mirrors = normalized,
            refreshedAt = now,
            newActiveBaseUrl = safeActive,
        )
        _domainState.value = _domainState.value.copy(
            discoveredMirrors = normalized,
            lastMirrorRefreshAt = now,
            activeBaseUrl = safeActive ?: _domainState.value.activeBaseUrl,
        )
        return changed
    }

    suspend fun setCustomUserAgent(rawUa: String): String {
        val saved = domainPreferences.setCustomUserAgent(rawUa)
        _customUserAgent.value = saved
        return saved
    }

    suspend fun addCustomDomain(rawUrl: String): String? {
        val normalized = domainPreferences.addCustomDomain(rawUrl) ?: return null
        val current = _domainState.value
        val updatedCustom = (listOf(normalized) + current.customDomains)
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .distinct()
        _domainState.value = current.copy(
            activeBaseUrl = normalized,
            customDomains = updatedCustom,
        )
        return normalized
    }

    companion object {
        private const val AUTO_REFRESH_INTERVAL_MS = 12L * 60L * 60L * 1000L
    }
}
