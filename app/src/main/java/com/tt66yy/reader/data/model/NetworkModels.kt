package com.tt66yy.reader.data.model

/**
 * 单次网络请求与解析的诊断元数据，便于真机排查站点变动或编码异常。
 */
data class NetworkDiagnostics(
    val requestUrl: String = "",
    val finalUrl: String = "",
    val httpStatusCode: Int = 0,
    val detectedCharset: String = "",
    val charsetSource: String = "",
    val fetchDurationMs: Long = 0L,
    val parseDurationMs: Long = 0L,
    val contentLengthBytes: Int = 0,
    val htmlSnippet: String = "",
    val errorMessage: String? = null,
)

/**
 * 底层 HTML 抓取结果。
 */
data class HtmlFetchResult(
    val html: String,
    val diagnostics: NetworkDiagnostics,
    val isSuccessful: Boolean,
)

/**
 * 域名连通性 / 测速探测结果。
 */
data class DomainPingResult(
    val baseUrl: String,
    val reachable: Boolean,
    val httpStatusCode: Int,
    val durationMs: Long,
    val detectedCharset: String,
    val errorMessage: String? = null,
)

/**
 * 自动抓取最新免翻镜像结果。
 */
data class MirrorDiscoveryResult(
    val discoveredDomains: List<String>,
    val sourceUrl: String,
    val updatedHint: String?,
    val errorMessage: String? = null,
    val diagnostics: NetworkDiagnostics? = null,
)

/**
 * 持久化域名状态聚合视图。
 */
data class DomainState(
    val activeBaseUrl: String,
    val discoveredMirrors: List<String>,
    val customDomains: List<String>,
) {
    /**
     * 下拉列表展示的完整可用域名：永久域名 https://t66y.com 始终固定首位，其余去重排列。
     */
    val allAvailableDomains: List<String>
        get() = buildList {
            add(PERMANENT_BASE_URL)
            discoveredMirrors.forEach { if (it !in this) add(it) }
            customDomains.forEach { if (it !in this) add(it) }
            if (activeBaseUrl.isNotBlank() && activeBaseUrl !in this) {
                add(activeBaseUrl)
            }
        }

    companion object {
        const val PERMANENT_BASE_URL = "https://t66y.com"
    }
}
