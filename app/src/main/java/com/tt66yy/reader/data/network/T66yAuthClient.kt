package com.tt66yy.reader.data.network

import android.graphics.BitmapFactory
import com.tt66yy.reader.data.local.SettingsPreferences
import com.tt66yy.reader.data.parser.HtmlParseUtils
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

/**
 * 原生草榴 PHPWind 登录客户端：
 * - 复用全局持久化 CookieJar 对应的 [T66yHttpClient]，登录成功后自动持久化 `winduser` 等登录 Cookie；
 * - 请求 `${baseUrl}/login.php`（带 `Referer: ${baseUrl}/index.php`）真实提取验证码 `<img>` URL，
 *   并在需要验证码时自动拉取 + 用 [BitmapFactory.decodeByteArray] 校验有效图片；
 * - 若验证码拉取或解码失败，返回 HTTP 状态码与 Content-Type 诊断信息便于排查。
 */
class T66yAuthClient(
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
     * - 复用与登录完全相同的 `htmlClient`（共享 `PersistentCookieJar`）；
     * - 显式携带 `Referer: ${baseUrl}/login.php` 与 `Accept: image/...`；
     * - 使用 [BitmapFactory.decodeByteArray] 验证有效图片，解码失败时返回 HTTP 状态码与 Content-Type。
     */
    suspend fun fetchCaptchaImage(explicitUrl: String? = null): CaptchaFetchResult {
        val baseUrl = httpClient.activeBaseUrl
        val loginReferer = httpClient.buildUrl("login.php", baseUrl)
        val rawTemplate = explicitUrl?.takeIf { it.isNotBlank() }
            ?: lastCaptchaTemplateUrl?.takeIf { it.isNotBlank() }
            ?: httpClient.buildUrl("ck.php", baseUrl)

        val targetUrl = appendTimestampParam(rawTemplate)
        val res = httpClient.getBinaryWithMeta(targetUrl, referer = loginReferer)
        if (!res.isSuccessful) {
            return CaptchaFetchResult(
                imageBytes = null,
                imageUrl = targetUrl,
                diagnosticMessage = "验证码加载失败（HTTP ${res.httpStatusCode}，Type=${res.contentType.ifBlank { "-" }}，${res.errorMessage ?: "请求异常"}）",
            )
        }

        val decodedBitmap = runCatching {
            BitmapFactory.decodeByteArray(res.bytes, 0, res.bytes.size)
        }.getOrNull()

        if (decodedBitmap == null) {
            return CaptchaFetchResult(
                imageBytes = null,
                imageUrl = targetUrl,
                diagnosticMessage = "验证码解码失败（HTTP ${res.httpStatusCode}，Type=${res.contentType.ifBlank { "unknown" }}，大小=${res.bytes.size}B）",
            )
        }
        decodedBitmap.recycle()

        return CaptchaFetchResult(
            imageBytes = res.bytes,
            imageUrl = targetUrl,
            diagnosticMessage = null,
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

        // 若未输入验证码，先探测 login.php 是否要求验证码并自动拉取首张验证码图
        if (gdcode.isBlank()) {
            val probe = probeLoginPage()
            if (probe.requireCaptcha) {
                val diagSuffix = probe.captchaDiagnostic?.let { "（$it）" }.orEmpty()
                return LoginSubmitResult(
                    success = false,
                    message = "站点要求输入图形验证码，请填写后重试$diagSuffix",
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
     * 使用 Jsoup 从登录页 HTML 中真实提取验证码 `<img>` URL：
     * 1. 优先匹配 `src` 包含 `ck.php` / `code` / `captcha` / `seccode` 的 `<img>`；
     * 2. 其次查找位于 `input[name=gdcode]` 同行/父容器附近的 `<img>`；
     * 3. 自动补全为当前域名完整 URL。
     */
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
