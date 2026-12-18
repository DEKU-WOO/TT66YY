package com.tt66yy.reader.data.update

enum class UpdateMirrorOption(
    val id: String,
    val label: String,
    val defaultPrefix: String,
) {
    GHFAST("ghfast", "GHFast", "https://ghfast.top/"),
    GH_PROXY("gh_proxy", "GH-Proxy", "https://gh-proxy.com/"),
    GHPROXY_NET("ghproxy_net", "GHProxy-Net", "https://mirror.ghproxy.com/"),
    CUSTOM("custom", "自定义源", ""),
    ;

    companion object {
        fun fromId(id: String?): UpdateMirrorOption =
            entries.firstOrNull { it.id == id } ?: GHFAST
    }
}

data class UpdateConfig(
    val autoCheckUpdate: Boolean = true,
    val useMirror: Boolean = true,
    val selectedMirror: UpdateMirrorOption = UpdateMirrorOption.GHFAST,
    val customMirrorPrefix: String = "",
) {
    fun effectiveMirrorPrefix(): String {
        val raw = when (selectedMirror) {
            UpdateMirrorOption.CUSTOM -> customMirrorPrefix.trim()
            else -> selectedMirror.defaultPrefix
        }
        if (raw.isBlank()) return ""
        val withScheme = if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        ) {
            raw
        } else {
            "https://$raw"
        }
        return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
    }

    fun activeMirrorDisplayName(): String {
        if (!useMirror) return "直连 GitHub"
        return when (selectedMirror) {
            UpdateMirrorOption.CUSTOM -> {
                val prefix = effectiveMirrorPrefix()
                if (prefix.isBlank()) "自定义源（未配置）" else "自定义源 ($prefix)"
            }

            else -> selectedMirror.label
        }
    }
}
