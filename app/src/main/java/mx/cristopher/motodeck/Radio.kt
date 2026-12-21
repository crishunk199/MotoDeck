package mx.cristopher.motodeck

import android.content.Context
import android.media.AudioAttributes as SysAudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/** Una estación: [freq] es su lugar en el cuadrante (88.0–108.0), solo para sintonizar. */
data class Station(
    val id: String,
    val name: String,
    val url: String,
    val tags: String,
    val freq: Float,
)

/**
 * Radio de bulbos: estaciones por internet (Radio Browser, gratis y sin clave) acomodadas en un
 * cuadrante de FM. Mueves la aguja; entre estaciones se oye estática y, al acercarte, la
 * estación va saliendo de entre el ruido. Al sintonizar, el locutor dice qué estás oyendo.
 *
 * Todo se llama desde el hilo principal.
 */
object Radio {
    const val MIN_FREQ = 88.0f
    const val MAX_FREQ = 108.0f
    /** Qué tan cerca (MHz) hay que estar de una estación para empezar a oírla. */
    private const val CAPTURE = 0.35f

    val stations = MutableStateFlow<List<Station>>(emptyList())
    val on = MutableStateFlow(false)
    val freq = MutableStateFlow(96.5f)
    /** Estación sintonizada (aunque sea con ruido). */
    val tuned = MutableStateFlow<Station?>(null)
    /** 0..1: qué tan limpia se oye. */
    val signal = MutableStateFlow(0f)
    val status = MutableStateFlow("Apagada")
    val loading = MutableStateFlow(false)

