package com.tt66yy.reader.data.network

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tt66yy.reader.data.local.SettingsPreferences
import com.tt66yy.reader.data.parser.HtmlParseUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.nio.charset.Charset

data class CaptchaFetchResult(
    val imageBytes: ByteArray? = null,
    val imageUrl: String = "",
    val diagnosticMessage: String? = null,
)

data class LoginProbeResult(
    val requireCaptcha: Boolean = false,
    val captchaImageBytes: ByteArray? = null,
    val captchaDiagnostic: String? = null,
    val requireSecurityQuestion: Boolean = false,
    val securityQuestions: List<Pair<String, String>> = DEFAULT_SECURITY_QUESTIONS,
    val detectedCharset: String = "UTF-8",
    val errorMessage: String? = null,
) {
    companion object {
        val DEFAULT_SECURITY_QUESTIONS = listOf(
            "0" to "无安全问题",
            "1" to "我爸爸的出生地",
            "2" to "我妈妈的出生地",
            "3" to "我的小学校名",
            "4" to "我的中学校名",
            "5" to "我最喜欢的运动",
            "6" to "我最喜欢的歌曲",
            "7" to "我最喜欢的电影",
            "8" to "我最喜欢的颜色",
        )
    }
}

data class LoginSubmitResult(
    val success: Boolean,
    val message: String,
    val username: String = "",
    val requireCaptcha: Boolean = false,
    val captchaImageBytes: ByteArray? = null,
    val requireSecurityQuestion: Boolean = false,
)

data class LoginVerifyResult(
    val verified: Boolean,
    val username: String = "",
    val message: String,
    val networkError: Boolean = false,
)

/**
 * 原生草榴 PHPWind 登录客户端：
 * - 复用全局持久化 CookieJar 对应的 [T66yHttpClient]，登录成功后自动持久化 `winduser` 等登录 Cookie；
 * - 支持真实提取验证码 `<img>` URL 与直连拉取；当镜像站 `ck.php` 返回 HTTP 500 时自动尝试离屏同源 WebView 兜底提取；
 * - 若站点验证码服务仍不可用，明确引导使用「Cookie 快捷粘贴登录」兜底。
 */
