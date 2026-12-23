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
    /** 若本次请求触发了 403/超时 自动故障转移，记录切换说明 */
    val failoverNotice: String? = null,
    /** 本次请求实际随 CookieJar 发出的 Cookie 键名列表（供诊断核对登录态） */
    val sentCookieNames: List<String> = emptyList(),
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
    /** 目标页是否为真实论坛页（用于识别并剔除非论坛发布页/跳转页） */
    val isValidForumPage: Boolean = true,
)

/**
 * 自动抓取最新免翻镜像结果。
 */
data class MirrorDiscoveryResult(
    val discoveredDomains: List<String>,
    val sourceUrl: String,
    val publishPageUrl: String? = null,
    val hopSummary: String? = null,
    val updatedHint: String?,
    val channel: String = "OkHttp",
    val httpStatusCode: Int = 0,
    val isUnchanged: Boolean = false,
    val errorMessage: String? = null,
    val diagnostics: NetworkDiagnostics? = null,
    /** 本次抓取链路经过的发布页/中间跳转页 host（用于动态剔除本地脏数据） */
    val encounteredPublishHosts: List<String> = emptyList(),
)

/**
 * 持久化域名状态聚合视图（零硬编码临时镜像，仅保留唯一永久锚点 https://t66y.com）。
 */
data class DomainState(
    val activeBaseUrl: String,
    val discoveredMirrors: List<String>,
    val customDomains: List<String>,
    val lastMirrorRefreshAt: Long = 0L,
) {
    /**
     * 下拉列表展示的完整可用域名：动态发现镜像优先，自定义域名次之，永久主站 https://t66y.com 固定保留兜底。
     */
    val allAvailableDomains: List<String>
        get() = buildList {
            discoveredMirrors.forEach { if (it !in this) add(it) }
            customDomains.forEach { if (it !in this) add(it) }
            if (activeBaseUrl.isNotBlank() &&
                !activeBaseUrl.equals(PERMANENT_BASE_URL, ignoreCase = true) &&
                activeBaseUrl !in this
            ) {
                add(activeBaseUrl)
            }
            if (PERMANENT_BASE_URL !in this) {
                add(PERMANENT_BASE_URL)
            }
        }

    companion object {
        const val PERMANENT_BASE_URL = "https://t66y.com"
        const val DEFAULT_ACTIVE_BASE_URL = PERMANENT_BASE_URL
    }
}
