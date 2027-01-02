package com.starchord.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色");

    fun isDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        // Keep the existing dark appearance until the user selects another mode.
        fun restore(value: String?) = entries.firstOrNull { it.name == value } ?: DARK
    }
}

@Immutable
class VinylPalette internal constructor(val isDark: Boolean) {
    val Background = if (isDark) Color(0xFF13111B) else Color(0xFFFCF9FF)
    val Panel = if (isDark) Color(0xFF211C2B) else Color(0xFFF5EDF8)
    val Dock = if (isDark) Color(0xFF1E1828) else Color(0xFFF6EFF9)
    val ElevatedCard = if (isDark) Color(0xFF2C243C) else Color(0xFFF0E8F6)
    val SurfaceHighlight = if (isDark) Color(0xFF45364F) else Color(0xFFDDCDE9)
    val ActiveRowBg = if (isDark) Color(0xFF231E34) else Color(0xFFEFE7FC)
    val HairlineBorder = if (isDark) Color(0x1CFFFFFF) else Color(0x1A1B1824)
    val SubtleDivider = if (isDark) Color(0x12FFFFFF) else Color(0x121B1824)
    val Rose = if (isDark) Color(0xFFF27CA8) else Color(0xFFA44478)
    val Favorite = Rose
    val FavoriteContainer = if (isDark) Color(0x24F27CA8) else Color(0x1AC8326E)
    val Purple = if (isDark) Color(0xFF8F5CD6) else Color(0xFF6B38B8)
    val Orange = if (isDark) Color(0xFFE09F5A) else Color(0xFFC2762A)
    val Accent = if (isDark) Color(0xFFE0B7FF) else Color(0xFF7846A8)
    val OnAccent = if (isDark) Color(0xFF1E1133) else Color(0xFFFFFFFF)
    val Glow = if (isDark) Color(0xFF3A2959) else Color(0xFFE6DAF8)
    val DeepAccent = if (isDark) Color(0xFFE9D9FF) else Color(0xFF5D3482)
    val AccentContainer = if (isDark) Color(0xFF472E61) else Color(0xFFECDDF7)
    val AccentShadow = if (isDark) Color(0xFF7E4BC4) else Color(0xFF6B38B8)
    val HeroStart = if (isDark) Color(0xFF271E3C) else Color(0xFFEFE7FC)
    val HeroEnd = if (isDark) Color(0xFF1A1826) else Color(0xFFE6DDF7)
    val MixStart = if (isDark) Color(0xFFCFAEFF) else Color(0xFFE2C8FF)
    val MixEnd = if (isDark) Color(0xFFA478E5) else Color(0xFFBD9BEC)
    val PillSurface = if (isDark) Color(0x14FFFFFF) else Color(0xD1FFFFFF)
    val ScrimOverlay = if (isDark) Color(0x88111115) else Color(0x801B1824)
    val Ink = if (isDark) Color(0xFFF9F3FF) else Color(0xFF25182F)
    val SecondaryInk = if (isDark) Color(0xFFB7A9C7) else Color(0xFF584766)
    val DimText = if (isDark) Color(0xFFA089B7) else Color(0xFF675574)
    val Tile = Panel
    val TileInk = Ink
    val TileSecondary = SecondaryInk
    val TileAccent = Accent
    val LosslessEmerald = if (isDark) Color(0xFF5ED4A2) else Color(0xFF127A52)
    val LosslessContainer = if (isDark) Color(0x245ED4A2) else Color(0x1A127A52)
    val OnlineGreen = LosslessEmerald
    val ErrorCrimson = if (isDark) Color(0xFFF58C9B) else Color(0xFFB82948)
    val ErrorContainer = if (isDark) Color(0xFF3D1F28) else Color(0xFFFCE8ED)

    val scheme = (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = Accent,
        surfaceTint = Accent,
        onPrimary = OnAccent,
        primaryContainer = AccentContainer,
        onPrimaryContainer = DeepAccent,
        secondary = Ink,
        onSecondary = Background,
        secondaryContainer = ElevatedCard,
        onSecondaryContainer = Ink,
        background = Background,
        onBackground = Ink,
        surface = Background,
        onSurface = Ink,
        surfaceVariant = Panel,
        onSurfaceVariant = SecondaryInk,
        surfaceContainerLowest = Background,
        surfaceContainerLow = Panel,
        surfaceContainer = Panel,
        surfaceContainerHigh = ElevatedCard,
        surfaceContainerHighest = SurfaceHighlight,
        outline = DimText,
        outlineVariant = SubtleDivider,
        error = ErrorCrimson,
        onError = OnAccent,
        errorContainer = ErrorContainer,
        onErrorContainer = ErrorCrimson
    )
}

internal val DarkPalette = VinylPalette(isDark = true)
internal val LightPalette = VinylPalette(isDark = false)
private val LocalPalette = staticCompositionLocalOf { DarkPalette }

val VinylColors: VinylPalette
    @Composable @ReadOnlyComposable get() = LocalPalette.current

private val AppTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.15.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp
    )
)

@Composable
fun StarChordTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) DarkPalette else LightPalette
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = palette.scheme, typography = AppTypography, content = content)
    }
}
