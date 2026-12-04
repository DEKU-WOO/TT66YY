package com.tt66yy.reader.data.network

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * 内存级 CookieJar（预留阶段五登录态）：
 * - 按 host 维护会话 Cookie；
 * - 默认向当前主域名及镜像站注入 `ismobile=no`，确保服务端稳定返回桌面版 PHPWind HTML。
 */
class InMemoryCookieJar(
    private val isSiteHost: (String) -> Boolean,
) : CookieJar {
    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val host = url.host.lowercase()
        val list = cookieStore.computeIfAbsent(host) { mutableListOf() }
        synchronized(list) {
            for (newCookie in cookies) {
                list.removeAll { it.name == newCookie.name && it.path == newCookie.path }
                if (newCookie.expiresAt > System.currentTimeMillis()) {
                    list.add(newCookie)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val host = url.host.lowercase()
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()

        val stored = cookieStore[host]
        if (stored != null) {
            synchronized(stored) {
                stored.removeAll { it.expiresAt <= now }
                result.addAll(stored.filter { it.matches(url) })
            }
        }

        if (isSiteHost(host) && result.none { it.name.equals("ismobile", ignoreCase = true) }) {
            result.add(
                Cookie.Builder()
                    .name("ismobile")
                    .value("no")
                    .domain(host)
                    .path("/")
                    .build(),
            )
        }
        return result
    }

    fun clearAll() {
        cookieStore.clear()
    }
}
