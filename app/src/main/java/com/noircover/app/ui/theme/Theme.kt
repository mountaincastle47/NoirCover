package com.noircover.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object StudioColors {
    val Background = Color(0xFF0E0E10)
    val Surface = Color(0xFF16161A)
    val SurfaceVariant = Color(0xFF202026)
    val SurfacePressed = Color(0xFF2C2C35)
    val Outline = Color(0xFF32323A)
    val TextPrimary = Color(0xFFF4F4F6)
    val TextSecondary = Color(0xFF9C9CA8)
    val UpscaleAmber = Color(0xFFE8B84B)
    val SubjectCyan = Color(0xFF4ADEDE)
    val ErrorRed = Color(0xFFE56B6F)
    val CropScrim = Color(0xB809090B)
    val GridLine = Color(0x66FFFFFF)
    val Crosshair = Color(0x99FFFFFF)
}

private val NoirDarkColorScheme = darkColorScheme(
    primary = StudioColors.TextPrimary,
    onPrimary = StudioColors.Background,
    secondary = Color(0xFFD2D2DA),
    onSecondary = StudioColors.Background,
    background = StudioColors.Background,
    onBackground = StudioColors.TextPrimary,
    surface = StudioColors.Surface,
    onSurface = StudioColors.TextPrimary,
    surfaceVariant = StudioColors.SurfaceVariant,
    onSurfaceVariant = StudioColors.TextSecondary,
    outline = StudioColors.Outline,
    error = StudioColors.ErrorRed,
    onError = StudioColors.Background
)

private val StudioTypography = Typography(
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 0.4.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        letterSpacing = 0.2.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        letterSpacing = 0.1.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp
    )
)

@Composable
fun NoirCoverTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NoirDarkColorScheme,
        typography = StudioTypography,
        content = content
    )
}
