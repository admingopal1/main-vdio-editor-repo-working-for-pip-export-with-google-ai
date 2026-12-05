package com.app.videoeditor.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.app.videoeditor.R

/**
 * Obsidian Frame — Calibrated colorist-neutral dark studio palette.
 * Neutral dark surfaces avoid chromatic bias while grading footage; functional track and
 * tally accents communicate hierarchy clearly at a glance.
 */
val StudioStage = Color(0xFF08090C)
val StudioBg = Color(0xFF0A0B0F)
val StudioSurface = Color(0xFF111318)
val StudioSurfaceElevated = Color(0xFF171A22)
val StudioSurfaceHigh = Color(0xFF212530)
val StudioBorder = Color(0xFF2A303E)

// Functional Obsidian Frame Accents
val StudioPrimary = Color(0xFFFF6B4A)           // Signal Amber-Coral tally/playhead/CTA
val StudioPrimaryContainer = Color(0xFF3A1D17)
val StudioVideoBlue = Color(0xFF3B82F6)         // Slate Steel main video track
val StudioPipCoral = Color(0xFF8B5CF6)          // Electric Indigo PiP overlay track
val StudioTextIndigo = Color(0xFFF59E0B)        // Warm Gold text & caption track
val StudioAudioEmerald = Color(0xFF10B981)      // Emerald Signal audio & waveform track
val StudioAccentAmber = Color(0xFF22D3EE)       // Pure Cyan keyframe / smart accent
val StudioTextPrimary = Color(0xFFF3F5FA)
val StudioTextSecondary = Color(0xFF8F98AD)
val StudioDanger = Color(0xFFEF4444)            // Tally Red destructive / record
val StudioHudScrim = Color(0xCC0B0D12)
val StudioSafeZoneOverlay = Color(0x33EF4444)

@Immutable
data class StudioColors(
    val stage: Color = StudioStage,
    val bg: Color = StudioBg,
    val chrome: Color = StudioSurface,
    val panel: Color = StudioSurfaceElevated,
    val elevated: Color = StudioSurfaceHigh,
    val border: Color = StudioBorder,
    val tallyAccent: Color = StudioPrimary,
    val videoTrack: Color = StudioVideoBlue,
    val pipTrack: Color = StudioPipCoral,
    val textTrack: Color = StudioTextIndigo,
    val audioTrack: Color = StudioAudioEmerald,
    val keyframeAccent: Color = StudioAccentAmber,
    val textPrimary: Color = StudioTextPrimary,
    val textSecondary: Color = StudioTextSecondary,
    val danger: Color = StudioDanger,
    val hudScrim: Color = StudioHudScrim,
    val safeZone: Color = StudioSafeZoneOverlay
)

val LocalStudioColors = staticCompositionLocalOf { StudioColors() }

val DisplayFontFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)
val BodyFontFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)
val MonoFontFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.SemiBold),
    Font(R.font.jetbrains_mono, FontWeight.Bold)
)
val PlayfairFontFamily = FontFamily(Font(R.font.playfair_display, FontWeight.Normal))
val BebasFontFamily = FontFamily(Font(R.font.bebas_neue, FontWeight.Normal))

fun composeFontFamily(fontIndex: Int): FontFamily = when (fontIndex) {
    0 -> BodyFontFamily
    1 -> DisplayFontFamily
    2 -> PlayfairFontFamily
    3 -> BebasFontFamily
    4 -> MonoFontFamily
    else -> FontFamily.SansSerif
}

private val StudioColorScheme = darkColorScheme(
    primary = StudioPrimary,
    onPrimary = Color(0xFF1F0A05),
    primaryContainer = StudioPrimaryContainer,
    onPrimaryContainer = Color(0xFFFFD8CE),
    secondary = StudioAccentAmber,
    onSecondary = Color(0xFF001F24),
    tertiary = StudioPipCoral,
    onTertiary = Color.White,
    background = StudioBg,
    onBackground = StudioTextPrimary,
    surface = StudioSurface,
    onSurface = StudioTextPrimary,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = StudioTextSecondary,
    outline = StudioBorder,
    error = StudioDanger,
    onError = Color.White
)

private val StudioTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = DisplayFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontFamily = DisplayFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp
    ),
    bodyMedium = TextStyle(
        fontFamily = BodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodySmall = TextStyle(
        fontFamily = BodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontFamily = BodyFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 13.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun VideoEditorTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalStudioColors provides StudioColors()) {
        MaterialTheme(
            colorScheme = StudioColorScheme,
            typography = StudioTypography,
            content = content
        )
    }
}
