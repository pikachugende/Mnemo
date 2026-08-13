/* Hallmark · pre-emit critique: P5 H4 E4 S5 R5 V5 */
/* Hallmark · genre: atmospheric · macrostructure: Workbench · theme: Day Foundry · enrichment: none */
/* Hallmark · onboarding: Narrative Workflow · tone: calm · enrichment: none */
package dev.mnemo.gateway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mnemo's named visual tokens. The source palette was selected in OKLCH; Android consumes the
 * equivalent sRGB values. Keeping every colour here prevents state-specific palette drift.
 */
object MnemoTokens {
    val Paper = Color(0xFFF5F4EF)
    val PaperRaised = Color(0xFFEBEAE4)
    val Ink = Color(0xFF192120)
    val InkMuted = Color(0xFF4F5B59)
    val Rule = Color(0xFF737D7A)
    val Primary = Color(0xFF174C4F)
    val OnPrimary = Color(0xFFF4FAF8)
    val PrimaryContainer = Color(0xFFD6E9E5)
    val OnPrimaryContainer = Color(0xFF0D3537)
    val Accent = Color(0xFF93472F)
    val OnAccent = Color(0xFFFFF7F3)
    val AccentContainer = Color(0xFFFFDBCF)
    val OnAccentContainer = Color(0xFF57200F)
    val Success = Color(0xFF2D6251)
    val Warning = Color(0xFF8A4E00)
    val Error = Color(0xFF9C302A)
}

private val MnemoColors = lightColorScheme(
    primary = MnemoTokens.Primary,
    onPrimary = MnemoTokens.OnPrimary,
    primaryContainer = MnemoTokens.PrimaryContainer,
    onPrimaryContainer = MnemoTokens.OnPrimaryContainer,
    secondary = MnemoTokens.Accent,
    onSecondary = MnemoTokens.OnAccent,
    secondaryContainer = MnemoTokens.AccentContainer,
    onSecondaryContainer = MnemoTokens.OnAccentContainer,
    background = MnemoTokens.Paper,
    onBackground = MnemoTokens.Ink,
    surface = MnemoTokens.Paper,
    onSurface = MnemoTokens.Ink,
    surfaceVariant = MnemoTokens.PaperRaised,
    onSurfaceVariant = MnemoTokens.InkMuted,
    outline = MnemoTokens.Rule,
    error = MnemoTokens.Error,
    onError = MnemoTokens.OnPrimary,
)

private val MnemoTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 25.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
)

private val MnemoShapes = Shapes(
    small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
)

@Composable
fun MnemoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MnemoColors,
        typography = MnemoTypography,
        shapes = MnemoShapes,
        content = content,
    )
}
