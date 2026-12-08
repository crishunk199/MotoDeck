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
    private val pending = mutableListOf<String>()

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun init(ctx: Context) {
        if (tts != null) return
        val app = ctx.applicationContext
        audio = app.getSystemService(AudioManager::class.java)
        tts = TextToSpeech(app) { status ->
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            val t = tts ?: return@TextToSpeech
            val r = t.setLanguage(Locale("es", "MX"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) t.setLanguage(Locale("es"))
            t.setAudioAttributes(attrs)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) = release()
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = release()
            })
            ready = true
            pending.forEach { say(it) }
            pending.clear()
        }
    }

    /** Dice un aviso si los avisos por voz están activos. */
    fun alert(ctx: Context, text: String) {
        if (!Prefs.voiceAlerts(ctx)) return
        say(text)
    }

    fun say(text: String) {
        val t = tts
        if (t == null || !ready) { pending.add(text); return }
        val a = audio ?: return
        val req = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).build().also { focus = it }
        a.requestAudioFocus(req)
        t.speak(text, TextToSpeech.QUEUE_ADD, null, "alert-${System.nanoTime()}")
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
