package com.inzyhere.universalvideoextractor

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Palette 01 — keep the restrained Mobster red and neutral foundations intact.
private val MobsterAccent = Color(0xFFFA233B)
private val MobsterAccentStrong = Color(0xFFD91D32)
private val LightCanvas = Color(0xFFF7F7F8)
private val LightSurface = Color(0xFFFFFFFF)
private val LightRaised = Color(0xFFFFFFFF)
private val LightInk = Color(0xFF111318)
private val LightMuted = Color(0xFF68707C)
private val DarkCanvas = Color(0xFF121212)
private val DarkSurface = Color(0xFF1C1C1E)
private val DarkRaised = Color(0xFF242428)
private val DarkInk = Color(0xFFF5F7FA)
private val DarkMuted = Color(0xFF9AA2B1)

private val MobsterLightColors = lightColorScheme(
    primary = MobsterAccentStrong, onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE7EA), onPrimaryContainer = Color(0xFF5D0715),
    secondary = Color(0xFF68707C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFFFFF), onSecondaryContainer = LightInk,
    tertiary = Color(0xFF68707C),
    background = LightCanvas, onBackground = LightInk,
    surface = LightRaised, onSurface = LightInk,
    surfaceVariant = LightSurface, onSurfaceVariant = LightMuted,
    outline = Color(0x1F68707C), outlineVariant = Color(0x1477808D),
    inverseSurface = LightInk, inverseOnSurface = LightCanvas, inversePrimary = MobsterAccent
)

private val MobsterDarkColors = darkColorScheme(
    primary = MobsterAccentStrong, onPrimary = Color.White,
    primaryContainer = Color(0xFF4A1720), onPrimaryContainer = Color(0xFFFFDADF),
    secondary = DarkMuted, onSecondary = DarkCanvas,
    secondaryContainer = Color(0xFF242428), onSecondaryContainer = DarkInk,
    tertiary = Color(0xFFB7C0CE),
    background = DarkCanvas, onBackground = DarkInk,
    surface = DarkSurface, onSurface = DarkInk,
    surfaceVariant = DarkRaised, onSurfaceVariant = DarkMuted,
    outline = Color(0x26FFFFFF), outlineVariant = Color(0x14FFFFFF),
    inverseSurface = DarkInk, inverseOnSurface = DarkCanvas, inversePrimary = MobsterAccent
)

// Clean sans-serif hierarchy keeps the media-first interface readable at every size.
private val MobsterTypography = Typography().copy(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 38.sp, lineHeight = 44.sp, letterSpacing = (-1.1).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.9).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.55).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 29.sp, letterSpacing = (-0.35).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.45.sp)
)

private val MobsterShapes = Shapes(
    extraSmall = RoundedCornerShape(5.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(22.dp)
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


/**
 * Shared theme entry point for secondary Mobster activities. It reads the same
 * persisted System / Light / Dark preference as MainActivity and keeps system
 * bar icon contrast in sync with the resolved appearance.
 */
@Composable
fun MobsterAppTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val systemDarkMode = isSystemInDarkTheme()
    val preferences = remember(context) {
        context.getSharedPreferences("vidzap_settings", android.content.Context.MODE_PRIVATE)
    }
    val storedMode = preferences.getString("theme_mode", null)
    val darkMode = when (storedMode) {
        "dark" -> true
        "light" -> false
        "system" -> systemDarkMode
        else -> if (preferences.contains("dark_mode")) {
            preferences.getBoolean("dark_mode", systemDarkMode)
        } else {
            systemDarkMode
        }
    }

    SideEffect {
        (context as? Activity)?.window?.let { window ->
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = !darkMode
                isAppearanceLightNavigationBars = !darkMode
            }
        }
    }

    VidzapTheme(darkMode, content)
}
