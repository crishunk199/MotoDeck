package mx.cristopher.motodeck

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Colores fuertes y fondo oscuro: se ve bien bajo el sol y no deslumbra de noche. */
object Deck {
    val Background = Color(0xFF0B0B10)
    val Card = Color(0xFF1B1B24)
    val Key = Color(0xFF262633)
    val Play = Color(0xFF1DB954)
    val Accent = Color(0xFFFF8A00)
    val Voice = Color(0xFF7C4DFF)
    val Playlist = Color(0xFF00897B)
    val Danger = Color(0xFFD32F2F)
    val TextDim = Color(0xFFB0B0C0)
}

@Composable
fun MotoDeckTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Deck.Play,
            secondary = Deck.Accent,
            background = Deck.Background,
            surface = Deck.Card,
        ),
        content = content,
    )
}
