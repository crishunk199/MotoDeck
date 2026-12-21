package mx.cristopher.motodeck

import android.content.Context
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Voz para los avisos de manejo (topes, lluvia, descanso).
 * Baja el volumen de la música mientras habla.
 */
object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var audio: AudioManager? = null
    private var focus: AudioFocusRequest? = null
    private val pending = mutableListOf<Pair<String, (() -> Unit)?>>()
    /** Qué hacer cuando termine de decir cada frase (p. ej. ponerse a escuchar). */
    private val callbacks = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Estado para mostrar en Ajustes: "Lista (Google, español)", "Iniciando…", "Error…". */
    val status = kotlinx.coroutines.flow.MutableStateFlow("Iniciando…")

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun init(ctx: Context) {
        if (tts != null) return
        val app = ctx.applicationContext
        audio = app.getSystemService(AudioManager::class.java)
        // Preferimos el motor de Google (los de algunas marcas no traen español)
        val google = "com.google.android.tts"
        val hasGoogle = runCatching { app.packageManager.getPackageInfo(google, 0) }.isSuccess
        val listener = TextToSpeech.OnInitListener { st ->
            if (st != TextToSpeech.SUCCESS) {
                status.value = "Error: no arrancó el motor de voz. Instala \"Servicios de voz de Google\" desde Play Store."
                return@OnInitListener
            }
            val t = tts ?: return@OnInitListener
            var r = t.setLanguage(Locale("es", "MX"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) r = t.setLanguage(Locale("es"))
            val lang = if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                "sin español (hablará en otro idioma)" else "español"
            status.value = "Lista · ${t.defaultEngine.substringAfterLast('.')} · $lang"
            t.setAudioAttributes(attrs)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { release(); fire(id) }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { release(); fire(id) }
            })
            ready = true
            pending.forEach { (t, cb) -> say(t, cb) }
            pending.clear()
        }
        tts = if (hasGoogle) TextToSpeech(app, listener, google) else TextToSpeech(app, listener)
    }

    /** Dice un aviso si los avisos por voz están activos. */
    fun alert(ctx: Context, text: String) {
        if (!Prefs.voiceAlerts(ctx)) return
        say(text)
    }

    fun say(text: String, onDone: (() -> Unit)? = null) {
        val t = tts
        if (t == null || !ready) { if (pending.size < 10) pending.add(text to onDone); return }
        val a = audio ?: return
        val req = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).build().also { focus = it }
        a.requestAudioFocus(req)
        val id = "say-${System.nanoTime()}"
        if (onDone != null) callbacks[id] = onDone
        t.speak(text.take(400), TextToSpeech.QUEUE_ADD, null, id)
    }

    val isSpeaking get() = tts?.isSpeaking == true

    /** Calla lo que esté diciendo (para escuchar al asistente). */
    fun stop() {
        pending.clear()
        callbacks.clear()
        tts?.stop()
        release()
    }

    private fun fire(id: String?) {
        val cb = id?.let { callbacks.remove(it) } ?: return
        mainHandler.post(cb)
    }

    private fun release() {
        if (tts?.isSpeaking == true) return
        focus?.let { audio?.abandonAudioFocusRequest(it) }
    }
}

/** Utilidades de geografía. */
object Geo {
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val r = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, r)
        return r[0]
    }

    /** Rumbo de 1 a 2 en grados (0 = norte, 90 = este). */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return ((Math.toDegrees(atan2(y, x)) + 360) % 360).toFloat()
    }

    /** Diferencia entre dos rumbos, de -180 a 180. */
    fun angleDiff(a: Float, b: Float): Float = ((a - b + 540) % 360) - 180

    fun cardinal(deg: Float): String {
        val names = listOf("norte", "noreste", "este", "sureste", "sur", "suroeste", "oeste", "noroeste")
        return names[(((deg + 22.5f) % 360) / 45).toInt().coerceIn(0, 7)]
    }

    fun spokenDistance(m: Float): String = when {
        m < 1000 -> "${((m / 50).toInt() * 50).coerceAtLeast(50)} metros"
        else -> String.format(Locale.US, "%.1f kilómetros", m / 1000)
    }
}
