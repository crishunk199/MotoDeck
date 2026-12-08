package mx.cristopher.motodeck

import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Locale

/**
 * Viaje en vivo: manda tu ubicación a un canal de ntfy.sh y tu familia la ve en una
 * página web (GitHub Pages), sin instalar nada.
 *
 * - Canal aleatorio de 24 caracteres: imposible de adivinar (en ntfy, el nombre es la "contraseña").
 * - ntfy gratis permite ~250 mensajes al día, así que se manda cada 60 s
 *   (o cada 30 s si avanzaste más de 300 m). Unas 2–4 horas de viaje por día.
 * - Se apaga solo si te quedas parado 15 minutos (ya llegaste).
 */
object LiveShare {
    const val VIEWER = "https://crishunk199.github.io/MotoDeck/live.html"

    val active = MutableStateFlow(false)
    val sentCount = MutableStateFlow(0)
    val lastError = MutableStateFlow<String?>(null)
    var topic: String = ""
        private set

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastSentMs = 0L
    private var lastSentLoc: Location? = null
    private var backoffUntil = 0L
    private var stoppedSince = 0L
    private var movedM = 0f
    private var prevLoc: Location? = null

    fun viewerUrl() = "$VIEWER#$topic"

    /** Desde la pantalla: crea el canal, manda el link y arranca el servicio en segundo plano. */
    fun begin(ctx: Context) {
        start(ctx)
        RecordingService.startShare(ctx)
    }

    /** Crea el canal y abre el menú para mandar el link por WhatsApp, etc. */
    fun start(ctx: Context) {
        if (active.value) { shareLink(ctx); return }
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"
        val rnd = SecureRandom()
        topic = "motodeck-" + (1..24).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        lastSentMs = 0L; lastSentLoc = null; backoffUntil = 0L
        stoppedSince = 0L; movedM = 0f; prevLoc = null
        sentCount.value = 0; lastError.value = null
        active.value = true
        LocationHub.location.value?.let { send(it) }
        shareLink(ctx)
    }

    fun shareLink(ctx: Context) {
        val text = "Sigue mi viaje en vivo 🏍️\n${viewerUrl()}"
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        ctx.startActivity(Intent.createChooser(i, "Mandar link del viaje").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun stop() {
        if (!active.value) return
        active.value = false
        val t = topic
        io.launch { runCatching { publish(t, JSONObject().put("end", true).toString()) } }
    }

    /** Devuelve true si se debe detener solo (ya llegaste). */
    fun onLocation(ctx: Context, loc: Location): Boolean {
        if (!active.value || loc.provider != LocationManager.GPS_PROVIDER) return false
        val now = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f

        prevLoc?.let { if (kmh > 3f) movedM += it.distanceTo(loc) }
        prevLoc = loc
        // Auto-apagado: parado 15 min después de haber avanzado algo
        if (kmh < 3f) {
            if (stoppedSince == 0L) stoppedSince = now
            if (movedM > 500f && now - stoppedSince > 15 * 60_000) {
                stop()
                Speaker.alert(ctx, "Llegaste. Terminé de compartir tu viaje en vivo")
                return true
            }
        } else stoppedSince = 0L

        if (now < backoffUntil) return false
        val since = now - lastSentMs
        val far = lastSentLoc?.distanceTo(loc)?.let { it > 300f } ?: true
        if (since >= 60_000 || (far && since >= 30_000)) send(loc)
        return false
    }

    private fun send(loc: Location) {
        lastSentMs = System.currentTimeMillis()
        lastSentLoc = loc
        val t = topic
        val body = JSONObject().apply {
            put("lat", String.format(Locale.US, "%.6f", loc.latitude).toDouble())
            put("lon", String.format(Locale.US, "%.6f", loc.longitude).toDouble())
            put("spd", if (loc.hasSpeed()) (loc.speed * 3.6f).toInt() else 0)
            put("brg", if (loc.hasBearing()) loc.bearing.toInt() else 0)
            put("acc", loc.accuracy.toInt())
            put("t", loc.time)
        }.toString()
        io.launch {
            runCatching { publish(t, body) }
                .onSuccess { sentCount.value++; lastError.value = null }
                .onFailure {
                    lastError.value = it.message
                    if (it.message?.contains("429") == true) backoffUntil = System.currentTimeMillis() + 120_000
                }
        }
    }

    private fun publish(topic: String, body: String) {
        val c = URL("https://ntfy.sh/$topic").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
        c.setRequestProperty("Cache", "yes")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        c.disconnect()
        if (code !in 200..299) throw RuntimeException("HTTP $code")
    }
}
