package com.tt66yy.reader.data.model

/**
 * 番号搜索（`search.php?action=hash`）单条资源结果。
 */
data class HashSearchItem(
    val title: String,
    val rmdownUrl: String,
    val hash: String,
    val magnetUrl: String,
    val downloads: String? = null,
    val postTime: String? = null,
    val uniqueKey: String,
)

/**
 * 番号搜索结果。
 */
data class HashSearchResult(
    val items: List<HashSearchItem>,
    val siteNotice: String? = null,
    val diagnostic: String = "",
)

/**
 * 动态探测并缓存的 `search.php?action=hash` 表单元数据。
 */
data class HashSearchFormSchema(
    val actionUrl: String,
    val method: String,
    val keywordField: String,
    val hiddenFields: Map<String, String>,
    val submitField: Pair<String, String>?,
    val formCharsetName: String = "UTF-8",
)
