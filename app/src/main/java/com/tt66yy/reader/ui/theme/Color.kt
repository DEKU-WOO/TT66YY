package com.tt66yy.reader.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 梦幻紫（Dreamy Purple）双色色板：
 * - 浅色模式：极淡薰衣草紫白底 (#F7F4FA) + 纯白卡片 (#FFFFFF) + 明快饱和梦幻紫主色 (#AF52DE)
 * - 深色模式：深邃暮夜暗紫灰底 (#181222) + 深暮紫卡片 (#251D33) + 柔和淡紫主色 (#D277FF)
 */
object DreamyPurplePalette {
    // 品牌核心紫
    val BrandPrimary = Color(0xFFAF52DE)
    val LightHighlight = Color(0xFF892EC0)
    val DarkHighlight = Color(0xFFD277FF)

    // 浅色模式（薰衣草紫白氛围）
    val LightBackground = Color(0xFFF7F4FA)
    val LightSurfaceCard = Color(0xFFFFFFFF)
    val LightSurfaceContainerLow = Color(0xFFF2ECF8)
    val LightSurfaceContainerHigh = Color(0xFFEFE5F8)
    val LightSurfaceContainerHighest = Color(0xFFE2D6EC)
    val LightPrimaryContainer = Color(0xFFEFE5F8)
    val LightOnSurface = Color(0xFF1D1524)
    val LightOnSurfaceSecondary = Color(0xFF685B73)
    val LightDivider = Color(0xFFE2D6EC)

    // 深色模式（暮夜暗紫灰氛围）
    val DarkBackground = Color(0xFF181222)
    val DarkSurfaceContainerLow = Color(0xFF1F182B)
    val DarkSurfaceCard = Color(0xFF251D33)
    val DarkSurfaceContainerHigh = Color(0xFF312642)
    val DarkSurfaceContainerHighest = Color(0xFF3B2E4F)
    val DarkPrimaryContainer = Color(0xFF3A1F4D)
    val DarkOnPrimary = Color(0xFF2D0A40)
    val DarkOnSurface = Color(0xFFF3EDF7)
    val DarkOnSurfaceSecondary = Color(0xFFB2A4C6)
    val DarkDivider = Color(0xFF43355A)
}
