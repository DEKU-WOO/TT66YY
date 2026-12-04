package com.tt66yy.reader.data.network

import com.tt66yy.reader.data.local.PersistedCookie
import com.tt66yy.reader.data.local.SettingsPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * 持久化登录态 CookieJar：
 * - 站内登录态 Cookie（如 `winduser` 等）持久化至 DataStore，并在主站与所有动态镜像域名间自动共享；
 * - 外部非站点域名仅按 host 内存级保存；
 * - 对所有站点域名默认注入 `ismobile=no`，确保服务端稳定返回桌面版 PHPWind HTML。
 */
class PersistentCookieJar(
    private val settingsPreferences: SettingsPreferences,
    private val isSiteHost: (String) -> Boolean,
) : CookieJar {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 站内共享 Cookie（key = cookie name） */
    private val siteCookies = ConcurrentHashMap<String, PersistedCookie>()

    /** 非站内域名的临时内存 Cookie（key = host） */
    private val externalCookies = ConcurrentHashMap<String, MutableList<Cookie>>()

    init {
        scope.launch {
            val saved = settingsPreferences.loadAuthCookies()
            val now = System.currentTimeMillis()
            saved.filter { it.expiresAt > now }.forEach { pc ->
                siteCookies[pc.name] = pc
            }
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val host = url.host.lowercase()
        val now = System.currentTimeMillis()

        if (isSiteHost(host)) {
            var changed = false
            for (c in cookies) {
                if (c.expiresAt <= now || c.value.equals("deleted", ignoreCase = true)) {
                    if (siteCookies.remove(c.name) != null) {
                        changed = true
                    }
                } else {
                    val persisted = PersistedCookie(
                        name = c.name,
                        value = c.value,
                        path = c.path.ifBlank { "/" },
                        expiresAt = c.expiresAt,
                        secure = c.secure,
                        httpOnly = c.httpOnly,
                    )
                    siteCookies[c.name] = persisted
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
        val host = url.host.lowercase()
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()

        if (isSiteHost(host)) {
            val expiredNames = mutableListOf<String>()
            for ((name, pc) in siteCookies) {
                if (pc.expiresAt <= now) {
                    expiredNames.add(name)
                } else {
                    val builder = Cookie.Builder()
                        .name(pc.name)
                        .value(pc.value)
                        .domain(host)
                        .path(pc.path.ifBlank { "/" })
                        .expiresAt(pc.expiresAt)
                    if (pc.secure && url.isHttps) builder.secure()
                    if (pc.httpOnly) builder.httpOnly()
                    result.add(builder.build())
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
        val now = System.currentTimeMillis()
        return siteCookies.values.any {
            it.expiresAt > now &&
                it.value.isNotBlank() &&
                (it.name.contains("winduser", ignoreCase = true) ||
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
     * - 按 `;` 分割 `name=value`，跳过 `path`/`domain`/`expires`/`max-age`/`secure`/`httponly`/`samesite` 等属性；
     * - 批量写入站内共享 Cookie 池并持久化到 DataStore，同时兼容当前激活镜像域名及 `t66y.com`；
     * - 若包含 `winduser` 或有效键值对，自动标记为已登录状态。
     */
    suspend fun importRawCookieHeader(
        rawCookie: String,
        @Suppress("UNUSED_PARAMETER") domainHost: String = "t66y.com",
    ): CookieImportResult {
        val cleaned = rawCookie
            .trim()
            .removePrefix("Cookie:")
            .removePrefix("cookie:")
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
            val value = trimmed.substring(eqIdx + 1).trim()
            if (name.isBlank() || value.isBlank()) return@forEach
            if (name.lowercase() in IGNORED_COOKIE_ATTRIBUTES) return@forEach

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

        if (importedNames.isNotEmpty()) {
            settingsPreferences.saveAuthCookies(siteCookies.values.toList())
            val label = if (hasWindUser) "Cookie登录(winduser)" else "Cookie登录(${importedNames.size}项)"
            settingsPreferences.saveAuthUsername(label)
        }

        return CookieImportResult(
            importedCount = importedNames.size,
            hasWindUser = hasWindUser,
            importedNames = importedNames,
        )
    }

    suspend fun clearSiteCookies() {
        siteCookies.clear()
        settingsPreferences.clearAuthSession()
    }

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
    }
}
