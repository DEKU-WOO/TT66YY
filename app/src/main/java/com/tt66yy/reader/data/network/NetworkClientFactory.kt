package com.tt66yy.reader.data.network

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 双 OkHttpClient 工厂：
 * 1. htmlClient：桌面版 Chrome UA + 中文 Accept-Language + 内存级 CookieJar（含 ismobile=no）；
 * 2. imageClient：图床专用，动态注入当前激活站点的 Referer 防盗链，并预留特殊图床 Referer 规则扩展口。
 */
class NetworkClientFactory(
    private val domainManager: DomainManager,
) {
    val cookieJar: InMemoryCookieJar = InMemoryCookieJar(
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
        val builder = original.newBuilder()
            .header("User-Agent", DESKTOP_CHROME_UA)
            .header("Accept", HTML_ACCEPT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .header("Connection", "keep-alive")
            .header("Upgrade-Insecure-Requests", "1")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", if (isSiteRequest) "same-origin" else "none")
            .header("Sec-Fetch-User", "?1")

        if (original.header("Referer") == null && isSiteRequest) {
            builder.header("Referer", "${original.url.scheme}://${original.url.host}/")
        }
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
            .header("User-Agent", DESKTOP_CHROME_UA)
            .header("Accept", IMAGE_ACCEPT)
            .header("Accept-Language", ACCEPT_LANGUAGE)

        if (original.header("Referer") == null && referer != null) {
            builder.header("Referer", referer)
        }
        chain.proceed(builder.build())
    }

    /**
     * 图床防盗链 Referer 策略扩展口：
     * 默认携带当前站点 `${activeSiteBaseUrl}/`，特殊图床（如要求自身域名做 Referer 或禁 Referer）可在此扩展。
     */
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
                "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

        private const val HTML_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"

        private const val IMAGE_ACCEPT =
            "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"

        private const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,zh-TW;q=0.8"

        /** 需要自身域名作为 Referer 的特殊图床扩展白名单 */
        private val SELF_REFERER_HOST_SUFFIXES = setOf(
            "pximg.net",
            "sinaimg.cn",
        )

        /** 不发送 Referer 的图床扩展白名单 */
        private val NO_REFERER_HOST_SUFFIXES = setOf(
            "imgur.com",
        )
    }
}
