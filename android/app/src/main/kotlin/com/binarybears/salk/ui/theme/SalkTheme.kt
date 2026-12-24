package com.binarybears.salk.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Solar design tokens matching Salk's Obsidian (dark) and Bone (light) palettes.
 * High-contrast ink + warm bone canvas + Solar orange (`#FF4D1C`) reserved for active states.
 */
@Immutable
data class SalkColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val bubble: Color,
    val surfaceSecondary: Color,
    val sheet: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val onInk: Color,
    val warning: Color,
    val warningSurface: Color,
    val danger: Color,
    val hairline: Color,
    val codeBackground: Color,
    val codeHeader: Color,
    val codeText: Color,
    val codeSecondary: Color,
)

private val DarkSalkColors = SalkColors(
    isDark = true,
    canvas = Color(0xFF070708),
    surface = Color(0xFF121215),
    bubble = Color(0xFF1B1B1F),
    surfaceSecondary = Color(0xFF26262B),
    sheet = Color(0xFF1B1B1F),
    inkPrimary = Color(0xFFF4F3EE),
    inkSecondary = Color(0xFFB4B2AA),
    inkTertiary = Color(0xFF93918A),
    accent = Color(0xFFFF4D1C),
    onAccent = Color(0xFF070708),
    onInk = Color(0xFF070708),
    warning = Color(0xFFF5B72F),
    warningSurface = Color(0x2EF5B72F),
    danger = Color(0xFFFF8A66),
    hairline = Color(0x24F4F3EE),
    codeBackground = Color(0xFF121215),
    codeHeader = Color(0xFF1B1B1F),
    codeText = Color(0xFFF4F3EE),
    codeSecondary = Color(0xFFA8A69E),
)

private val LightSalkColors = SalkColors(
    isDark = false,
    canvas = Color(0xFFF4F3EE),
    surface = Color(0xFFEAE8E0),
    bubble = Color(0xFFE2E0D6),
    surfaceSecondary = Color(0xFFD8D5C9),
    sheet = Color(0xFFF4F3EE),
    inkPrimary = Color(0xFF111113),
    inkSecondary = Color(0xFF55534D),
    inkTertiary = Color(0xFF65635C),
    accent = Color(0xFFFF4D1C),
    onAccent = Color(0xFF070708),
    onInk = Color(0xFFF4F3EE),
    warning = Color(0xFFB37400),
    warningSurface = Color(0x33EAB308),
    danger = Color(0xFFA62A05),
    hairline = Color(0x24111113),
    codeBackground = Color(0xFF18181B),
    codeHeader = Color(0xFF26262B),
    codeText = Color(0xFFF4F3EE),
    codeSecondary = Color(0xFFA8A69E),
)

object SalkRadius {
    val card: Dp = 16.dp
    val bubble: Dp = 20.dp
    val bubbleTail: Dp = 6.dp
    val composer: Dp = 28.dp
    val sheet: Dp = 32.dp
    val code: Dp = 16.dp
    val pill: Dp = 999.dp
}

object SalkSpace {
    val pageHorizontal: Dp = 20.dp
    val touchTarget: Dp = 44.dp
    val buttonHeight: Dp = 52.dp
}

object SalkType {
    val hero = TextStyle(
        fontSize = 36.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.8).sp,
    )
    val display = TextStyle(
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    )
    val title = TextStyle(
        fontSize = 21.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    )
    val sectionTitle = TextStyle(
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val body = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    )
    val bodyMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
    )
    val subbody = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    )
    val caption = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    )
    val captionMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    )
    val overline = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
    )
    val code = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    )
}

val LocalSalkColors = staticCompositionLocalOf { DarkSalkColors }

object SalkTheme {
    val colors: SalkColors
        @Composable get() = LocalSalkColors.current
}

@Composable
fun SalkTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val salkColors = if (darkTheme) DarkSalkColors else LightSalkColors
    val materialColors = if (darkTheme) {
        darkColorScheme(
            primary = salkColors.accent,
            onPrimary = salkColors.onAccent,
            background = salkColors.canvas,
            onBackground = salkColors.inkPrimary,
            surface = salkColors.surface,
            onSurface = salkColors.inkPrimary,
            surfaceVariant = salkColors.surfaceSecondary,
            onSurfaceVariant = salkColors.inkSecondary,
            outline = salkColors.hairline,
            error = salkColors.danger,
        )
    } else {
        lightColorScheme(
            primary = salkColors.accent,
            onPrimary = salkColors.onAccent,
            background = salkColors.canvas,
            onBackground = salkColors.inkPrimary,
            surface = salkColors.surface,
            onSurface = salkColors.inkPrimary,
            surfaceVariant = salkColors.surfaceSecondary,
            onSurfaceVariant = salkColors.inkSecondary,
            outline = salkColors.hairline,
            error = salkColors.danger,
        )
    }

    val typography = Typography(
        displaySmall = SalkType.hero,
        headlineMedium = SalkType.display,
        titleLarge = SalkType.title,
        titleMedium = SalkType.sectionTitle,
        bodyLarge = SalkType.body,
        bodyMedium = SalkType.subbody,
        labelMedium = SalkType.captionMedium,
        labelSmall = SalkType.overline,
    )

    CompositionLocalProvider(LocalSalkColors provides salkColors) {
        MaterialTheme(
            colorScheme = materialColors,
            typography = typography,
            content = content,
        )
    }
}
