package air.drop.app

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils

private const val WHITE = 0xFFFFFFFF.toInt()
private const val BLACK = 0xFF000000.toInt()

private fun blend(a: Int, b: Int, ratio: Float) = Color(ColorUtils.blendARGB(a, b, ratio))
private fun onColor(c: Color) = if (c.luminance() > 0.5f) Color(0xFF101010) else Color.White

fun buildScheme(accentArgb: Int, dark: Boolean): ColorScheme {
    val a = accentArgb
    return if (!dark) {
        val primary = if (Color(a).luminance() > 0.45f) blend(a, BLACK, 0.35f) else Color(a)
        val p = primary.toArgb()
        lightColorScheme(
            primary = primary, onPrimary = onColor(primary),
            primaryContainer = blend(WHITE, p, 0.22f), onPrimaryContainer = blend(p, BLACK, 0.6f),
            secondary = primary, onSecondary = onColor(primary),
            secondaryContainer = blend(WHITE, p, 0.16f), onSecondaryContainer = blend(p, BLACK, 0.6f),
            tertiary = primary, onTertiary = onColor(primary),
            background = blend(WHITE, p, 0.03f), onBackground = Color(0xFF1C1B1F),
            surface = blend(WHITE, p, 0.03f), onSurface = Color(0xFF1C1B1F),
            surfaceVariant = blend(WHITE, p, 0.10f), onSurfaceVariant = Color(0xFF49454F),
            surfaceTint = primary,
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = blend(WHITE, p, 0.04f),
            surfaceContainer = blend(WHITE, p, 0.07f),
            surfaceContainerHigh = blend(WHITE, p, 0.10f),
            surfaceContainerHighest = blend(WHITE, p, 0.13f),
            outline = Color(0xFF79747E), outlineVariant = Color(0xFFCAC4D0),
        )
    } else {
        val base = 0xFF121212.toInt()
        val primary = blend(a, WHITE, 0.25f)
        darkColorScheme(
            primary = primary, onPrimary = onColor(primary),
            primaryContainer = blend(base, a, 0.45f), onPrimaryContainer = blend(a, WHITE, 0.8f),
            secondary = primary, onSecondary = onColor(primary),
            secondaryContainer = blend(base, a, 0.30f), onSecondaryContainer = blend(a, WHITE, 0.8f),
            tertiary = primary, onTertiary = onColor(primary),
            background = blend(base, a, 0.05f), onBackground = Color(0xFFE6E1E5),
            surface = blend(base, a, 0.05f), onSurface = Color(0xFFE6E1E5),
            surfaceVariant = blend(base, a, 0.14f), onSurfaceVariant = Color(0xFFCAC4D0),
            surfaceTint = primary,
            surfaceContainerLowest = blend(base, a, 0.03f),
            surfaceContainerLow = blend(base, a, 0.07f),
            surfaceContainer = blend(base, a, 0.09f),
            surfaceContainerHigh = blend(base, a, 0.12f),
            surfaceContainerHighest = blend(base, a, 0.15f),
            outline = Color(0xFF938F99), outlineVariant = Color(0xFF49454F),
        )
    }
}

@Composable
fun AirDropTheme(dark: Boolean, accent: Int, content: @Composable () -> Unit) {
    val scheme = remember(dark, accent) { buildScheme(accent, dark) }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Рамка фокуса для управления с пульта (Android TV) и клавиатуры. Ставится ПЕРЕД clickable/selectable. */
fun Modifier.tvFocus(shape: Shape = RoundedCornerShape(12.dp)): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme.primary
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .then(if (focused) Modifier.border(3.dp, color, shape) else Modifier)
}
