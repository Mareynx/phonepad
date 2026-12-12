package com.phonepad.ds4.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Tactile Industrial Handheld design tokens — strict adherence to PROTOCOL_CONTRACT.md.
 * Braun Atelier × Teenage Engineering × DualSense Edge hardware craft.
 */
object PhonePadColors {
    // Surfaces
    val WarmObsidian = Color(0xFF111214)      // Primary Chassis
    val MachinedCharcoal = Color(0xFF181A1E)  // Machined Surface
    val BrushedGraphite = Color(0xFF202328)   // Elevated Module
    val RecessedWell = Color(0xFF0B0C0E)      // Stick Bowls / Touchpad / Inputs
    val HairlineEngraving = Color(0xFF2A2E36) // Hairline Dividers / Bezels
    val SpecularTopEdge = Color(0x14FFFFFF)   // 1px Specular Highlight

    // Text Hierarchy
    val TextPrimary = Color(0xFFEAECEF)
    val TextSecondary = Color(0xFF949BA8)
    val TextEngraved = Color(0xFF5B6270)

    // Accents & Latency Semantics
    val SignalVermilion = Color(0xFFFF5722)   // Primary Accent
    val SignalVermilionDim = Color(0x33FF5722)
    val MintPhosphor = Color(0xFF2DD4BF)      // <12ms / Healthy
    val AmberSignal = Color(0xFFF59E0B)       // 12-28ms / Warning
    val CrimsonCoral = Color(0xFFF43F5E)      // >28ms / Error / Danger

    // PlayStation Keycap Glyphs (refined geometric strokes)
    val PsTriangle = Color(0xFF34D399)
    val PsCircle = Color(0xFFFB7185)
    val PsCross = Color(0xFF60A5FA)
    val PsSquare = Color(0xFFE879F9)

    // Default Player Lightbar LEDs
    val Player1Led = Color(0xFF3B82F6)
    val Player2Led = Color(0xFFEF4444)
    val Player3Led = Color(0xFF10B981)
    val Player4Led = Color(0xFFEC4899)

    fun latencyColor(rttMs: Float): Color = when {
        rttMs < 0f -> TextSecondary
        rttMs < 12f -> MintPhosphor
        rttMs <= 28f -> AmberSignal
        else -> CrimsonCoral
    }

    fun slotColor(slotIndex: Int): Color = when (slotIndex) {
        0 -> Player1Led
        1 -> Player2Led
        2 -> Player3Led
        3 -> Player4Led
        else -> SignalVermilion
    }
}

private val IndustrialColorScheme = darkColorScheme(
    primary = PhonePadColors.SignalVermilion,
    onPrimary = Color(0xFF111214),
    primaryContainer = PhonePadColors.BrushedGraphite,
    onPrimaryContainer = PhonePadColors.TextPrimary,
    secondary = PhonePadColors.MintPhosphor,
    onSecondary = Color(0xFF111214),
    secondaryContainer = PhonePadColors.MachinedCharcoal,
    onSecondaryContainer = PhonePadColors.TextPrimary,
    tertiary = PhonePadColors.AmberSignal,
    background = PhonePadColors.WarmObsidian,
    onBackground = PhonePadColors.TextPrimary,
    surface = PhonePadColors.MachinedCharcoal,
    onSurface = PhonePadColors.TextPrimary,
    surfaceVariant = PhonePadColors.BrushedGraphite,
    onSurfaceVariant = PhonePadColors.TextSecondary,
    outline = PhonePadColors.HairlineEngraving,
    error = PhonePadColors.CrimsonCoral,
    onError = Color(0xFF111214),
)

val MonoTelemetryStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
    fontWeight = FontWeight.SemiBold,
    color = PhonePadColors.TextPrimary,
)

private val IndustrialTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = 1.2.sp,
        color = PhonePadColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        letterSpacing = 0.6.sp,
        color = PhonePadColors.TextPrimary,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        letterSpacing = 1.4.sp,
        color = PhonePadColors.TextSecondary,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        color = PhonePadColors.TextPrimary,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        color = PhonePadColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        letterSpacing = 0.8.sp,
        color = PhonePadColors.TextPrimary,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 1.0.sp,
        color = PhonePadColors.TextEngraved,
    ),
)

@Composable
fun PhonePadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = IndustrialColorScheme,
        typography = IndustrialTypography,
        content = content,
    )
}