class T66yAuthClient(
    private val appContext: Context,
    private val httpClient: T66yHttpClient,
    private val cookieJar: PersistentCookieJar,
    private val settingsPreferences: SettingsPreferences,
) {
    @Volatile
    private var lastLoginPageCharset: String = "UTF-8"

    @Volatile
    private var lastCaptchaTemplateUrl: String? = null

    suspend fun probeLoginPage(): LoginProbeResult {
        val baseUrl = httpClient.activeBaseUrl
        val loginUrl = httpClient.buildUrl("login.php", baseUrl)
        val indexReferer = httpClient.buildUrl("index.php", baseUrl)

        val fetch = httpClient.getHtml(loginUrl, referer = indexReferer)
        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            return LoginProbeResult(
                errorMessage = "无法打开登录页：${fetch.diagnostics.errorMessage ?: "HTTP ${fetch.diagnostics.httpStatusCode}"}",
            )
        }
        lastLoginPageCharset = fetch.diagnostics.detectedCharset.ifBlank { "UTF-8" }
        val doc = Jsoup.parse(fetch.html)
        val extractedCaptchaUrl = extractCaptchaImageUrl(doc, baseUrl)
        if (!extractedCaptchaUrl.isNullOrBlank()) {
            lastCaptchaTemplateUrl = extractedCaptchaUrl
        }

        val hasGdcode = doc.selectFirst("input[name=gdcode]") != null ||
            !extractedCaptchaUrl.isNullOrBlank() ||
            fetch.html.contains("ck.php", ignoreCase = true)

        val questionOptions = doc.select("select[name=question] option").mapNotNull { opt ->
            val value = opt.attr("value").trim()
            val label = opt.text().trim()
            if (value.isNotBlank() && label.isNotBlank()) value to label else null
        }.ifEmpty { LoginProbeResult.DEFAULT_SECURITY_QUESTIONS }

        val captchaResult = if (hasGdcode) {
            fetchCaptchaImage(explicitUrl = extractedCaptchaUrl)
        } else {
            null
        }

        return LoginProbeResult(
            requireCaptcha = hasGdcode,
            captchaImageBytes = captchaResult?.imageBytes,
            captchaDiagnostic = captchaResult?.diagnosticMessage,
            requireSecurityQuestion = false,
            securityQuestions = questionOptions,
            detectedCharset = lastLoginPageCharset,
        )
    }

    /**
     * 拉取并校验图形验证码图片：
     * 1. 优先复用与登录完全相同的 `htmlClient`（共享 `PersistentCookieJar`）+ `Referer: ${baseUrl}/login.php`；
     * 2. 若直连返回 HTTP 500 或非图片，尝试离屏同源 WebView 加载 `${baseUrl}/login.php` 提取验证码图片；
     * 3. 若站点验证码服务自身故障，明确引导使用下方「Cookie 粘贴登录」。
     */
    suspend fun fetchCaptchaImage(explicitUrl: String? = null): CaptchaFetchResult {
        val baseUrl = httpClient.activeBaseUrl
        val loginReferer = httpClient.buildUrl("login.php", baseUrl)
        val rawTemplate = explicitUrl?.takeIf { it.isNotBlank() }
            ?: lastCaptchaTemplateUrl?.takeIf { it.isNotBlank() }
            ?: httpClient.buildUrl("ck.php", baseUrl)

        val targetUrl = appendTimestampParam(rawTemplate)
        val res = httpClient.getBinaryWithMeta(targetUrl, referer = loginReferer)
        if (res.isSuccessful && isValidImageBytes(res.bytes)) {
            return CaptchaFetchResult(
                imageBytes = res.bytes,
                imageUrl = targetUrl,
                diagnosticMessage = null,
            )
        }

        // 直连失败（尤其是镜像站 ck.php 返回 HTTP 500）时，尝试同源离屏 WebView 兜底提取
        val wvBytes = fetchCaptchaViaWebView(loginReferer)
        if (wvBytes != null && isValidImageBytes(wvBytes)) {
            return CaptchaFetchResult(
                imageBytes = wvBytes,
                imageUrl = loginReferer,
                diagnosticMessage = null,
            )
        }

        val hint = if (res.httpStatusCode >= 500) {
            "镜像站验证码接口返回 HTTP ${res.httpStatusCode}，请直接使用下方「Cookie 粘贴登录」"
        } else if (!res.isSuccessful) {
            "验证码加载失败（HTTP ${res.httpStatusCode}，Type=${res.contentType.ifBlank { "-" }}），建议使用下方「Cookie 粘贴登录」"
        } else {
            "验证码解码失败（HTTP ${res.httpStatusCode}，Type=${res.contentType.ifBlank { "unknown" }}，大小=${res.bytes.size}B），建议使用下方「Cookie 粘贴登录」"
        }
        return CaptchaFetchResult(
            imageBytes = null,
            imageUrl = targetUrl,
            diagnosticMessage = hint,
        )
    }

    /**
     * Cookie 快捷粘贴登录（彻底绕过镜像站 ck.php HTTP 500）。
     */
    suspend fun importCookieLogin(rawCookie: String): LoginSubmitResult {
        if (rawCookie.isBlank()) {
            return LoginSubmitResult(success = false, message = "请先粘贴浏览器 Cookie 内容")
        }
        val activeHost = httpClient.activeBaseUrl.toHttpUrlOrNull()?.host ?: "t66y.com"
        val res = cookieJar.importRawCookieHeader(rawCookie, domainHost = activeHost)
        if (res.importedCount == 0) {
            return LoginSubmitResult(
                success = false,
                message = "未解析到有效 Cookie 键值对，请确认格式为 name=value; name2=value2",
            )
        }
        val keyList = PersistentCookieJar.prioritizeDisplayCookieNames(res.importedNames, maxCount = 6)
            .joinToString(", ")
        val extra = if (res.hasWindUser) {
            "生效键名：$keyList（跨镜像共享已启用，单版块搜索立即可用）"
        } else {
            "已导入 ${res.importedCount} 项（$keyList；未检测到 winduser，如搜索仍提示未登录请确认已复制登录后的完整 Cookie）"
        }
        return LoginSubmitResult(
            success = true,
            message = "Cookie 导入成功：$extra",
            username = "Cookie ($keyList)",
        )
    }

    suspend fun login(
        username: String,
        password: String,
        question: String = "0",
        answer: String = "",
        gdcode: String = "",
    ): LoginSubmitResult {
        val cleanUser = username.trim()
        if (cleanUser.isBlank() || password.isBlank()) {
            return LoginSubmitResult(success = false, message = "请输入账号和密码")
        }

        val baseUrl = httpClient.activeBaseUrl
        val loginUrl = httpClient.buildUrl("login.php", baseUrl)

        if (gdcode.isBlank()) {
            val probe = probeLoginPage()
            if (probe.requireCaptcha) {
                val diagSuffix = probe.captchaDiagnostic?.let { "（$it）" }.orEmpty()
                return LoginSubmitResult(
                    success = false,
                    message = "站点要求输入图形验证码$diagSuffix",
                    requireCaptcha = true,
                    captchaImageBytes = probe.captchaImageBytes,
                )
            }
        }

        val formCharset = runCatching {
            Charset.forName(lastLoginPageCharset.ifBlank { "UTF-8" })
        }.getOrElse { Charsets.UTF_8 }

        val fields = linkedMapOf(
            "pwuser" to cleanUser,
            "pwpwd" to password,
            "question" to question.ifBlank { "0" },
            "customquest" to "",
            "answer" to answer.trim(),
            "gdcode" to gdcode.trim(),
            "cktime" to "31536000",
            "hideid" to "0",
            "forward" to "",
            "jumpurl" to httpClient.buildUrl("index.php", baseUrl),
            "step" to "2",
            "lgt" to "0",
            "submit" to "登錄",
        )

        val result = httpClient.postFormHtml(
            url = loginUrl,
            formFields = fields,
            formCharset = formCharset,
            referer = loginUrl,
        )
        if (!result.isSuccessful && result.html.isBlank()) {
            return LoginSubmitResult(
                success = false,
                message = "登录请求失败：${result.diagnostics.errorMessage ?: "HTTP ${result.diagnostics.httpStatusCode}"}",
            )
        }

        val html = result.html
        val notice = extractPhpWindNotice(html)
        val isSuccessByText = html.contains("順利登錄") ||
            html.contains("顺利登录") ||
            html.contains("已經登錄") ||
            html.contains("已经登录") ||
            html.contains("登錄成功") ||
            html.contains("登录成功")
        val isSuccessByCookie = cookieJar.hasLoginAuthCookie()

        if (isSuccessByText || isSuccessByCookie) {
            settingsPreferences.saveAuthUsername(cleanUser)
            return LoginSubmitResult(
                success = true,
                message = notice.ifBlank { "登录成功：$cleanUser（全站镜像与单版块搜索已解锁）" },
                username = cleanUser,
            )
        }

        val responseDoc = Jsoup.parse(html)
        val extractedFromResp = extractCaptchaImageUrl(responseDoc, baseUrl)
        if (!extractedFromResp.isNullOrBlank()) {
            lastCaptchaTemplateUrl = extractedFromResp
        }

        val needCaptcha = notice.contains("驗證碼") ||
            notice.contains("验证码") ||
            !extractedFromResp.isNullOrBlank() ||
            html.contains("ck.php", ignoreCase = true) ||
            html.contains("gdcode", ignoreCase = true)

        val needSecurityQuestion = notice.contains("安全問題") ||
            notice.contains("安全问题") ||
            notice.contains("安全提問") ||
            notice.contains("安全提问") ||
            notice.contains("答案")

        val freshCaptcha = if (needCaptcha) {
            fetchCaptchaImage(explicitUrl = extractedFromResp)
        } else {
            null
        }

        val baseMsg = notice.ifBlank { "登录失败（HTTP ${result.diagnostics.httpStatusCode}），请检查账号密码或验证信息" }
        val finalMsg = if (freshCaptcha?.diagnosticMessage != null) {
            "$baseMsg | ${freshCaptcha.diagnosticMessage}"
        } else {
            baseMsg
        }

        return LoginSubmitResult(
            success = false,
            message = finalMsg,
            requireCaptcha = needCaptcha,
            captchaImageBytes = freshCaptcha?.imageBytes,
            requireSecurityQuestion = needSecurityQuestion,
        )
    }

    suspend fun logout() {
        cookieJar.clearSiteCookies()
    }

    /**
     * 真实登录态核验：请求 `${baseUrl}/index.php` 并解析顶部导航栏登录状态。
     * - 若包含 `您尚未 登錄`/`您尚未登录` 或不包含 `退出`，说明 Cookie 与当前 UA 不匹配或凭证已失效；
     * - 若成功检测到 `退出` 链接，提取真实用户名并更新持久化状态。
     */
    suspend fun verifyLoginStatus(baseUrl: String = httpClient.activeBaseUrl): LoginVerifyResult {
        val indexUrl = httpClient.buildUrl("index.php", baseUrl)
        val fetch = httpClient.getHtml(indexUrl)
        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            return LoginVerifyResult(
                verified = false,
                message = "登录态核验请求失败：${fetch.diagnostics.errorMessage ?: "HTTP ${fetch.diagnostics.httpStatusCode}"}",
                networkError = true,
            )
        }

        val doc = Jsoup.parse(fetch.html)
        val quitLink = doc.selectFirst("a[href*=action=quit]")
            ?: doc.select("a").firstOrNull { it.text().trim() == "退出" }
        val topHeaderText = buildString {
            doc.select("div#header, div#menu, div.banner, div.guide, tr.tr2, td.h, .tiptop").forEach {
                append(' ').append(it.text())
            }
            if (isBlank()) {
                append(doc.body()?.text().orEmpty().take(1200))
            }
        }

        val hasNotLoggedInText = topHeaderText.contains("您尚未 登錄") ||
            topHeaderText.contains("您尚未登錄") ||
            topHeaderText.contains("您尚未 登录") ||
            topHeaderText.contains("您尚未登录")
        val hasQuit = quitLink != null || topHeaderText.contains("退出")

        if (hasNotLoggedInText || !hasQuit) {
            return LoginVerifyResult(
                verified = false,
                message = "凭证校验未通过：站点仍识别为未登录（请核对 User-Agent 与 Cookie 来源浏览器一致，或使用内置网页登录）",
            )
        }

        val detectedUsername = extractVerifiedUsername(doc, quitLink)
        if (detectedUsername.isNotBlank()) {
            settingsPreferences.saveAuthUsername(detectedUsername)
            return LoginVerifyResult(
                verified = true,
                username = detectedUsername,
                message = "已登录：$detectedUsername（服务端核验通过）",
            )
        }

        return LoginVerifyResult(
            verified = true,
            username = "",
            message = "已登录（服务端核验通过）",
        )
    }

    private fun extractVerifiedUsername(doc: Document, quitLink: org.jsoup.nodes.Element?): String {
        // 1. 优先从退出链接同一容器内的 u.php / profile.php 链接提取用户名
        val container = quitLink?.parent()
        val ignoredLinkTexts = setOf(
            "退出", "登錄", "登录", "註冊", "注册", "個人資料", "个人资料",
            "控制面板", "短消息", "短信", "我的主題", "我的主题", "收藏", "搜索", "幫助", "帮助",
        )
        if (container != null) {
            val userAnchor = container.select("a[href*=u.php], a[href*=profile.php]").firstOrNull { a ->
                val txt = a.text().trim()
                txt.length in 2..32 && txt !in ignoredLinkTexts
            }
            if (userAnchor != null) return userAnchor.text().trim()

            // 2. 尝试从退出链接前方的纯文本提取（如 `deku | 退出` 或 `歡迎您回來 deku`）
            val containerText = container.text().replace(Regex("""\s+"""), " ").trim()
            Regex("""([^\s|｜\[\]()（）:：]{2,30})\s*[|｜]\s*退出""").find(containerText)
                ?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it !in ignoredLinkTexts }
                ?.let { return it }
            Regex("""(?:歡迎|欢迎|用戶|用户|會員|会员)[^A-Za-z0-9\u4e00-\u9fa5]{0,4}([A-Za-z0-9_\u4e00-\u9fa5-]{2,30})""")
                .find(containerText)
                ?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it !in ignoredLinkTexts }
                ?.let { return it }
        }

        // 3. 全局回退查找 u.php?action=show 链接
        val globalUserLink = doc.select("a[href*=u.php?action=show]").firstOrNull { a ->
            val txt = a.text().trim()
            txt.length in 2..32 && txt !in ignoredLinkTexts
        }
        return globalUserLink?.text()?.trim().orEmpty()
    }

    private fun isValidImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 32) return false
        val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            ?: return false
        bmp.recycle()
        return true
    }

    /**
     * 同源离屏 WebView 兜底：加载 `${baseUrl}/login.php`，等待图片加载完毕后通过同源 Canvas 提取验证码像素，
     * 同时把 WebView 会话 Cookie 回写至 PersistentCookieJar，保证提交验证码时会话一致。
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchCaptchaViaWebView(loginUrl: String): ByteArray? {
        var webView: WebView? = null
        return try {
            withTimeoutOrNull(8_000L) {
                val pageFinished = CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    val wv = WebView(appContext)
                    webView = wv
                    wv.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        loadsImagesAutomatically = true
                        blockNetworkImage = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        userAgentString = NetworkClientFactory.DESKTOP_CHROME_UA
                    }
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            if (!pageFinished.isCompleted) pageFinished.complete(Unit)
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
                    wv.loadUrl(loginUrl)
                }

                pageFinished.await()
                delay(900L)

                val wv = webView ?: return@withTimeoutOrNull null
                val dataUrl = evaluateJsString(
                    wv,
                    """
                    (function(){
                      var imgs = Array.from(document.querySelectorAll('img'));
                      var target = imgs.find(function(img){
                        var s = (img.getAttribute('src') || img.src || '').toLowerCase();
                        return s.indexOf('ck.php') >= 0 || s.indexOf('seccode') >= 0 || s.indexOf('captcha') >= 0 || s.indexOf('code') >= 0;
                      });
                      if (!target || !target.complete || target.naturalWidth <= 0) return '';
                      try {
                        var canvas = document.createElement('canvas');
                        canvas.width = target.naturalWidth;
                        canvas.height = target.naturalHeight;
                        var ctx = canvas.getContext('2d');
                        ctx.drawImage(target, 0, 0);
                        return canvas.toDataURL('image/png');
                      } catch (e) {
                        return '';
                      }
                    })();
                    """.trimIndent(),
                )

                val wvCookie = runCatching { CookieManager.getInstance().getCookie(loginUrl) }.getOrNull()
                if (!wvCookie.isNullOrBlank()) {
                    val host = loginUrl.toHttpUrlOrNull()?.host ?: "t66y.com"
                    // 同步 WebView 会话 Cookie（不覆盖已登录用户名，只静默更新会话键值）
                    syncWebViewSessionCookies(wvCookie, host)
                }

                val prefix = "base64,"
                val idx = dataUrl.indexOf(prefix)
                if (idx >= 0) {
                    val b64 = dataUrl.substring(idx + prefix.length)
                    runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                } else {
                    null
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

    private fun syncWebViewSessionCookies(rawCookie: String, host: String) {
        val url = "https://$host/login.php".toHttpUrlOrNull() ?: return
        val parsed = rawCookie.split(';').mapNotNull { part ->
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) return@mapNotNull null
            val name = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (name.isBlank() || value.isBlank()) return@mapNotNull null
            runCatching {
                okhttp3.Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(host)
                    .path("/")
                    .build()
            }.getOrNull()
        }
        if (parsed.isNotEmpty()) {
            cookieJar.saveFromResponse(url, parsed)
        }
    }

    private suspend fun evaluateJsString(webView: WebView, script: String): String {
        val deferred = CompletableDeferred<String>()
        withContext(Dispatchers.Main) {
            webView.evaluateJavascript(script) { raw ->
                val decoded = if (raw.isNullOrBlank() || raw == "null") {
                    ""
                } else {
                    runCatching { JSONTokener(raw).nextValue()?.toString().orEmpty() }
                        .getOrElse { raw.trim('"') }
                }
                if (!deferred.isCompleted) deferred.complete(decoded)
            }
        }
        return withTimeoutOrNull(2_000L) { deferred.await() }.orEmpty()
    }

    private fun extractCaptchaImageUrl(doc: Document, baseUrl: String): String? {
        val keywords = listOf("ck.php", "seccode", "captcha", "code")
        for (img in doc.select("img[src]")) {
            val rawSrc = img.attr("src").trim()
            if (rawSrc.isBlank()) continue
            val lower = rawSrc.lowercase()
            if (keywords.any { lower.contains(it) }) {
                HtmlParseUtils.resolveUrl(rawSrc, baseUrl)?.let { return it }
            }
        }

        val gdInput = doc.selectFirst("input[name=gdcode]")
        if (gdInput != null) {
            val container = gdInput.closest("tr, div, p, td, form") ?: gdInput.parent()
            val nearImg = container?.selectFirst("img[src]")
            val rawSrc = nearImg?.attr("src")?.trim().orEmpty()
            if (rawSrc.isNotBlank()) {
                HtmlParseUtils.resolveUrl(rawSrc, baseUrl)?.let { return it }
            }
        }
        return null
    }

    private fun appendTimestampParam(url: String): String {
        val ts = System.currentTimeMillis()
        val cleaned = url.replace(Regex("""([?&])(?:nowtime|t|_)=\d+"""), "$1").trimEnd('&', '?')
        val sep = if (cleaned.contains('?')) "&" else "?"
        return "${cleaned}${sep}nowtime=$ts"
    }

    private fun extractPhpWindNotice(html: String): String {
        if (html.isBlank()) return ""
        val doc = Jsoup.parse(html)
        val candidates = listOf(
            doc.selectFirst("td.f_one center"),
            doc.selectFirst("div.f_one"),
            doc.selectFirst("td.f_one"),
            doc.selectFirst("div.t table tr.tr3 td"),
            doc.selectFirst("center"),
        )
        for (el in candidates) {
            val text = el?.text()
                ?.replace(Regex("""\s+"""), " ")
                ?.trim()
                .orEmpty()
            if (text.length in 4..240 && !text.contains("Powered by")) {
                return text
            }
        }
        return ""
    }
}
