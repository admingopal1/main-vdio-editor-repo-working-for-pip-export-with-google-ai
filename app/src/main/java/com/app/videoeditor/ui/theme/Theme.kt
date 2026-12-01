package com.app.videoeditor.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.app.videoeditor.R

// Flagship Studio Dark Palette (Obsidian + Electric Cobalt + Amber Keyframe + Emerald Audio + Magenta PiP)
val StudioBg = Color(0xFF090A0F)
val StudioSurface = Color(0xFF12141D)
val StudioSurfaceElevated = Color(0xFF1A1D2A)
val StudioBorder = Color(0xFF282D3F)
val StudioPrimary = Color(0xFF5B8CFF)
val StudioPrimaryContainer = Color(0xFF1C2B54)
val StudioAccentAmber = Color(0xFFFFB84D)
val StudioAudioEmerald = Color(0xFF1FA968)
val StudioPipCoral = Color(0xFFE84C88)
val StudioTextIndigo = Color(0xFF4C6EF5)
val StudioTextPrimary = Color(0xFFF3F5FA)
val StudioTextSecondary = Color(0xFF8E96AD)
val StudioDanger = Color(0xFFFF4D5E)

val DisplayFontFamily = FontFamily(Font(R.font.space_grotesk, FontWeight.Normal))
val BodyFontFamily = FontFamily(Font(R.font.plus_jakarta_sans, FontWeight.Normal))
val MonoFontFamily = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))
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
    onPrimary = Color(0xFF061028),
    primaryContainer = StudioPrimaryContainer,
    onPrimaryContainer = Color(0xFFD8E4FF),
    secondary = StudioAccentAmber,
    onSecondary = Color(0xFF211400),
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
        letterSpacing = (-0.1).sp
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
        lineHeight = 14.sp
    ),
    labelSmall = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp
    )
)

@Composable
fun VideoEditorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StudioColorScheme,
        typography = StudioTypography,
        content = content
    )
}
