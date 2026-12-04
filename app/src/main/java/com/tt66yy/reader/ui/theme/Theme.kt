package com.tt66yy.reader.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

private val DreamyPurpleLightColorScheme: ColorScheme = lightColorScheme(
    primary = DreamyPurplePalette.BrandPrimary,
    onPrimary = Color.White,
    primaryContainer = DreamyPurplePalette.LightPrimaryContainer,
    onPrimaryContainer = DreamyPurplePalette.LightHighlight,
    secondary = DreamyPurplePalette.LightHighlight,
    onSecondary = Color.White,
    secondaryContainer = DreamyPurplePalette.LightSurfaceContainerHigh,
    onSecondaryContainer = DreamyPurplePalette.LightOnSurface,
    tertiary = DreamyPurplePalette.LightHighlight,
    onTertiary = Color.White,
    tertiaryContainer = DreamyPurplePalette.LightSurfaceContainerHigh,
    onTertiaryContainer = DreamyPurplePalette.LightHighlight,
    background = DreamyPurplePalette.LightBackground,
    onBackground = DreamyPurplePalette.LightOnSurface,
    surface = DreamyPurplePalette.LightBackground,
    onSurface = DreamyPurplePalette.LightOnSurface,
    surfaceVariant = DreamyPurplePalette.LightSurfaceContainerHigh,
    onSurfaceVariant = DreamyPurplePalette.LightOnSurfaceSecondary,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = DreamyPurplePalette.LightSurfaceContainerLow,
    surfaceContainer = DreamyPurplePalette.LightSurfaceCard,
    surfaceContainerHigh = DreamyPurplePalette.LightSurfaceContainerHigh,
    surfaceContainerHighest = DreamyPurplePalette.LightSurfaceContainerHighest,
    outline = DreamyPurplePalette.LightOnSurfaceSecondary,
    outlineVariant = DreamyPurplePalette.LightDivider,
)

private val DreamyPurpleDarkColorScheme: ColorScheme = darkColorScheme(
    primary = DreamyPurplePalette.DarkHighlight,
    onPrimary = DreamyPurplePalette.DarkOnPrimary,
    primaryContainer = DreamyPurplePalette.DarkPrimaryContainer,
    onPrimaryContainer = DreamyPurplePalette.DarkHighlight,
    secondary = DreamyPurplePalette.BrandPrimary,
    onSecondary = Color.White,
    secondaryContainer = DreamyPurplePalette.DarkSurfaceContainerHigh,
    onSecondaryContainer = DreamyPurplePalette.DarkOnSurface,
    tertiary = DreamyPurplePalette.DarkHighlight,
    onTertiary = DreamyPurplePalette.DarkOnPrimary,
    tertiaryContainer = DreamyPurplePalette.DarkSurfaceContainerHigh,
    onTertiaryContainer = DreamyPurplePalette.DarkHighlight,
    background = DreamyPurplePalette.DarkBackground,
    onBackground = DreamyPurplePalette.DarkOnSurface,
    surface = DreamyPurplePalette.DarkBackground,
    onSurface = DreamyPurplePalette.DarkOnSurface,
    surfaceVariant = DreamyPurplePalette.DarkSurfaceContainerHigh,
    onSurfaceVariant = DreamyPurplePalette.DarkOnSurfaceSecondary,
    surfaceContainerLowest = DreamyPurplePalette.DarkBackground,
    surfaceContainerLow = DreamyPurplePalette.DarkSurfaceContainerLow,
    surfaceContainer = DreamyPurplePalette.DarkSurfaceCard,
    surfaceContainerHigh = DreamyPurplePalette.DarkSurfaceContainerHigh,
    surfaceContainerHighest = DreamyPurplePalette.DarkSurfaceContainerHighest,
    outline = DreamyPurplePalette.DarkOnSurfaceSecondary,
    outlineVariant = DreamyPurplePalette.DarkDivider,
)

@Composable
fun resolveDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * TT66YY 梦幻紫 Material 3 主题。
 * 禁用系统动态壁纸取色（Dynamic Color），确保在所有设备上始终呈现纯正梦幻紫视觉。
 */
@Composable
fun TT66YYTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val useDarkTheme = resolveDarkTheme(themeMode)
    val colorScheme = if (useDarkTheme) {
        DreamyPurpleDarkColorScheme
    } else {
        DreamyPurpleLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = TT66YYTypography,
        content = content,
    )
}
