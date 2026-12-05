package com.inzyhere.universalvideoextractor

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Coral = Color(0xFFFA233B)
private val LightCanvas = Color(0xFFFFFFFF)
private val LightSurface = Color(0xFFF9FAFB)
private val LightRaised = Color(0xFFFFFFFF)
private val LightInk = Color(0xFF111318)
private val LightMuted = Color(0xFF68707C)
private val DarkCanvas = Color(0xFF0D0F14)
private val DarkSurface = Color(0xFF181B22)
private val DarkRaised = Color(0xFF20242E)
private val DarkInk = Color(0xFFF5F7FA)
private val DarkMuted = Color(0xFF9AA2B1)

private val MobsterLightColors = lightColorScheme(
    primary = Coral, onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE7EA), onPrimaryContainer = Color(0xFF5D0715),
    secondary = Color(0xFF68707C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0F2F5), onSecondaryContainer = LightInk,
    tertiary = Color(0xFF68707C),
    background = LightCanvas, onBackground = LightInk,
    surface = LightRaised, onSurface = LightInk,
    surfaceVariant = LightSurface, onSurfaceVariant = LightMuted,
    outline = Color(0x1F68707C), outlineVariant = Color(0x1477808D),
    inverseSurface = LightInk, inverseOnSurface = LightCanvas, inversePrimary = Coral
)

private val MobsterDarkColors = darkColorScheme(
    primary = Coral, onPrimary = Color.White,
    primaryContainer = Color(0xFF4A1720), onPrimaryContainer = Color(0xFFFFDADF),
    secondary = DarkMuted, onSecondary = DarkCanvas,
    secondaryContainer = Color(0xFF292E39), onSecondaryContainer = DarkInk,
    tertiary = Color(0xFFB7C0CE),
    background = DarkCanvas, onBackground = DarkInk,
    surface = DarkSurface, onSurface = DarkInk,
    surfaceVariant = DarkRaised, onSurfaceVariant = DarkMuted,
    outline = Color(0x26FFFFFF), outlineVariant = Color(0x14FFFFFF),
    inverseSurface = DarkInk, inverseOnSurface = DarkCanvas, inversePrimary = Coral
)

private val MobsterTypography = Typography().copy(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 40.sp, lineHeight = 46.sp, letterSpacing = (-1.4).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-1.0).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 25.sp, lineHeight = 31.sp, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp, letterSpacing = (-0.25).sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.45.sp)
)

private val MobsterShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun VidzapTheme(darkMode: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkMode) MobsterDarkColors else MobsterLightColors,
        typography = MobsterTypography,
        shapes = MobsterShapes,
        content = content
    )
}
