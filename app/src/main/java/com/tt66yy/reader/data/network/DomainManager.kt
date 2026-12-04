package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.model.DomainState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 全局动态域名管理器：
 * 持有内存热缓存 StateFlow，并与 DataStore 实时同步。
 * 切换域名后立即全局生效（包括 OkHttp 图床 Referer 拦截器），无需重启 App。
 */
class DomainManager(
    private val domainPreferences: DomainPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _domainState = MutableStateFlow(
        DomainState(
            activeBaseUrl = DomainState.DEFAULT_ACTIVE_BASE_URL,
            discoveredMirrors = DomainState.DEFAULT_MIRRORS,
            customDomains = emptyList(),
        ),
    )
    val domainState: StateFlow<DomainState> = _domainState.asStateFlow()

    init {
        scope.launch {
            domainPreferences.ensureMigrated()
            domainPreferences.domainStateFlow.collect { state ->
                _domainState.value = state
            }
        }
    }

    val currentBaseUrl: String
        get() = _domainState.value.activeBaseUrl.ifBlank { DomainState.DEFAULT_ACTIVE_BASE_URL }

    /**
     * 获取自动故障转移候选域名列表：排除当前失败域名，镜像与自定义域名优先，永久主站最后兜底。
     */
    fun getFailoverCandidates(excludeBaseUrl: String): List<String> {
        val normalizedExclude = excludeBaseUrl.trimEnd('/').lowercase()
        return _domainState.value.allAvailableDomains.filter {
            it.trimEnd('/').lowercase() != normalizedExclude
        }
    }

    fun isKnownSiteHost(host: String): Boolean {
        val lower = host.lowercase()
        if (lower == "t66y.com" || lower.endsWith(".t66y.com")) return true
        return _domainState.value.allAvailableDomains.any { url ->
            url.toHttpUrlOrNull()?.host?.equals(lower, ignoreCase = true) == true
        }
    }

    suspend fun switchBaseUrl(rawUrl: String): String {
        val normalized = domainPreferences.setActiveBaseUrl(rawUrl)
        _domainState.value = _domainState.value.copy(activeBaseUrl = normalized)
        return normalized
    }

    suspend fun saveDiscoveredMirrors(mirrors: List<String>) {
        domainPreferences.saveDiscoveredMirrors(mirrors)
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
}
