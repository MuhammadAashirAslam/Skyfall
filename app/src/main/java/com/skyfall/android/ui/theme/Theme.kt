package com.skyfall.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.skyfall.android.data.SkyfallSettings

/**
 * Fixed dark obsidian tokens preserved for the floating Dynamic Island overlay,
 * which sits over third-party apps regardless of app theme.
 */
object SkyfallColors {
    val CanvasBg = Color(0xFF0A0A0B)
    val PillBg = Color(0xFF141416)
    val CardSurface = Color(0xFF141416)
    val ElevatedSurface = Color(0xFF1E1E22)
    val BorderSubtle = Color(0xFF2A2A2F)
    val BorderGlass = Color(0x2EFFFFFF)

    val AccentPrimary = Color(0xFFFFFFFF)
    val OnAccentPrimary = Color(0xFF0A0A0B)
    val AccentSecondary = Color(0xFFD4D4D8)

    val TextPrimary = Color(0xFFF5F5F7)
    val TextSecondary = Color(0xFFA1A1AA)
    val TextMuted = Color(0xFF8E8E96)

    val LiveCrimson = Color(0xFFE5484D)
    val SemanticAmber = Color(0xFFD99B26)
}

data class SkyfallPalette(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val border: Color,
    val borderStrong: Color,
    val accent: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val danger: Color,
    val warning: Color,
    val success: Color,
)

data class AccentOption(
    val key: String,
    val label: String,
    val swatch: Color,
)

val SKYFALL_ACCENT_OPTIONS: List<AccentOption> = listOf(
    AccentOption(SkyfallSettings.ACCENT_MONOCHROME, "Mono", Color(0xFFF5F5F7)),
    AccentOption(SkyfallSettings.ACCENT_AMBER, "Amber", Color(0xFFD97706)),
    AccentOption(SkyfallSettings.ACCENT_TERRACOTTA, "Coral", Color(0xFFD9483B)),
    AccentOption(SkyfallSettings.ACCENT_SAGE, "Sage", Color(0xFF237A57)),
    AccentOption(SkyfallSettings.ACCENT_COBALT, "Cobalt", Color(0xFF2563EB)),
)

fun buildSkyfallPalette(isDark: Boolean, accentKey: String): SkyfallPalette {
    val (accent, onAccent) = when (accentKey) {
        SkyfallSettings.ACCENT_AMBER -> Color(0xFFD97706) to Color(0xFF09090B)
        SkyfallSettings.ACCENT_TERRACOTTA -> Color(0xFFD9483B) to Color(0xFFFFFFFF)
        SkyfallSettings.ACCENT_SAGE -> Color(0xFF237A57) to Color(0xFFFFFFFF)
        SkyfallSettings.ACCENT_COBALT -> Color(0xFF2563EB) to Color(0xFFFFFFFF)
        else -> if (isDark) Color(0xFFFFFFFF) to Color(0xFF09090B) else Color(0xFF111113) to Color(0xFFFFFFFF)
    }

    return if (isDark) {
        SkyfallPalette(
            isDark = true,
            canvas = Color(0xFF09090B),
            surface = Color(0xFF121215),
            surfaceRaised = Color(0xFF1B1B20),
            border = Color(0xFF27272E),
            borderStrong = Color(0xFF383842),
            accent = accent,
            onAccent = onAccent,
            textPrimary = Color(0xFFF5F5F7),
            textSecondary = Color(0xFFA8A8B3),
            textMuted = Color(0xFF858592),
            danger = Color(0xFFE5484D),
            warning = Color(0xFFE5A024),
            success = Color(0xFF30A46C),
        )
    } else {
        SkyfallPalette(
            isDark = false,
            canvas = Color(0xFFF7F7F5),
            surface = Color(0xFFFFFFFF),
            surfaceRaised = Color(0xFFEFEFEC),
            border = Color(0xFFDCDCD6),
            borderStrong = Color(0xFFC4C4BC),
            accent = accent,
            onAccent = onAccent,
            textPrimary = Color(0xFF111113),
            textSecondary = Color(0xFF52525B),
            textMuted = Color(0xFF686873),
            danger = Color(0xFFD9383E),
            warning = Color(0xFFB87409),
            success = Color(0xFF1E7E4E),
        )
    }
}

val LocalSkyfallPalette = staticCompositionLocalOf {
    buildSkyfallPalette(isDark = true, accentKey = SkyfallSettings.ACCENT_MONOCHROME)
}

object SkyfallThemeTokens {
    val palette: SkyfallPalette
        @Composable
        get() = LocalSkyfallPalette.current
}

private val SkyfallTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelMedium = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
)

@Composable
fun SkyfallTheme(
    themeMode: String = SkyfallSettings.THEME_SYSTEM,
    accentKey: String = SkyfallSettings.ACCENT_MONOCHROME,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        SkyfallSettings.THEME_DARK -> true
        SkyfallSettings.THEME_LIGHT -> false
        else -> systemDark
    }
    val palette = buildSkyfallPalette(isDark = isDark, accentKey = accentKey)

    val colorScheme = if (isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.surfaceRaised,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.textSecondary,
            onSecondary = palette.canvas,
            background = palette.canvas,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            outlineVariant = palette.borderStrong,
            error = palette.danger,
            onError = Color(0xFFFFFFFF),
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.surfaceRaised,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.textSecondary,
            onSecondary = palette.canvas,
            background = palette.canvas,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            outlineVariant = palette.borderStrong,
            error = palette.danger,
            onError = Color(0xFFFFFFFF),
        )
    }

    CompositionLocalProvider(LocalSkyfallPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SkyfallTypography,
            content = content,
        )
    }
}
