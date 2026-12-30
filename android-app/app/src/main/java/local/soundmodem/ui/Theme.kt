package local.soundmodem.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily

val Black = Color(0xFF050B08)
val Panel = Color(0xFF0A1610)
val Edge = Color(0xFF1C3D2C)
val Green = Color(0xFF33FF99)
val Dim = Color(0xFF6FA88A)
val Amber = Color(0xFFFFB000)
val Cyan = Color(0xFF00E5FF)
val Red = Color(0xFFFF5A4F)

private val colors = darkColorScheme(
    primary = Green,
    onPrimary = Black,
    secondary = Amber,
    onSecondary = Black,
    tertiary = Cyan,
    background = Black,
    onBackground = Green,
    surface = Black,
    onSurface = Green,
    surfaceVariant = Panel,
    onSurfaceVariant = Dim,
    surfaceContainer = Panel,
    outline = Edge,
    error = Red,
)

private fun TextStyle.mono() = copy(fontFamily = FontFamily.Monospace)

private val typography = Typography().run {
    copy(
        titleLarge = titleLarge.mono(),
        titleMedium = titleMedium.mono(),
        bodyLarge = bodyLarge.mono(),
        bodyMedium = bodyMedium.mono(),
        bodySmall = bodySmall.mono(),
        labelLarge = labelLarge.mono(),
        labelMedium = labelMedium.mono(),
        labelSmall = labelSmall.mono(),
    )
}

@Composable
fun SoundModemTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}
