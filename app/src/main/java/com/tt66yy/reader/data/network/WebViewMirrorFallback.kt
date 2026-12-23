package com.tt66yy.reader.data.network

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener

data class WebViewRenderPayload(
    val outerHtml: String,
    val innerText: String,
    val anchorLines: List<String>,
    val finalUrl: String = "",
)

/**
 * 第二跳发布页 Layer 2 兜底：离屏无头 WebView JS 渲染提取器。
 * - 不挂载任何窗口，开启 JS 与 DOM Storage，禁用图片加载提速；
 * - 总超时 8 秒；
 * - 结束后在 finally 中切回主线程立即 stopLoading() + destroy()，防止内存泄漏。
 */
class WebViewMirrorFallback(
    private val appContext: Context,
) {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchRenderedPage(
        url: String,
        timeoutMs: Long = 8_000L,
    ): WebViewRenderPayload? {
        var webView: WebView? = null
        return try {
            withTimeoutOrNull(timeoutMs) {
                val pageFinished = CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    val wv = WebView(appContext)
                    webView = wv
                    wv.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        userAgentString = NetworkClientFactory.DESKTOP_CHROME_UA
                    }
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            if (!pageFinished.isCompleted) {
                                pageFinished.complete(Unit)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true && !pageFinished.isCompleted) {
                                pageFinished.complete(Unit)
                            }
                        }
                    }
                    wv.loadUrl(url)
                }

                pageFinished.await()
                // 等待短脚本动态写入 DOM
                delay(900L)

                val wv = webView ?: return@withTimeoutOrNull null
                val innerText = evaluateJsString(
                    wv,
                    "(function(){ return document.body ? document.body.innerText : ''; })();",
                )
                val anchorsRaw = evaluateJsString(
                    wv,
                    "(function(){ return Array.from(document.querySelectorAll('a[href]')).map(function(a){ return (a.innerText || '').trim() + ' ||| ' + a.href; }).join('\\n'); })();",
                )
                val outerHtml = evaluateJsString(
                    wv,
                    "(function(){ return document.documentElement ? document.documentElement.outerHTML : ''; })();",
                )
                val finalUrl = evaluateJsString(
                    wv,
                    "(function(){ return window.location ? window.location.href : ''; })();",
                )

                val anchorLines = anchorsRaw
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }

                if (outerHtml.isBlank() && innerText.isBlank() && anchorLines.isEmpty()) {
                    null
                } else {
                    WebViewRenderPayload(
                        outerHtml = outerHtml,
                        innerText = innerText,
                        anchorLines = anchorLines,
                        finalUrl = finalUrl.trim(),
                    )
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            withContext(Dispatchers.Main) {
                runCatching {
                    webView?.apply {
                        stopLoading()
                        loadUrl("about:blank")
                        clearHistory()
                        removeAllViews()
                        destroy()
                    }
                }
                webView = null
            }
        }
    }

    private suspend fun evaluateJsString(webView: WebView, script: String): String {
        val deferred = CompletableDeferred<String>()
        withContext(Dispatchers.Main) {
            webView.evaluateJavascript(script) { raw ->
                val decoded = decodeJsJsonString(raw)
                if (!deferred.isCompleted) {
                    deferred.complete(decoded)
                }
            }
        }
        return withTimeoutOrNull(2_000L) { deferred.await() }.orEmpty()
    }

    private fun decodeJsJsonString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            val parsed = JSONTokener(raw).nextValue()
            parsed?.toString().orEmpty()
        }.getOrElse {
            raw.trim('"')
        }
    }
}
