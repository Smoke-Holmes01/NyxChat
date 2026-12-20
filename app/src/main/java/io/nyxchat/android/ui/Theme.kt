package io.nyxchat.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class NyxTokens(
    val isDark: Boolean,
    val lavender: Color,
    val onLavender: Color,
    val glassSurface: Color,
    val glassSurfaceStrong: Color,
    val glassSheetBg: Color,
    val glassTint: Color,
    val userBubbleBg: Color,
    val glassHighlightTop: Color,
    val glassBorderTint: Color,
    val glassBorderBottom: Color,
    val ambientBlobA: Color,
    val ambientBlobB: Color,
    val glassShadow: Color,
    val softErrorBg: Color,
    val softErrorFg: Color,
    val cardBorder: Color,
    val cardBorderStrong: Color,
    val composerBg: Color,
    val dockBg: Color,
    val codeBg: Color,
    val codeHeaderBg: Color,
    val mutedText: Color,
    val greenBg: Color,
    val greenFg: Color,
    val blueBg: Color,
    val blueFg: Color,
    val amberBg: Color,
    val amberFg: Color,
    val wipBg: Color,
    val wipBorder: Color,
    val wipFg: Color,
)

private val DarkTokens = NyxTokens(
    isDark = true,
    lavender = Color(0xFFCDB3FF),
    onLavender = Color(0xFF241345),
    glassSurface = Color(0xB8221F30),
    glassSurfaceStrong = Color(0xDB262236),
    glassSheetBg = Color(0xF41C192A),
    glassTint = Color(0x663A2E59),
    userBubbleBg = Color(0xCC352A54),
    glassHighlightTop = Color(0x2EFFFFFF),
    glassBorderTint = Color(0x4DCDB3FF),
    glassBorderBottom = Color(0x12FFFFFF),
    ambientBlobA = Color(0x1ECDB3FF),
    ambientBlobB = Color(0x169C7EE8),
    glassShadow = Color(0x40000000),
    softErrorBg = Color(0xFF472128),
    softErrorFg = Color(0xFFFF9CA4),
    cardBorder = Color(0xFF332E45),
    cardBorderStrong = Color(0xFF4A4362),
    composerBg = Color(0xCC221F30),
    dockBg = Color(0xD9272338),
    codeBg = Color(0xFF16141E),
    codeHeaderBg = Color(0xFF1F1C2A),
    mutedText = Color(0xFF837C99),
    greenBg = Color(0xFF1B3B2B),
    greenFg = Color(0xFF6BE09E),
    blueBg = Color(0xFF252A4A),
    blueFg = Color(0xFF8EB2FF),
    amberBg = Color(0xFF422A1B),
    amberFg = Color(0xFFFFB074),
    wipBg = Color(0xFF242131),
    wipBorder = Color(0xFF5E567A),
    wipFg = Color(0xFFADA6C7),
)

private val LightTokens = NyxTokens(
    isDark = false,
    lavender = Color(0xFFCDB3FF),
    onLavender = Color(0xFF2E1A59),
    glassSurface = Color(0xCCFFFFFF),
    glassSurfaceStrong = Color(0xEBFFFFFF),
    glassSheetBg = Color(0xF7FCF9FF),
    glassTint = Color(0x78EFE6FF),
    userBubbleBg = Color(0xE0F1E9FF),
    glassHighlightTop = Color(0xF0FFFFFF),
    glassBorderTint = Color(0x78CDB3FF),
    glassBorderBottom = Color(0x38FFFFFF),
    ambientBlobA = Color(0x40CDB3FF),
    ambientBlobB = Color(0x33E3D2FF),
    glassShadow = Color(0x289C7CE8),
    softErrorBg = Color(0xFFFFEAEA),
    softErrorFg = Color(0xFFC63D4A),
    cardBorder = Color(0xFFE8DFF8),
    cardBorderStrong = Color(0xFFD4C1F5),
    composerBg = Color(0xE8FFFFFF),
    dockBg = Color(0xECFFFFFF),
    codeBg = Color(0xFF22202B),
    codeHeaderBg = Color(0xFF2B2836),
    mutedText = Color(0xFF8C84A3),
    greenBg = Color(0xFFE0F4E8),
    greenFg = Color(0xFF1A7A48),
    blueBg = Color(0xFFE6ECFF),
    blueFg = Color(0xFF2E53B8),
    amberBg = Color(0xFFFFF0DF),
    amberFg = Color(0xFFA85412),
    wipBg = Color(0xFFF3EFFB),
    wipBorder = Color(0xFFA89CC4),
    wipFg = Color(0xFF61587A),
)

val LocalNyxTokens = staticCompositionLocalOf { DarkTokens }

private val NyxDarkScheme = darkColorScheme(
    primary = Color(0xFFCDB3FF),
    onPrimary = Color(0xFF241345),
    primaryContainer = Color(0xFF3D315C),
    onPrimaryContainer = Color(0xFFF5EFFF),
    secondary = Color(0xFFB3AAC9),
    onSecondary = Color(0xFF1C1928),
    secondaryContainer = Color(0xFF2B263B),
    onSecondaryContainer = Color(0xFFEEEAF8),
    background = Color(0xFF161420),
    onBackground = Color(0xFFEEEAF8),
    surface = Color(0xFF211E2E),
    onSurface = Color(0xFFEEEAF8),
    surfaceVariant = Color(0xFF282438),
    onSurfaceVariant = Color(0xFFB0A7C6),
    surfaceContainer = Color(0xFF1C1928),
    surfaceContainerHigh = Color(0xFF282438),
    surfaceContainerHighest = Color(0xFF312C44),
    outline = Color(0xFF38324B),
    outlineVariant = Color(0xFF4C4466),
    error = Color(0xFFF28B82),
    onError = Color(0xFF4B1115),
    errorContainer = Color(0xFF4D2024),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val NyxLightScheme = lightColorScheme(
    primary = Color(0xFF8B68E8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFECE2FF),
    onPrimaryContainer = Color(0xFF352061),
    secondary = Color(0xFF6B6380),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF1ECFC),
    onSecondaryContainer = Color(0xFF2E2347),
    background = Color(0xFFFAF8FF),
    onBackground = Color(0xFF1E1A2B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1E1A2B),
    surfaceVariant = Color(0xFFF3EEFD),
    onSurfaceVariant = Color(0xFF6B6380),
    surfaceContainer = Color(0xFFF6F2FF),
    surfaceContainerHigh = Color(0xFFEEE8FA),
    surfaceContainerHighest = Color(0xFFE6DDF7),
    outline = Color(0xFFE2D8F5),
    outlineVariant = Color(0xFFD2C3EE),
    error = Color(0xFFC63D4A),
    onError = Color.White,
    errorContainer = Color(0xFFFFEAEA),
    onErrorContainer = Color(0xFF410E0B),
)

private val NyxTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun NyxTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) NyxDarkScheme else NyxLightScheme
    val tokens = if (dark) DarkTokens else LightTokens
    CompositionLocalProvider(LocalNyxTokens provides tokens) {
        MaterialTheme(colorScheme = scheme, typography = NyxTypography, content = content)
    }
}
