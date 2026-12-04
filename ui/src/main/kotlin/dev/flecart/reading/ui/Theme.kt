package dev.flecart.reading.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 书灯 Shudeng brand palette (CONTRACT: use these, don't invent colors per feature). */
object Brand {
    val Ink = Color(0xFF1B2A41)
    val Paper = Color(0xFFF4EBD9)
    val Flame = Color(0xFFF2A541)
    val FlameCore = Color(0xFFFFE3A3)
    val Seal = Color(0xFFC0392B)

    /** Word-status tints for the reader (background behind the word). */
    val WordNew = Color(0x33C0392B)       // seal red, light: unknown word
    val WordLearning = Color(0x40F2A541)  // flame, light: in SRS
    val WordKnown = Color.Transparent
}

private val Light = lightColorScheme(
    primary = Brand.Ink, onPrimary = Brand.Paper,
    secondary = Brand.Flame, onSecondary = Brand.Ink,
    tertiary = Brand.Seal, onTertiary = Color.White,
    background = Color(0xFFFBF7EF), onBackground = Brand.Ink,
    surface = Color(0xFFFBF7EF), onSurface = Brand.Ink,
    surfaceVariant = Brand.Paper, onSurfaceVariant = Color(0xFF3A475C),
    error = Brand.Seal,
)
private val Dark = darkColorScheme(
    primary = Brand.Flame, onPrimary = Brand.Ink,
    secondary = Brand.FlameCore, onSecondary = Brand.Ink,
    tertiary = Color(0xFFE57366), onTertiary = Brand.Ink,
    background = Color(0xFF111A28), onBackground = Brand.Paper,
    surface = Color(0xFF111A28), onSurface = Brand.Paper,
    surfaceVariant = Brand.Ink, onSurfaceVariant = Color(0xFFD6CCB8),
)

@Composable
fun ShudengTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
