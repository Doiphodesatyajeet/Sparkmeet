package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.data.model.PremiumThemeStyle

private val LuxuryGoldColorScheme = darkColorScheme(
    primary = PrimaryGold,
    onPrimary = Color(0xFF080808),
    primaryContainer = ElevatedSurface,
    onPrimaryContainer = SecondaryGold,
    secondary = SecondaryGold,
    onSecondary = Color(0xFF080808),
    secondaryContainer = CardBackground,
    onSecondaryContainer = PrimaryText,
    tertiary = RomanticAccent,
    onTertiary = PrimaryText,
    background = PrimaryBackground,
    onBackground = PrimaryText,
    surface = SecondaryBackground,
    onSurface = PrimaryText,
    surfaceVariant = CardBackground,
    onSurfaceVariant = SecondaryText,
    surfaceContainerLowest = PrimaryBackground,
    surfaceContainerLow = SecondaryBackground,
    surfaceContainer = CardBackground,
    surfaceContainerHigh = ElevatedSurface,
    outline = BorderColor,
    outlineVariant = BorderColor.copy(alpha = 0.6f),
    error = ErrorRed,
    onError = Color.White
)

private val ImperialEmeraldColorScheme = LuxuryGoldColorScheme.copy(
    primaryContainer = Color(0xFF10241D),
    onPrimaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFF10B981),
    outline = Color(0xFF28473B)
)

private val RoyalBurgundyColorScheme = LuxuryGoldColorScheme.copy(
    primaryContainer = Color(0xFF2B121B),
    onPrimaryContainer = Color(0xFFFBCFE8),
    tertiary = Color(0xFFB83256),
    outline = Color(0xFF4D2634)
)

private val MidnightSapphireColorScheme = LuxuryGoldColorScheme.copy(
    primaryContainer = Color(0xFF101C2E),
    onPrimaryContainer = Color(0xFFBFDBFE),
    tertiary = Color(0xFF3B82F6),
    outline = Color(0xFF263B59)
)

fun resolveSparkColorScheme(
    premiumThemeStyle: PremiumThemeStyle,
    isPremiumActive: Boolean
): ColorScheme {
    if (!isPremiumActive) return LuxuryGoldColorScheme
    return when (premiumThemeStyle) {
        PremiumThemeStyle.OBSIDIAN_GOLD -> LuxuryGoldColorScheme
        PremiumThemeStyle.IMPERIAL_EMERALD -> ImperialEmeraldColorScheme
        PremiumThemeStyle.ROYAL_BURGUNDY -> RoyalBurgundyColorScheme
        PremiumThemeStyle.MIDNIGHT_SAPPHIRE -> MidnightSapphireColorScheme
    }
}

val SparkShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SparkMeetTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    premiumThemeStyle: PremiumThemeStyle = PremiumThemeStyle.OBSIDIAN_GOLD,
    isPremiumActive: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = resolveSparkColorScheme(premiumThemeStyle, isPremiumActive),
        typography = Typography,
        shapes = SparkShapes,
        content = content
    )
}
