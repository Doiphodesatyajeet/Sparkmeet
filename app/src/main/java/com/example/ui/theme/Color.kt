package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// SparkMeet Luxury Black & Royal Gold Palette
val PrimaryBackground = Color(0xFF080808) // Deep Matte Black
val SecondaryBackground = Color(0xFF111111) // Rich Black
val CardBackground = Color(0xFF191919) // Charcoal Black
val ElevatedSurface = Color(0xFF222222)

val PrimaryGold = Color(0xFFC99A3B) // Royal Gold
val SecondaryGold = Color(0xFFE5BD68) // Champagne Gold
val SoftGold = Color(0xFFF2D58A)

val PrimaryText = Color(0xFFF7F2E8) // Warm White
val SecondaryText = Color(0xFFB8B0A3)
val MutedText = Color(0xFF81796D)
val BorderColor = Color(0xFF393126)
val RomanticAccent = Color(0xFF8D2844) // Deep Burgundy

// Semantic Colors
val SuccessGreen = Color(0xFF10B981)
val ErrorRed = Color(0xFFDC2626)
val WarningGold = Color(0xFFC99A3B)

// Luxury Brush Helpers
val RoyalGoldColors = listOf(Color(0xFFC99A3B), Color(0xFFE5BD68), Color(0xFFF2D58A))
val DarkObsidianColors = listOf(Color(0xFF1E1A14), Color(0xFF141414), Color(0xFF0A0A0A))

// Aliases for compatibility
val BrandMasterPurple = PrimaryGold
val BrandPurple = PrimaryGold
val BrandPurpleDeep = SecondaryGold
val BrandPurpleBright = SecondaryGold
val BrandPurpleSoft = SoftGold
val BrandVioletAccent = RomanticAccent
val SparkPurple = PrimaryGold
val SparkPurpleLight = SecondaryGold
val SparkPink = RomanticAccent
val SparkRose = SecondaryGold
val SparkAmber = PrimaryGold

// Legacy Light/Dark Aliases mapped to Luxury Gold System
val LightBackground = PrimaryBackground
val LightSurface = SecondaryBackground
val LightSurfaceVariant = CardBackground
val LightSurfaceContainer = ElevatedSurface
val LightOutline = BorderColor
val TextPrimaryLight = PrimaryText
val TextSecondaryLight = SecondaryText

val DarkBackground = PrimaryBackground
val DarkSurface = SecondaryBackground
val DarkSurfaceVariant = CardBackground
val DarkSurfaceContainer = ElevatedSurface
val DarkOutline = BorderColor
val TextPrimaryDark = PrimaryText
val TextSecondaryDark = SecondaryText

val OnlineGreen = SuccessGreen
val LikeGreen = SuccessGreen
val PassRed = ErrorRed
