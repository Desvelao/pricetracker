package app.example.pricetracker.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import app.example.pricetracker.data.repo.ThemeMode

private val Teal = Color(0xFF0F766E)

private val Light = lightColorScheme(
    primary = Teal, onPrimary = Color.White,
    primaryContainer = Color(0xFFD6EFEA), onPrimaryContainer = Color(0xFF00201D),
    secondary = Teal, onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6EFEA), onSecondaryContainer = Color(0xFF00201D),
    background = Color(0xFFF7F8F5), onBackground = Color(0xFF14201C),
    surface = Color(0xFFF7F8F5), onSurface = Color(0xFF14201C),
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE8ECE6),
    // Keep surfaceVariant different from the surface containers, or text on cards turns muted.
    surfaceVariant = Color(0xFFDDE3DC), onSurfaceVariant = Color(0xFF4F5A53),
    outline = Color(0xFF6F7B73),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5FD4C7), onPrimary = Color(0xFF00201D),
    primaryContainer = Color(0xFF0B4F49), onPrimaryContainer = Color(0xFFD6EFEA),
    secondary = Color(0xFF5FD4C7), onSecondary = Color(0xFF00201D),
    secondaryContainer = Color(0xFF0B4F49), onSecondaryContainer = Color(0xFFD6EFEA),
    background = Color(0xFF0F1512), onBackground = Color(0xFFE3EAE5),
    surface = Color(0xFF0F1512), onSurface = Color(0xFFE3EAE5),
    surfaceContainer = Color(0xFF1A221E), surfaceContainerHigh = Color(0xFF242E29),
    surfaceVariant = Color(0xFF3A4540), onSurfaceVariant = Color(0xFFB4C0B8),
    outline = Color(0xFF8A968D),
)

/** Colours with meaning that Material's scheme has no slot for. */
data class PriceColors(val cheapest: Color, val warning: Color, val warningContainer: Color, val onWarningContainer: Color, val priceDown: Color, val priceUp: Color)

private val LightPrice = PriceColors(cheapest = Color(0xFF15803D), warning = Color(0xFF8A4B08), warningContainer = Color(0xFFFBEBD3), onWarningContainer = Color(0xFF5B3205), priceDown = Color(0xFF15803D), priceUp = Color(0xFFB3261E))
private val DarkPrice = PriceColors(cheapest = Color(0xFF6FD08C), warning = Color(0xFFF2B866), warningContainer = Color(0xFF4A3410), onWarningContainer = Color(0xFFF6DDB5), priceDown = Color(0xFF6FD08C), priceUp = Color(0xFFF2B8B5))

@Composable
fun resolveDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

val LocalPriceColors = androidx.compose.runtime.staticCompositionLocalOf { LightPrice }

@Composable
fun PriceTrackerTheme(dark: Boolean, content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalPriceColors provides if (dark) DarkPrice else LightPrice) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
    }
}
