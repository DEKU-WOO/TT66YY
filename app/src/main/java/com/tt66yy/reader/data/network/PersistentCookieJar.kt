package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.PersistedCookie
import com.tt66yy.reader.data.local.SettingsPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全镜像域通用持久化登录态 CookieJar：
 * - 持久化存储的全局登录 Cookie 键值对（如 `227c9_winduser`、`227c9_groupid`、`PHPSESSID` 等）
 *   不再死锁在单一 host 下，而是在 `loadForRequest(url)` 时动态绑定当前请求的 `url.host`（`.domain(url.host).path("/")`），
 *   确保在主站 `t66y.com` 及任何动态抓取的 `cf.*` 镜像域名上都能无缝共享登录态；
 * - 默认注入 `ismobile=no`，确保服务端稳定返回桌面版 PHPWind HTML。
 */
class PersistentCookieJar(
    private val settingsPreferences: SettingsPreferences,
    private val isSiteHost: (String) -> Boolean,
) : CookieJar {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadedFromDisk = AtomicBoolean(false)

    /** 全站主域与所有动态镜像共享的持久化 Cookie 池（key = cookie name） */
    private val siteCookies = ConcurrentHashMap<String, PersistedCookie>()

    /** 非站内域名的临时内存 Cookie（key = host） */
    private val externalCookies = ConcurrentHashMap<String, MutableList<Cookie>>()

    init {
        scope.launch {
            ensureLoaded()
        }
    }

    private fun ensureLoaded() {
        if (loadedFromDisk.compareAndSet(false, true)) {
            val saved = runCatching {
                runBlocking { settingsPreferences.loadAuthCookies() }
            }.getOrDefault(emptyList())
            val now = System.currentTimeMillis()
            saved.filter { it.expiresAt > now && isValidCookieName(it.name) }.forEach { pc ->
                siteCookies.putIfAbsent(pc.name, pc)
            }
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        ensureLoaded()
        val host = url.host.lowercase()
        val now = System.currentTimeMillis()

        if (isSiteHost(host)) {
            var changed = false
            for (c in cookies) {
                if (!isValidCookieName(c.name)) continue
                if (c.expiresAt <= now || c.value.equals("deleted", ignoreCase = true)) {
                    if (siteCookies.remove(c.name) != null) {
                        changed = true
                    }
                } else {
                    val cleanVal = sanitizeCookieValue(c.value)
                    if (cleanVal.isEmpty()) continue
                    val persisted = PersistedCookie(
                        name = c.name.trim(),
                        value = cleanVal,
                        path = "/",
                        expiresAt = c.expiresAt,
                        secure = false,
                        httpOnly = c.httpOnly,
                    )
                    siteCookies[persisted.name] = persisted
                    changed = true
                }
            }
            if (changed) {
                persistSiteCookiesAsync()
            }
        } else {
            val list = externalCookies.computeIfAbsent(host) { mutableListOf() }
            synchronized(list) {
                for (newCookie in cookies) {
                    list.removeAll { it.name == newCookie.name && it.path == newCookie.path }
                    if (newCookie.expiresAt > now) {
                        list.add(newCookie)
                    }
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        ensureLoaded()
        val host = url.host.lowercase()
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()

        if (isSiteHost(host)) {
            val expiredNames = mutableListOf<String>()
            for ((name, pc) in siteCookies) {
                if (pc.expiresAt <= now) {
                    expiredNames.add(name)
                } else {
                    val built = runCatching {
                        Cookie.Builder()
                            .name(pc.name)
                            .value(sanitizeCookieValue(pc.value))
                            .domain(host)
                            .path("/")
                            .expiresAt(pc.expiresAt)
                            .apply {
                                if (pc.httpOnly) httpOnly()
                            }
                            .build()
                    }.getOrNull()
                    if (built != null) {
                        result.add(built)
                    }
                }
            }
            if (expiredNames.isNotEmpty()) {
                expiredNames.forEach { siteCookies.remove(it) }
                persistSiteCookiesAsync()
            }

            if (result.none { it.name.equals("ismobile", ignoreCase = true) }) {
                result.add(
                    Cookie.Builder()
                        .name("ismobile")
                        .value("no")
                        .domain(host)
                        .path("/")
                        .build(),
                )
            }
        } else {
            val stored = externalCookies[host]
            if (stored != null) {
                synchronized(stored) {
                    stored.removeAll { it.expiresAt <= now }
                    result.addAll(stored.filter { it.matches(url) })
                }
            }
        }
        return result
    }

    fun hasLoginAuthCookie(): Boolean {
        ensureLoaded()
        val now = System.currentTimeMillis()
        return siteCookies.values.any {
            it.expiresAt > now &&
                it.value.isNotBlank() &&
                (it.name.contains("winduser", ignoreCase = true) ||
                    it.name.contains("groupid", ignoreCase = true) ||
                    it.name.contains("ol_offset", ignoreCase = true))
        }
    }

    data class CookieImportResult(
        val importedCount: Int,
        val hasWindUser: Boolean,
        val importedNames: List<String>,
    )

    /**
     * 解析并导入用户从浏览器复制的整串 Cookie 请求头（支持带或不带 `Cookie:` 前缀）：
     * - 去除开头可能误带入的 `Cookie:`（忽略大小写），替换 `\r`/`\n` 为空格，按 `;` 拆分后逐段 `trim()`；
     * - 过滤 `path`/`domain`/`expires`/`max-age`/`secure`/`httponly`/`samesite` 等属性关键词；
     * - 校验 `name` 非空且不含空白/控制字符，清洗 `value` 首尾空白与控制字符，写入全镜像通用持久化 Cookie 池。
     */
    suspend fun importRawCookieHeader(
        rawCookie: String,
        @Suppress("UNUSED_PARAMETER") domainHost: String = "t66y.com",
    ): CookieImportResult {
        ensureLoaded()
        val cleaned = rawCookie
            .trim()
            .replace(Regex("""^cookie\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .replace("\r", " ")
            .replace("\n", " ")
            .trim()
        if (cleaned.isBlank()) {
            return CookieImportResult(0, false, emptyList())
        }

        val oneYearLater = System.currentTimeMillis() + 365L * 24L * 60L * 60L * 1000L
        val importedNames = mutableListOf<String>()
        var hasWindUser = false

        cleaned.split(';').forEach { part ->
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) return@forEach

            val name = trimmed.substring(0, eqIdx).trim()
            val value = sanitizeCookieValue(trimmed.substring(eqIdx + 1))
            if (!isValidCookieName(name) || value.isBlank()) return@forEach
            if (name.lowercase() in IGNORED_COOKIE_ATTRIBUTES) return@forEach

            // 用 OkHttp Cookie.Builder 预校验合法性，确保后续每次 loadForRequest 100% 可注入
            val validCheck = runCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain("t66y.com")
                    .path("/")
                    .expiresAt(oneYearLater)
                    .build()
            }.isSuccess
            if (!validCheck) return@forEach

            val persisted = PersistedCookie(
                name = name,
                value = value,
                path = "/",
                expiresAt = oneYearLater,
                secure = false,
                httpOnly = false,
            )
            siteCookies[name] = persisted
            importedNames.add(name)
            if (name.contains("winduser", ignoreCase = true)) {
                hasWindUser = true
            }
        }

        val distinctNames = importedNames.distinct()
        if (distinctNames.isNotEmpty()) {
            settingsPreferences.saveAuthCookies(siteCookies.values.toList())
            val previewKeys = prioritizeDisplayCookieNames(siteCookies.keys.toList()).joinToString(", ")
            settingsPreferences.saveAuthUsername("Cookie ($previewKeys)")
        }

        return CookieImportResult(
            importedCount = distinctNames.size,
            hasWindUser = hasWindUser,
            importedNames = distinctNames,
        )
    }

    suspend fun clearSiteCookies() {
        siteCookies.clear()
        settingsPreferences.clearAuthSession()
    }

    private fun isValidCookieName(name: String): Boolean {
        if (name.isBlank()) return false
        return name.all { ch -> ch.code in 0x21..0x7E && ch != ';' && ch != '=' }
    }

    private fun sanitizeCookieValue(raw: String): String =
        raw.trim().filter { ch -> ch.code >= 0x20 && ch.code != 0x7F && ch != ';' }

    private fun persistSiteCookiesAsync() {
        val snapshot = siteCookies.values.toList()
        scope.launch {
            runCatching {
                settingsPreferences.saveAuthCookies(snapshot)
            }
        }
    }

    companion object {
        private val IGNORED_COOKIE_ATTRIBUTES = setOf(
            "path",
            "domain",
            "expires",
            "max-age",
            "secure",
            "httponly",
            "samesite",
            "priority",
            "partitioned",
        )

        fun prioritizeDisplayCookieNames(names: List<String>, maxCount: Int = 4): List<String> {
            val priority = listOf("winduser", "groupid", "phpsessid", "lastvisit")
            val sorted = names.distinct().sortedBy { n ->
                val lower = n.lowercase()
                val idx = priority.indexOfFirst { lower.contains(it) }
                if (idx >= 0) idx else priority.size
            }
            return sorted.take(maxCount)
        }
    }
}
