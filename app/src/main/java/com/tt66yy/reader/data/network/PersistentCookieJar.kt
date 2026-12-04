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
}
