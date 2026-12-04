package com.tt66yy.reader.data.network

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * HTML 字节流解码结果。
 */
data class DecodedHtml(
    val text: String,
    val charsetName: String,
    val source: String,
)

/**
 * GBK / GB18030 / UTF-8 智能网页编码解码器。
 *
 * 严格遵循优先级：
 * 1. HTTP Content-Type Header 中的 charset；
 * 2. 截取前 4096 字节用 ASCII 正则匹配 `<meta ... charset=...>`；
 * 3. 严格 UTF-8 校验（CodingErrorAction.REPORT），合法则 UTF-8，否则回退 GB18030。
 *
 * 凡识别为 gbk / gb2312 统一映射为 GB18030，避免繁体生僻字乱码。
 */
object HtmlCharsetDecoder {
    private val headerCharsetRegex = Regex(
        pattern = """charset\s*=\s*["']?([a-zA-Z0-9._-]+)""",
        option = RegexOption.IGNORE_CASE,
    )

    private val metaCharsetRegex = Regex(
        pattern = """<meta\b[^>]*\bcharset\s*=\s*["']?([a-zA-Z0-9._-]+)""",
        option = RegexOption.IGNORE_CASE,
    )

    private val gb18030Charset: Charset = Charset.forName("GB18030")

    fun decode(bytes: ByteArray, contentTypeHeader: String?): DecodedHtml {
        if (bytes.isEmpty()) {
            return DecodedHtml(text = "", charsetName = "UTF-8", source = "empty")
        }

        // 1. Content-Type Header
        val headerCharset = contentTypeHeader
            ?.let { headerCharsetRegex.find(it)?.groupValues?.getOrNull(1) }
            ?.let { resolveCharset(it) }
        if (headerCharset != null) {
            return DecodedHtml(
                text = String(bytes, headerCharset),
                charsetName = headerCharset.name(),
                source = "http-header",
            )
        }

        // 2. HTML <meta charset> (仅扫描前 4096 字节)
        val headLength = minOf(bytes.size, 4096)
        val headAscii = String(bytes, 0, headLength, StandardCharsets.US_ASCII)
        val metaCharset = metaCharsetRegex.find(headAscii)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { resolveCharset(it) }
        if (metaCharset != null) {
            return DecodedHtml(
                text = String(bytes, metaCharset),
                charsetName = metaCharset.name(),
                source = "meta-tag",
            )
        }

        // 3. 严格 UTF-8 校验，不合法则回退 GB18030
        return if (isValidStrictUtf8(bytes)) {
            DecodedHtml(
                text = String(bytes, StandardCharsets.UTF_8),
                charsetName = "UTF-8",
                source = "utf8-strict-probe",
            )
        } else {
            DecodedHtml(
                text = String(bytes, gb18030Charset),
                charsetName = gb18030Charset.name(),
                source = "gb18030-fallback",
            )
        }
    }

    /**
     * 规范化字符集名称：gbk / gb2312 / gb_2312 等统一使用 GB18030。
     */
    fun resolveCharset(rawName: String): Charset? {
        val cleaned = rawName.trim().lowercase()
        if (cleaned.isBlank()) return null
        return when {
            cleaned == "gbk" ||
                cleaned == "gb2312" ||
                cleaned == "gb_2312" ||
                cleaned == "gb_2312-80" ||
                cleaned == "gb18030" ||
                cleaned == "x-gbk" -> gb18030Charset

            cleaned == "utf8" || cleaned == "utf-8" -> StandardCharsets.UTF_8

            else -> runCatching { Charset.forName(rawName.trim()) }.getOrNull()
        }
    }

    private fun isValidStrictUtf8(bytes: ByteArray): Boolean {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: Exception) {
            false
        }
    }
}
