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
    primaryContainer = Color(0xFFDCE3EE), onPrimaryContainer = Brand.Ink,
    secondary = Brand.Flame, onSecondary = Brand.Ink,
    secondaryContainer = Brand.FlameCore, onSecondaryContainer = Brand.Ink,
    tertiaryContainer = Color(0xFFF6D5D1), onTertiaryContainer = Color(0xFF5C1A12),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF8F2E6),
    surfaceContainer = Color(0xFFF4EBD9), surfaceContainerHigh = Color(0xFFEFE4CF),
    surfaceContainerHighest = Color(0xFFE9DDC5), outline = Color(0xFF8A8172), outlineVariant = Color(0xFFD9CEB9),
    tertiary = Brand.Seal, onTertiary = Color.White,
    background = Color(0xFFFBF7EF), onBackground = Brand.Ink,
    surface = Color(0xFFFBF7EF), onSurface = Brand.Ink,
    surfaceVariant = Brand.Paper, onSurfaceVariant = Color(0xFF3A475C),
    error = Brand.Seal,
)
private val Dark = darkColorScheme(
    primary = Brand.Flame, onPrimary = Brand.Ink,
    primaryContainer = Color(0xFF3A4B66), onPrimaryContainer = Brand.Paper,
    secondary = Brand.FlameCore, onSecondary = Brand.Ink,
    secondaryContainer = Color(0xFF5A4520), onSecondaryContainer = Brand.FlameCore,
    tertiaryContainer = Color(0xFF5C1A12), onTertiaryContainer = Color(0xFFF6D5D1),
    surfaceContainerLowest = Color(0xFF0B121C), surfaceContainerLow = Color(0xFF162131),
    surfaceContainer = Color(0xFF1B2A41), surfaceContainerHigh = Color(0xFF22324B),
    surfaceContainerHighest = Color(0xFF2A3B56), outline = Color(0xFF8C97A8), outlineVariant = Color(0xFF3A475C),
    tertiary = Color(0xFFE57366), onTertiary = Brand.Ink,
    background = Color(0xFF111A28), onBackground = Brand.Paper,
    surface = Color(0xFF111A28), onSurface = Brand.Paper,
    surfaceVariant = Brand.Ink, onSurfaceVariant = Color(0xFFD6CCB8),
)

@Composable
fun ShudengTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
