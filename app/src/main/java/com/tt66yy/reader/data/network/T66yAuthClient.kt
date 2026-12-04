package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.SettingsPreferences
import org.jsoup.Jsoup
import java.nio.charset.Charset

data class LoginProbeResult(
    val requireCaptcha: Boolean = false,
    val captchaImageBytes: ByteArray? = null,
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
 * - 复用全局持久化 CookieJar 对应的 [T66yHttpClient]，登录成功后自动持久化 `winduser` 等登录 Cookie，
 *   全站镜像切换与单版块 `search.php` 搜索立即生效；
 * - 支持自动探测并拉取图形验证码（`ck.php`）与安全提问；
 * - 登录失败时提取 PHPWind 完整中文提示原文返回。
 */
class T66yAuthClient(
    private val httpClient: T66yHttpClient,
    private val cookieJar: PersistentCookieJar,
    private val settingsPreferences: SettingsPreferences,
) {
    @Volatile
    private var lastLoginPageCharset: String = "UTF-8"

    suspend fun probeLoginPage(): LoginProbeResult {
        val loginUrl = httpClient.buildUrl("login.php")
        val fetch = httpClient.getHtml(loginUrl)
        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            return LoginProbeResult(
                errorMessage = "无法打开登录页：${fetch.diagnostics.errorMessage ?: "HTTP ${fetch.diagnostics.httpStatusCode}"}",
            )
        }
        lastLoginPageCharset = fetch.diagnostics.detectedCharset.ifBlank { "UTF-8" }
        val doc = Jsoup.parse(fetch.html)
        val hasGdcode = doc.selectFirst("input[name=gdcode]") != null ||
            fetch.html.contains("ck.php", ignoreCase = true)

        val questionOptions = doc.select("select[name=question] option").mapNotNull { opt ->
            val value = opt.attr("value").trim()
            val label = opt.text().trim()
            if (value.isNotBlank() && label.isNotBlank()) value to label else null
        }.ifEmpty { LoginProbeResult.DEFAULT_SECURITY_QUESTIONS }

        val captchaBytes = if (hasGdcode) fetchCaptchaBytes(loginUrl) else null
        return LoginProbeResult(
            requireCaptcha = hasGdcode,
            captchaImageBytes = captchaBytes,
            requireSecurityQuestion = false,
            securityQuestions = questionOptions,
            detectedCharset = lastLoginPageCharset,
        )
    }

    suspend fun refreshCaptcha(): Result<ByteArray> {
        val loginUrl = httpClient.buildUrl("login.php")
        val ckUrl = httpClient.buildUrl("ck.php?nowtime=${System.currentTimeMillis()}")
        return httpClient.getBytes(ckUrl, referer = loginUrl)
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

        val loginUrl = httpClient.buildUrl("login.php")
        // 若尚未探测过编码，先轻探测一次以获取会话 Cookie 与页面编码
        val probe = probeLoginPage()
        if (probe.requireCaptcha && gdcode.isBlank()) {
            return LoginSubmitResult(
                success = false,
                message = "站点要求输入图形验证码，请填写后重试",
                requireCaptcha = true,
                captchaImageBytes = probe.captchaImageBytes,
            )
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
            "jumpurl" to httpClient.buildUrl("index.php"),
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

        val needCaptcha = notice.contains("驗證碼") ||
            notice.contains("验证码") ||
            html.contains("ck.php", ignoreCase = true)
        val needSecurityQuestion = notice.contains("安全問題") ||
            notice.contains("安全问题") ||
            notice.contains("安全提問") ||
            notice.contains("安全提问") ||
            notice.contains("答案")
        val freshCaptcha = if (needCaptcha) fetchCaptchaBytes(loginUrl) else null

        return LoginSubmitResult(
            success = false,
            message = notice.ifBlank { "登录失败（HTTP ${result.diagnostics.httpStatusCode}），请检查账号密码或验证信息" },
            requireCaptcha = needCaptcha,
            captchaImageBytes = freshCaptcha,
            requireSecurityQuestion = needSecurityQuestion,
        )
    }

    suspend fun logout() {
        cookieJar.clearSiteCookies()
    }

    private suspend fun fetchCaptchaBytes(referer: String): ByteArray? {
        val ckUrl = httpClient.buildUrl("ck.php?nowtime=${System.currentTimeMillis()}")
        return httpClient.getBytes(ckUrl, referer = referer).getOrNull()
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
