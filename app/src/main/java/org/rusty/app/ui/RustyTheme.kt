package org.rusty.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Unified "Rusty Workbench" look: deep graphite surfaces, warm rust accent, mint/amber
 * semantic accents, consistent rounded cards and monospace code/log surfaces.
 */
object RustyPalette {
    val Background = Color(0xFF0F1114)
    val Surface = Color(0xFF171A1F)
    val SurfaceHigh = Color(0xFF1E232A)
    val SurfaceHighest = Color(0xFF262C35)
    val EditorBackground = Color(0xFF0B0D10)
    val GutterBackground = Color(0xFF101318)
    val CodeText = Color(0xFFE6E8EC)
    val CodeMuted = Color(0xFF8C95A3)
    val Outline = Color(0xFF303744)
    val OutlineSubtle = Color(0xFF242A33)
    val Rust = Color(0xFFE58A5E)
    val RustDeep = Color(0xFF3D261B)
    val Mint = Color(0xFF7FC8B2)
    val MintDeep = Color(0xFF15312A)
    val Amber = Color(0xFFE3B56A)
    val AmberDeep = Color(0xFF382B15)
    val Danger = Color(0xFFFF7A7A)
    val DangerDeep = Color(0xFF3A1A1D)
    val Text = Color(0xFFECEEF2)
    val TextMuted = Color(0xFFA5ADBA)
    val OnRust = Color(0xFF1B0F09)
    val Scrim = Color(0xFF000000)
    val StatusText = Color(0xFFC9CFD9)
    val HeaderSurface = Color(0xE611151B)
    val WindowChrome = Color(0xFF11151B)
    val SyntaxComment = Color(0xFF7C8796)
    val SyntaxString = Color(0xFFD8B27C)
    val SyntaxKeyword = Color(0xFFE8926B)
    val SyntaxType = Color(0xFF7FC8B2)
}

private val RustyColors = darkColorScheme(
    primary = RustyPalette.Rust,
    onPrimary = RustyPalette.OnRust,
    primaryContainer = RustyPalette.RustDeep,
    onPrimaryContainer = Color(0xFFFFDCCB),
    secondary = RustyPalette.Mint,
    onSecondary = Color(0xFF08201A),
    secondaryContainer = RustyPalette.MintDeep,
    onSecondaryContainer = Color(0xFFC9F4E6),
    tertiary = RustyPalette.Amber,
    onTertiary = Color(0xFF241A07),
    tertiaryContainer = RustyPalette.AmberDeep,
    onTertiaryContainer = Color(0xFFFFE7BC),
    background = RustyPalette.Background,
    onBackground = RustyPalette.Text,
    surface = RustyPalette.Surface,
    onSurface = RustyPalette.Text,
    surfaceVariant = RustyPalette.SurfaceHigh,
    onSurfaceVariant = RustyPalette.TextMuted,
    surfaceTint = RustyPalette.Rust,
    error = RustyPalette.Danger,
    onError = Color(0xFF2B0A0C),
    errorContainer = RustyPalette.DangerDeep,
    onErrorContainer = Color(0xFFFFD7D7),
    outline = RustyPalette.Outline,
    outlineVariant = RustyPalette.OutlineSubtle,
    scrim = RustyPalette.Scrim,
    inverseSurface = Color(0xFFE6E8EC),
    inverseOnSurface = Color(0xFF171A1F),
    inversePrimary = Color(0xFF8A3C1C),
)

private val RustyShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

private val RustyTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 23.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.3.sp,
    ),
)

@Composable
fun RustyTheme(content: @Composable () -> Unit) {
    val selection = TextSelectionColors(
        handleColor = RustyPalette.Rust,
        backgroundColor = RustyPalette.Rust.copy(alpha = 0.35f),
    )
    MaterialTheme(
        colorScheme = RustyColors,
        typography = RustyTypography,
        shapes = RustyShapes,
    ) {
        CompositionLocalProvider(LocalTextSelectionColors provides selection, content = content)
    }
}
