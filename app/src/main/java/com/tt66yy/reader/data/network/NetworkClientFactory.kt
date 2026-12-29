package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.SettingsPreferences
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * 标记该请求跳过幂等 GET 瞬断退避重试（例如动态镜像测速 pingDomain），
 * 避免重试抖动干扰真实延迟探测。
 */
internal object NoSafeRetryTag

/**
 * 多通道 OkHttpClient 工厂：
 * 1. htmlClient：桌面版 Chrome UA + 中文 Accept-Language + 持久化登录态 CookieJar（含 ismobile=no）；
 * 2. imageClient：图床专用，动态注入当前激活站点的 Referer 防盗链与 Sec-Fetch-* 图像请求头；
 * 3. externalHtmlClient：用于请求外部发布页，严格剥离站内 Referer 与 Sec-Fetch-Site: same-origin；
 * 4. 仅对安全幂等 GET 请求附加 1 次带 200~300ms 随机抖动的瞬断重试拦截器（排除登录/搜索 POST、取种 POST 与独立 WebDavClient）。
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
            .addInterceptor(safeIdempotentGetRetryInterceptor())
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
            .addInterceptor(safeIdempotentGetRetryInterceptor())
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
            .addInterceptor(safeIdempotentGetRetryInterceptor())
            .build()
    }

    /**
     * 幂等 GET 瞬断轻量退避重试拦截器（参考 SafeReadRetry 思路，纯 OkHttp 实现）：
     * - 严格仅放行 GET 请求且未标记 [NoSafeRetryTag]，天然排除登录 POST、搜索 POST、取种 POST 与独立 WebDavClient；
     * - 遇到瞬时连接/解析/重置异常时，经 200~300ms 随机抖动退避后仅重试 1 次。
     */
    private fun safeIdempotentGetRetryInterceptor(): Interceptor = Interceptor { chain ->
        val request = chain.request()
        if (!request.method.equals("GET", ignoreCase = true) ||
            request.tag(NoSafeRetryTag::class.java) != null
        ) {
            return@Interceptor chain.proceed(request)
        }

        try {
            chain.proceed(request)
        } catch (firstError: IOException) {
            if (chain.call().isCanceled() || !isRetryableTransientIoError(firstError)) {
                throw firstError
            }
            val backoffMs = ThreadLocalRandom.current().nextLong(
                RETRY_BACKOFF_MIN_MS,
                RETRY_BACKOFF_MAX_MS + 1L,
            )
            try {
                Thread.sleep(backoffMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw firstError
            }
            if (chain.call().isCanceled()) {
                throw firstError
            }
            chain.proceed(request)
        }
    }

    private fun isRetryableTransientIoError(error: IOException): Boolean {
        if (error is SSLHandshakeException ||
            error is SSLPeerUnverifiedException ||
            error is ProtocolException
        ) {
            return false
        }
        return error is ConnectException ||
            error is UnknownHostException ||
            error is EOFException ||
            error is SocketTimeoutException ||
            error is SocketException ||
            error.javaClass.simpleName == "StreamResetException" ||
            error.javaClass.simpleName == "ConnectionShutdownException"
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
            .header("Sec-Fetch-Dest", "image")
            .header("Sec-Fetch-Mode", "no-cors")
            .header("Sec-Fetch-Site", "cross-site")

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

        private const val RETRY_BACKOFF_MIN_MS = 200L
        private const val RETRY_BACKOFF_MAX_MS = 300L

        private val SELF_REFERER_HOST_SUFFIXES = setOf(
            "pximg.net",
            "sinaimg.cn",
        )

        private val NO_REFERER_HOST_SUFFIXES = setOf(
            "imgur.com",
        )
    }
}
