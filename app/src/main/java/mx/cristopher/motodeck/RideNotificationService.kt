package mx.cristopher.motodeck

import android.app.Notification
import android.content.ComponentName
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * El corazón de la app. Android lo mantiene vivo mientras tenga el permiso
 * de "acceso a notificaciones". Con ese mismo permiso podemos:
 *  1. Leer las notificaciones de otras apps.
 *  2. Ver y controlar lo que suena (Spotify o cualquier reproductor).
 */
class RideNotificationService : NotificationListenerService() {

    private lateinit var audio: AudioManager
    private lateinit var sessionManager: MediaSessionManager
    private var currentController: MediaController? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Para no repetir el mismo mensaje (WhatsApp actualiza mucho sus notificaciones). */
    private val recentKeys = LinkedHashMap<String, Long>()

    private val component by lazy { ComponentName(this, RideNotificationService::class.java) }

    private val speechAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> pickController(list) }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishNowPlaying()
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            publishNowPlaying()
            // Si otro reproductor empezó a sonar, cambiamos a ese
            refreshSessions()
        }
        override fun onSessionDestroyed() = refreshSessions()
    }

    // ---------------- Ciclo de vida ----------------

    override fun onCreate() {
        super.onCreate()
        RideState.init(this)
        audio = getSystemService(AudioManager::class.java)
        sessionManager = getSystemService(MediaSessionManager::class.java)
        Speaker.init(this)
    }

    override fun onListenerConnected() {
        RideState.service = this
        RideState.listenerConnected.value = true
        RideState.hasNotificationAccess.value = true
        runCatching {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, component, mainHandler)
        }
        refreshSessions()
    }

    override fun onListenerDisconnected() {
        RideState.listenerConnected.value = false
        runCatching { sessionManager.removeOnActiveSessionsChangedListener(sessionsListener) }
        // ColorOS a veces corta el servicio: pedimos que nos vuelva a conectar
        requestRebind(component)
    }

    override fun onDestroy() {
        if (RideState.service === this) RideState.service = null
        currentController?.unregisterCallback(mediaCallback)
        super.onDestroy()
    }

    // ---------------- Música ----------------

    private fun refreshSessions() {
        val list = runCatching { sessionManager.getActiveSessions(component) }.getOrNull()
        pickController(list)
    }

    /** Elige qué reproductor controlar: el que esté sonando, si no Spotify, si no el primero. */
    private fun pickController(list: List<MediaController>?) {
        val sessions = list.orEmpty()
        val chosen = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull { it.packageName == Prefs.SPOTIFY }
            ?: sessions.firstOrNull()

        if (chosen?.sessionToken != currentController?.sessionToken) {
            currentController?.unregisterCallback(mediaCallback)
            currentController = chosen
            chosen?.registerCallback(mediaCallback, mainHandler)
            RideState.controller = chosen
        }
        publishNowPlaying()
    }

    private fun publishNowPlaying() {
        val c = currentController
        if (c == null) {
            RideState.nowPlaying.value = NowPlaying()
            return
        }
        val m = c.metadata
        RideState.nowPlaying.value = NowPlaying(
            title = m?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            isPlaying = c.playbackState?.state == PlaybackState.STATE_PLAYING,
            appPackage = c.packageName,
            art = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART),
        )
    }

    // ---------------- Notificaciones ----------------

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val isCall = n.category == Notification.CATEGORY_CALL

        // Filtros: resúmenes de grupo, notificaciones fijas, música, etc.
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (sbn.isOngoing && !isCall) return
        if (n.category == Notification.CATEGORY_TRANSPORT) return
        if (!isCall && !Prefs.isAllowed(this, sbn.packageName)) return

        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        // Anti-repetidos: mismo mensaje en el último minuto = se ignora
        val now = System.currentTimeMillis()
        val key = "${sbn.packageName}|$title|$text"
        recentKeys.entries.removeAll { now - it.value > 60_000 }
        if (recentKeys.containsKey(key)) return
        recentKeys[key] = now

        val item = RideNotification(
            id = now,
            appPackage = sbn.packageName,
            appLabel = appLabel(sbn.packageName),
            title = title,
            text = text,
            time = now,
            isCall = isCall,
        )
        RideState.notifications.update { (listOf(item) + it).take(30) }
        announce(item)
    }

    private fun appLabel(pkg: String): String {
        Prefs.KNOWN_APPS[pkg]?.let { return it }
        return runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrElse { if (it is PackageManager.NameNotFoundException) "Notificación" else pkg }
    }

    // ---------------- Voz ----------------

    private fun announce(n: RideNotification) {
        // Si cerraste MotoDeck con el botón de salir, ya no habla
        if (!RideState.sessionActive.value) return
        when (RideState.voiceMode.value) {
            VoiceMode.OFF -> return
            VoiceMode.ANNOUNCE -> speak(if (n.isCall) "Llamada de ${n.title}" else "${n.appLabel}, mensaje de ${n.title}")
            VoiceMode.FULL -> speak(fullPhrase(n))
        }
    }

    private fun fullPhrase(n: RideNotification): String =
        if (n.isCall) "Llamada de ${n.title}"
        else "${n.appLabel}. ${n.title} dice: ${n.text}"

    /** Lee completa la última notificación (botón "Leer último"). */
    fun readLatest() {
        val last = RideState.notifications.value.firstOrNull()
        if (last == null) speak("No hay mensajes nuevos") else speak(fullPhrase(last))
    }

    fun speak(text: String) = Speaker.say(text)
}
