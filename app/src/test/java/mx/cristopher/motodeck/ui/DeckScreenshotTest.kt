package mx.cristopher.motodeck.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import app.cash.paparazzi.DeviceConfig
import com.android.resources.Density
import app.cash.paparazzi.Paparazzi
import mx.cristopher.motodeck.Assistant
import mx.cristopher.motodeck.Deck
import mx.cristopher.motodeck.DeckActions
import mx.cristopher.motodeck.DeckLayout
import mx.cristopher.motodeck.DeckUi
import mx.cristopher.motodeck.GpsBadge
import mx.cristopher.motodeck.GpsLevel
import mx.cristopher.motodeck.MapOverlay
import mx.cristopher.motodeck.MapOverlayUi
import mx.cristopher.motodeck.MotoDeckTheme
import mx.cristopher.motodeck.NowPlaying
import mx.cristopher.motodeck.RideNotification
import mx.cristopher.motodeck.VoiceMode
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Capturas de la pantalla principal (con un mapa falso de fondo) para revisar el diseño. */
class DeckScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(
        // Oppo A60: 720 x 1612, ~ 360 x 806 dp
        deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 720, screenHeight = 1612, xdpi = 320, ydpi = 320, density = Density.XHIGH),
    )

    @After fun reset() { Deck.retro = false }

    private val ui = DeckUi(
        nowPlaying = NowPlaying(title = "Caminos de la Huasteca", artist = "Trío Los Viajeros", isPlaying = true),
        lastNotification = RideNotification(1, "com.whatsapp", "WhatsApp", "Mamá", "¿Ya vienes? Te guardé comida", System.currentTimeMillis() - 120_000, false),
        voiceMode = VoiceMode.ANNOUNCE,
        hasNotificationAccess = true,
        assistantPhase = Assistant.Phase.IDLE,
        heard = "",
        playlistNames = listOf("Rock", "Banda"),
        clock = "18:42",
        battery = 64,
    )

    private val overlay = MapOverlayUi(
        gps = GpsBadge("GPS ±4 m", GpsLevel.GOOD),
        street = "Av. Juárez",
        streetSure = true,
        speed = 42,
        chips = listOf("● REC 12.4 km" to Color(0xFFD32F2F), "☀️ 27°" to Color(0xFF1B1B24)),
        live = false,
    )

    @Composable
    private fun FakeMap(mod: Modifier) {
        Box(
            mod.background(
                Brush.linearGradient(listOf(Color(0xFF1E2A33), Color(0xFF26323C), Color(0xFF1A242C)))
            )
        ) { MapOverlay(overlay) }
    }

    @Test fun principal() = paparazzi.snapshot {
        MotoDeckTheme { DeckLayout(ui, DeckActions()) { FakeMap(it) } }
    }

    @Test fun principalEscuchando() = paparazzi.snapshot {
        MotoDeckTheme {
            DeckLayout(ui.copy(assistantPhase = Assistant.Phase.LISTENING, heard = "llévame a la gasolinera"), DeckActions()) { FakeMap(it) }
        }
    }

    @Test fun principalRetro() {
        Deck.retro = true
        paparazzi.snapshot { MotoDeckTheme { DeckLayout(ui, DeckActions()) { FakeMap(it) } } }
    }

    @Test fun sinPermisoNiMusica() = paparazzi.snapshot {
        MotoDeckTheme {
            DeckLayout(
                ui.copy(nowPlaying = NowPlaying(), lastNotification = null, hasNotificationAccess = false, battery = 12),
                DeckActions(),
            ) { FakeMap(it) }
        }
    }
}
