package dev.flecart.reading.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 书灯 Shudeng brand palette, "jade & ink" (CONTRACT: use these, don't invent colors per feature).
 * The names predate the palette: [Flame] is the jade accent, [FlameCore] its light tint.
 */
object Brand {
    val Ink = Color(0xFF1F2328)
    val Paper = Color(0xFFFAFAF7)
    val Flame = Color(0xFF2E7D6B)
    val FlameCore = Color(0xFFD3EBE3)
    val Seal = Color(0xFFD64545)

    /** Word-status tints for the reader (background behind the word). */
    val WordNew = Color(0x2ED64545)       // red, light: unknown word
    val WordLearning = Color(0x40E0A526)  // amber, light: in SRS
    val WordKnown = Color.Transparent
}

private val Light = lightColorScheme(
    primary = Brand.Flame, onPrimary = Color.White,
    primaryContainer = Brand.FlameCore, onPrimaryContainer = Color(0xFF0E3B31),
    secondary = Color(0xFF4A5560), onSecondary = Color.White,
    secondaryContainer = Brand.FlameCore, onSecondaryContainer = Color(0xFF0E3B31),
    tertiary = Brand.Seal, onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF8DADA), onTertiaryContainer = Color(0xFF5A1414),
    background = Brand.Paper, onBackground = Brand.Ink,
    surface = Brand.Paper, onSurface = Brand.Ink,
    surfaceVariant = Color(0xFFEEF1EF), onSurfaceVariant = Color(0xFF4A5560),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F6F4),
    surfaceContainer = Color(0xFFEFF2F0), surfaceContainerHigh = Color(0xFFE9EDEA),
    surfaceContainerHighest = Color(0xFFE2E7E4), outline = Color(0xFF7D8781), outlineVariant = Color(0xFFD5DCD8),
    error = Brand.Seal,
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7CC4B0), onPrimary = Color(0xFF00382D),
    primaryContainer = Color(0xFF1D5246), onPrimaryContainer = Brand.FlameCore,
    secondary = Color(0xFFB8C2BD), onSecondary = Color(0xFF232A27),
    secondaryContainer = Color(0xFF1D5246), onSecondaryContainer = Brand.FlameCore,
    tertiary = Color(0xFFF08A8A), onTertiary = Color(0xFF4A0E0E),
    tertiaryContainer = Color(0xFF5A1414), onTertiaryContainer = Color(0xFFF8DADA),
    background = Color(0xFF121614), onBackground = Color(0xFFE4E8E6),
    surface = Color(0xFF121614), onSurface = Color(0xFFE4E8E6),
    surfaceVariant = Color(0xFF242B28), onSurfaceVariant = Color(0xFFBFC8C3),
    surfaceContainerLowest = Color(0xFF0C0F0E), surfaceContainerLow = Color(0xFF1A1F1D),
    surfaceContainer = Color(0xFF1E2421), surfaceContainerHigh = Color(0xFF252C29),
    surfaceContainerHighest = Color(0xFF2E3532), outline = Color(0xFF89938E), outlineVariant = Color(0xFF3B4440),
)

@Composable
fun ShudengTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