    private var player: ExoPlayer? = null
    private var playingId: String? = null
    private var file: File? = null
    private val main = Handler(Looper.getMainLooper())
    private var announcedId: String? = null
    private val noise = StaticNoise()

    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "radio.json")
        file = f
        if (f.exists()) runCatching { stations.value = parseStored(JSONArray(f.readText())) }
        freq.value = Prefs.radioFreq(ctx)
    }

    // ------------------------------------------------------------------ control

    fun toggle(ctx: Context) = if (on.value) turnOff(ctx) else turnOn(ctx)

    fun turnOn(ctx: Context) {
        init(ctx)
        if (on.value) return
        on.value = true
        // La música de Spotify se calla (la radio toma el audio)
        RideState.controller?.transportControls?.pause()
        noise.start()
        retune(ctx, announce = true)
    }

    fun turnOff(ctx: Context) {
        if (!on.value) return
        on.value = false
        noise.stop()
        player?.stop()
        playingId = null
        tuned.value = null
        signal.value = 0f
        status.value = "Apagada"
        announcedId = null
        Prefs.setRadioFreq(ctx, freq.value)
    }

    /** Mover la aguja (desde la perilla o el cuadrante). */
    fun tuneTo(ctx: Context, f: Float) {
        freq.value = f.coerceIn(MIN_FREQ, MAX_FREQ)
        if (on.value) retune(ctx, announce = true)
    }

    /** Brinca a la siguiente estación (o la anterior). */
    fun seek(ctx: Context, forward: Boolean) {
        val list = stations.value
        if (list.isEmpty()) { status.value = "Sin estaciones: actualízalas con datos"; return }
        val cur = freq.value
        val target = if (forward) list.firstOrNull { it.freq > cur + 0.05f } ?: list.first()
        else list.lastOrNull { it.freq < cur - 0.05f } ?: list.last()
        if (!on.value) turnOn(ctx)
        tuneTo(ctx, target.freq)
    }

    private fun retune(ctx: Context, announce: Boolean) {
        val f = freq.value
        val near = stations.value.minByOrNull { abs(it.freq - f) }
        val dist = near?.let { abs(it.freq - f) } ?: Float.MAX_VALUE
        if (near == null || dist > CAPTURE) {
            // Puro ruido
            tuned.value = null
            signal.value = 0f
            noise.setLevel(0.55f)
            player?.volume = 0f
            status.value = if (stations.value.isEmpty()) "Sin estaciones: actualízalas con datos" else "Buscando…"
            return
        }
        val s = 1f - dist / CAPTURE   // 0 en la orilla, 1 justo encima
        tuned.value = near
        signal.value = s
        noise.setLevel(0.55f * (1f - s) * (1f - s))
        if (playingId != near.id) play(ctx, near)
        player?.volume = s * s
        // Locutor: al quedarse un momento en la estación
        if (announce && s > 0.8f && announcedId != near.id) {
            val id = near.id
            main.removeCallbacksAndMessages(ANNOUNCE)
            main.postAtTime({
                if (on.value && tuned.value?.id == id && announcedId != id) {
                    announcedId = id
                    if (Prefs.radioHost(ctx)) Speaker.say(hostLine(near))
                }
            }, ANNOUNCE, android.os.SystemClock.uptimeMillis() + 1500)
        }
    }

    private val ANNOUNCE = Any()

    private fun play(ctx: Context, st: Station) {
        val p = player ?: ExoPlayer.Builder(ctx.applicationContext).build().also { pl ->
            pl.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            pl.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    val t = tuned.value
                    status.value = when (state) {
                        Player.STATE_BUFFERING -> "Sintonizando…"
                        Player.STATE_READY -> t?.let { "En el aire" } ?: "Buscando…"
                        else -> status.value
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    status.value = "Esta estación no transmite ahora. Prueba otra"
                    playingId = null
                }
            })
            player = pl
        }
        playingId = st.id
        p.setMediaItem(MediaItem.fromUri(st.url))
        p.prepare()
        p.playWhenReady = true
        status.value = "Sintonizando…"
    }

    private fun hostLine(st: Station): String {
        val c = Calendar.getInstance()
        val h = c.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val m = c.get(Calendar.MINUTE)
        val hora = if (m == 0) "Son las $h en punto" else "Son las $h con $m"
        val greet = when (c.get(Calendar.HOUR_OF_DAY)) { in 5..11 -> "Buenos días"; in 12..18 -> "Buenas tardes"; else -> "Buenas noches" }
        val dial = String.format(Locale.US, "%.1f", st.freq).replace(".", " punto ")
        val genre = st.tags.split(",").firstOrNull { it.isNotBlank() }?.trim()?.let { ", música $it" } ?: ""
        val lines = listOf(
            "$greet, motociclista. Estás en el $dial, ${st.name}$genre. $hora. Maneja con cuidado.",
            "Aquí ${st.name}, en el $dial de tu cuadrante$genre. $hora.",
            "Sintonizaste ${st.name}. $hora. Ojo con los topes.",
        )
        return lines[Random.nextInt(lines.size)]
    }

    // ------------------------------------------------------------------ estaciones

    /** Descarga las estaciones más escuchadas de México (y las que suenen en la Huasteca). */
    suspend fun refresh(ctx: Context): Boolean {
        init(ctx)
        if (loading.value) return false
        loading.value = true
        status.value = "Buscando estaciones…"
        val ok = runCatching {
            val list = withContext(Dispatchers.IO) {
                val byState = runCatching { fetch("state=${URLEncoder.encode("Hidalgo", "UTF-8")}&countrycode=MX&limit=15") }.getOrDefault(emptyList())
                val popular = fetch("countrycode=MX&limit=40")
                (byState + popular).distinctBy { it.first }.take(40)
            }
            // Acomodarlas a lo largo del cuadrante, separadas
            val n = list.size
            val step = (MAX_FREQ - MIN_FREQ - 1f) / maxOf(n - 1, 1)
            stations.value = list.mapIndexed { i, (id, rest) ->
                val (name, url, tags) = rest
                val f = (MIN_FREQ + 0.5f + i * step).let { Math.round(it * 10) / 10f }
                Station(id, name, url, tags, f)
            }
            save()
            status.value = "${stations.value.size} estaciones en el cuadrante"
            if (on.value) retune(ctx, announce = true)
            true
        }.getOrElse {
            status.value = "No se pudo (${it.message ?: "sin conexión"}). Intenta con datos o WiFi"
            false
        }
        loading.value = false
        return ok
    }

    /** id → (nombre, url, géneros) */
    private fun fetch(query: String): List<Pair<String, Triple<String, String, String>>> {
        val url = "https://de1.api.radio-browser.info/json/stations/search?$query" +
            "&hidebroken=true&order=clickcount&reverse=true"
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "MotoDeck/0.9")
        if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
        val arr = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val u = o.optString("url_resolved").ifBlank { o.optString("url") }
            val name = o.optString("name").trim()
            if (u.isBlank() || name.isBlank()) null
            else o.optString("stationuuid") to Triple(name.take(40), u, o.optString("tags"))
        }
    }

    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        stations.value.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("name", it.name); put("url", it.url); put("tags", it.tags); put("freq", it.freq.toDouble())
            })
        }
        runCatching { f.writeText(arr.toString()) }
    }

    private fun parseStored(arr: JSONArray) = (0 until arr.length()).mapNotNull { i ->
        runCatching {
            val o = arr.getJSONObject(i)
            Station(o.getString("id"), o.getString("name"), o.getString("url"), o.optString("tags"), o.getDouble("freq").toFloat())
        }.getOrNull()
    }.sortedBy { it.freq }
}

/**
 * Estática de radio vieja: ruido filtrado con algún chasquido, generado en vivo
 * (no ocupa archivos). [setLevel] 0 = callada, 1 = a todo.
 */
private class StaticNoise {
    private val rate = 22_050
    @Volatile private var level = 0f
    @Volatile private var running = false
    private var thread: Thread? = null

    fun setLevel(v: Float) { level = v.coerceIn(0f, 1f) }

    fun start() {
        if (running) return
        running = true
        thread = Thread({
            val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    SysAudioAttributes.Builder().setUsage(SysAudioAttributes.USAGE_MEDIA)
                        .setContentType(SysAudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, 4096))
                .build()
            track.play()
            val buf = ShortArray(1024)
            var lp = 0f
            var gain = 0f
            val rnd = Random(System.nanoTime())
            while (running) {
                for (i in buf.indices) {
                    gain += (level - gain) * 0.002f // sin brincos de volumen
                    val white = rnd.nextFloat() * 2f - 1f
                    lp += (white - lp) * 0.35f        // le quita lo chillón
                    var v = lp * 0.8f + white * 0.2f
                    if (rnd.nextInt(4000) == 0) v += (rnd.nextFloat() - 0.5f) * 3f // chasquido
                    buf[i] = (v.coerceIn(-1f, 1f) * gain * 12_000).toInt().toShort()
                }
                track.write(buf, 0, buf.size)
            }
            runCatching { track.stop() }
            track.release()
        }, "motodeck-estatica").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        thread = null
    }
}
