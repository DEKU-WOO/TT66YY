package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.SettingsPreferences
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 多通道 OkHttpClient 工厂：
 * 1. htmlClient：桌面版 Chrome UA + 中文 Accept-Language + 持久化登录态 CookieJar（含 ismobile=no）；
 * 2. imageClient：图床专用，动态注入当前激活站点的 Referer 防盗链，并预留特殊图床 Referer 规则扩展口；
 * 3. externalHtmlClient：用于请求外部发布页，严格剥离站内 Referer 与 Sec-Fetch-Site: same-origin。
 */
class NetworkClientFactory(
    private val domainManager: DomainManager,
    private val settingsPreferences: SettingsPreferences,
) {
    val cookieJar: PersistentCookieJar = PersistentCookieJar(
        settingsPreferences = settingsPreferences,
        isSiteHost = { host -> domainManager.isKnownSiteHost(host) },
    )

    val htmlClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .cookieJar(cookieJar)
            .addInterceptor(htmlHeaderInterceptor())
            .build()
    }

    /**
     * 外部发布页专用快通道客户端：不携带站内 Cookie，不附带站内 Referer，Sec-Fetch-Site 固定为 none。
     */
    val externalHtmlClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor(externalHeaderInterceptor())
            .build()
    }

    val imageClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor(imageAntiHotlinkInterceptor())
            .build()
    }

    private fun htmlHeaderInterceptor(): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val isSiteRequest = domainManager.isKnownSiteHost(original.url.host)
        val existingAccept = original.header("Accept")
        val isImageRequest = existingAccept?.contains("image/", ignoreCase = true) == true &&
            !existingAccept.contains("text/html", ignoreCase = true)

        val builder = original.newBuilder()
            .header("User-Agent", domainManager.effectiveUserAgent)
            .header("Accept", existingAccept ?: HTML_ACCEPT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .header("Connection", "keep-alive")
            .header("Sec-Fetch-Site", if (isSiteRequest) "same-origin" else "none")

        if (isImageRequest) {
            builder
                .header("Sec-Fetch-Dest", "image")
                .header("Sec-Fetch-Mode", "no-cors")
        } else {
            builder
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-User", "?1")
        }

        if (original.header("Referer") == null && isSiteRequest) {
            builder.header("Referer", "${original.url.scheme}://${original.url.host}/")
        }
        chain.proceed(builder.build())
    }

    private fun externalHeaderInterceptor(): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()
            .removeHeader("Referer")
            .header("User-Agent", domainManager.effectiveUserAgent)
            .header("Accept", HTML_ACCEPT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .header("Upgrade-Insecure-Requests", "1")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
        chain.proceed(builder.build())
    }

    private fun imageAntiHotlinkInterceptor(): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val host = original.url.host.lowercase()
        val referer = resolveImageReferer(
            imageHost = host,
            imageScheme = original.url.scheme,
            activeSiteBaseUrl = domainManager.currentBaseUrl,
        )

        val builder = original.newBuilder()
            .header("User-Agent", domainManager.effectiveUserAgent)
            .header("Accept", IMAGE_ACCEPT)
            .header("Accept-Language", ACCEPT_LANGUAGE)

        if (original.header("Referer") == null && referer != null) {
            builder.header("Referer", referer)
        }
        chain.proceed(builder.build())
    }

    private fun resolveImageReferer(
        imageHost: String,
        imageScheme: String,
        activeSiteBaseUrl: String,
    ): String? {
        if (SELF_REFERER_HOST_SUFFIXES.any { imageHost == it || imageHost.endsWith(".$it") }) {
            return "$imageScheme://$imageHost/"
        }
        if (NO_REFERER_HOST_SUFFIXES.any { imageHost == it || imageHost.endsWith(".$it") }) {
            return null
        }
        return "${activeSiteBaseUrl.trimEnd('/')}/"
    }

    companion object {
        const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36 Edg/138.0.0.0"

        private const val HTML_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"

        private const val IMAGE_ACCEPT =
            "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"

        private const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,zh-TW;q=0.8"

        private val SELF_REFERER_HOST_SUFFIXES = setOf(
            "pximg.net",
            "sinaimg.cn",
        )

        private val NO_REFERER_HOST_SUFFIXES = setOf(
            "imgur.com",
        )
    }
}
