package com.pari.assistant.ui.theme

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
 * Pari design tokens (§3.6): dark-first, soft glow elevation, geometric sans.
 */
object PariColors {
    val Bg = Color(0xFF0B0714)
    val BgMid = Color(0xFF1A0E33)
    val BgBlush = Color(0xFF3A163D)
    val Surface = Color(0xFF161022)
    val SurfaceGlass = Color(0xAA161022)
    val Primary = Color(0xFFA56BFF)
    val Accent = Color(0xFFFF7BC5)
    val Success = Color(0xFF3DDC97)
    val Danger = Color(0xFFFF5C7A)
    val Text = Color(0xFFF5F0FF)
    val Muted = Color(0xFF9A90B5)
    val Hairline = Color(0x33F5F0FF)
}

private val PariDarkScheme = darkColorScheme(
    primary = PariColors.Primary,
    onPrimary = Color(0xFF140629),
    secondary = PariColors.Accent,
    onSecondary = Color(0xFF2B071A),
    tertiary = PariColors.Success,
    background = PariColors.Bg,
    onBackground = PariColors.Text,
    surface = PariColors.Surface,
    onSurface = PariColors.Text,
    surfaceVariant = Color(0xFF221834),
    onSurfaceVariant = PariColors.Muted,
    error = PariColors.Danger,
    onError = Color.White,
)

private val PariTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        color = PariColors.Text,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        color = PariColors.Text,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = PariColors.Text,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = PariColors.Muted,
    ),
)

@Composable
fun PariTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PariDarkScheme,
        typography = PariTypography,
        content = content,
    )
}
