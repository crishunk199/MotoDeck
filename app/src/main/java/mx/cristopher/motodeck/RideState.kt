package mx.cristopher.motodeck

import android.content.Context
import android.graphics.Bitmap
import android.media.session.MediaController
import kotlinx.coroutines.flow.MutableStateFlow

/** Lo que está sonando ahorita. */
data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val appPackage: String = "",
    val art: Bitmap? = null,
)

/** Una notificación que ya pasó el filtro. */
data class RideNotification(
    val id: Long,
    val appPackage: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val time: Long,
    val isCall: Boolean,
)

enum class VoiceMode(val label: String, val shortLabel: String) {
    OFF("Voz apagada", "Sin voz"),
    ANNOUNCE("Voz: solo quién", "Quién"),
    FULL("Voz: lee todo", "Todo"),
}

/**
 * Estado compartido entre el servicio de notificaciones y la pantalla.
 * El servicio escribe, la pantalla solo observa.
 */
object RideState {
    val nowPlaying = MutableStateFlow(NowPlaying())
    val notifications = MutableStateFlow<List<RideNotification>>(emptyList())
    val voiceMode = MutableStateFlow(VoiceMode.ANNOUNCE)
    val hasNotificationAccess = MutableStateFlow(false)
    val listenerConnected = MutableStateFlow(false)
    /** true desde que abres la app hasta que tocas "Salir". */
    val sessionActive = MutableStateFlow(false)
    /** true mientras la app está en pantalla (para elegir cómo escuchar). */
    val uiVisible = MutableStateFlow(false)

    @Volatile var controller: MediaController? = null
    @Volatile var service: RideNotificationService? = null

    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        voiceMode.value = Prefs.voiceMode(context)
        OfflineMap.lightStyle.value = Prefs.mapLight(context)
        Deck.retro = Prefs.retro(context)
    }
}
