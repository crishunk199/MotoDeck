package mx.cristopher.motodeck

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Colores de la app. Hay dos estilos:
 *  - Normal: colores fuertes sobre fondo oscuro.
 *  - Terminal retro: verde fósforo sobre negro, como monitor viejo.
 * Como `retro` es estado de Compose, cambiarlo repinta toda la app al instante.
 */
object Deck {
    var retro by mutableStateOf(false)

    // Paleta retro
    private val Phosphor = Color(0xFF4DFF85)
    private val PhosphorDim = Color(0xFF2BB35A)
    private val RetroBlack = Color(0xFF050A06)
    private val RetroPanel = Color(0xFF0B160D)
    private val Amber = Color(0xFFFFC23C)

    val Background get() = if (retro) RetroBlack else Color(0xFF0B0B10)
    val Card get() = if (retro) RetroPanel else Color(0xFF1B1B24)
    val Key get() = if (retro) RetroPanel else Color(0xFF262633)
    val Play get() = if (retro) Phosphor else Color(0xFF1DB954)
    val Accent get() = if (retro) Amber else Color(0xFFFF8A00)
    val Assistant get() = if (retro) Amber else Color(0xFF2962FF)
    val Voice get() = if (retro) Color(0xFF12401F) else Color(0xFF7C4DFF)
    val Playlist get() = if (retro) RetroPanel else Color(0xFF00897B)
    val Danger get() = if (retro) Color(0xFFFF5A3C) else Color(0xFFD32F2F)
    val Text get() = if (retro) Phosphor else Color.White
    val TextDim get() = if (retro) PhosphorDim else Color(0xFFB0B0C0)
    val Border get() = if (retro) PhosphorDim else Color.Transparent

    /** Texto sobre un botón: en retro, el botón verde lleno lleva letra negra. */
    fun onKey(bg: Color) = if (retro && (bg == Phosphor || bg == Amber)) RetroBlack else Text

    /** Esquinas: redondas en normal, casi cuadradas en retro. */
    val radius get() = if (retro) 6.dp else 20.dp

    /** Filtro verde monocromo para la carátula del disco en modo retro. */
    val artFilter: ColorFilter?
        get() = if (!retro) null else ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    0.05f, 0.10f, 0.02f, 0f, 0f,
                    0.30f, 0.59f, 0.11f, 0f, 10f,
                    0.10f, 0.20f, 0.04f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )
}

/** Borde tipo consola (solo en modo retro). */
fun Modifier.deckBorder(shape: Shape): Modifier =
    if (Deck.retro) this.border(2.dp, Deck.Border, shape) else this

@Composable
fun MotoDeckTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Deck.Play,
            secondary = Deck.Accent,
            background = Deck.Background,
            surface = Deck.Card,
        ),
    ) {
        val font = if (Deck.retro) FontFamily.Monospace else FontFamily.Default
        ProvideTextStyle(LocalTextStyle.current.copy(fontFamily = font)) {
            val night by NightMode.isNight.collectAsState()
            Box(Modifier.fillMaxSize().crtEffect(day = !night)) { content() }
        }
    }
}

/** Líneas de monitor viejo + orillas oscurecidas, encima de todo (solo retro). */
private fun Modifier.crtEffect(day: Boolean): Modifier = drawWithContent {
    drawContent()
    if (!Deck.retro) return@drawWithContent
    // De día: líneas más leves y separadas, sin oscurecer las orillas
    val gap = (if (day) 4 else 3).dp.toPx()
    val lineAlpha = if (day) 0.08f else 0.22f
    var y = 0f
    while (y < size.height) {
        drawLine(Color.Black.copy(alpha = lineAlpha), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        y += gap
    }
    if (day) return@drawWithContent
    drawRect(
        Brush.radialGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
            center = Offset(size.width / 2, size.height / 2),
            radius = maxOf(size.width, size.height) * 0.75f,
        )
    )
}
