package mx.cristopher.motodeck

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes as SysAudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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

/**
 * Una estación del cuadrante.
 *  - [local]: estación de aquí, en su frecuencia FM real (se oye por internet: el cel no tiene FM).
 *  - [folder] != null: estación hecha con la música de esa carpeta del cel. Sin internet.
 */
data class Station(
    val id: String,
    val name: String,
    val url: String,
    val tags: String,
    val freq: Float,
    val local: Boolean = false,
    val folder: String? = null,
) {
    val offline get() = folder != null
}

/** Una canción del cel para las estaciones sin internet. */
private class Song(val uri: android.net.Uri, val title: String, val artist: String, val durationMs: Long)

/**
 * Radio de bulbos. Tres tipos de estación en el mismo cuadrante de FM:
 *  1. Las de Huejutla y la Huasteca, en su frecuencia real (por internet).
 *  2. Otras de México muy escuchadas, en los huecos (por internet).
 *  3. Las tuyas: cada carpeta de música del cel es una estación. Funcionan sin internet.
 * Entre estaciones se oye estática y, al acercarte, la estación sale de entre el ruido.
 * Todo se llama desde el hilo principal.
 */
object Radio {
    const val MIN_FREQ = 88.0f
    const val MAX_FREQ = 108.0f
    /** Qué tan cerca (MHz) hay que estar de una estación para empezar a oírla. */
    private const val CAPTURE = 0.3f

    /**
     * Estaciones que se oyen en Huejutla, con su frecuencia real y cómo buscarlas en Radio Browser.
     * Fuente: lista de estaciones de Hidalgo (Wikipedia) y Streema, diciembre 2026.
     */
    private data class Local(val freq: Float, val name: String, val search: List<String>)
    private val LOCALS = listOf(
        Local(90.9f, "La Que Manda 90.9", listOf("XHCY", "La Que Manda 90.9", "La Que Manda Huejutla")),
        Local(92.7f, "Hidalgo Radio · La Huasteca", listOf("La Huasteca 92.7", "Hidalgo Radio Huejutla", "Radio y Televisión de Hidalgo", "Hidalgo Radio")),
        Local(99.7f, "Radio UAEH Huejutla", listOf("UAEH Huejutla", "XHHRH", "Radio UAEH")),
        Local(101.1f, "RadiOriza", listOf("RadiOriza", "Radio Oriza")),
        Local(104.7f, "Xaltokaj Radio", listOf("Xaltokaj")),
    )

    val stations = MutableStateFlow<List<Station>>(emptyList())
    val on = MutableStateFlow(false)
    val freq = MutableStateFlow(90.9f)
    /** Estación sintonizada (aunque sea con ruido). */
    val tuned = MutableStateFlow<Station?>(null)
    /** 0..1: qué tan limpia se oye. */
    val signal = MutableStateFlow(0f)
    val status = MutableStateFlow("Apagada")
    val loading = MutableStateFlow(false)
    /** Canción que suena en una estación sin internet. */
    val songNow = MutableStateFlow<String?>(null)

    private var online = emptyList<Station>()
    private var offline = emptyList<Station>()
    private var player: ExoPlayer? = null
    private var playingId: String? = null
    private var file: File? = null
    private var appCtx: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var announcedId: String? = null
    private var songsSinceHost = 0
    private val noise = StaticNoise()
    private val ANNOUNCE = Any()

    fun init(ctx: Context) {
        if (file != null) return
        appCtx = ctx.applicationContext
        val f = File(ctx.filesDir, "radio.json")
        file = f
        if (f.exists()) runCatching { online = parseStored(JSONArray(f.readText())) }
        freq.value = Prefs.radioFreq(ctx)
        scanMusic(ctx)
    }

    fun hasMusicPermission(ctx: Context) = ctx.checkSelfPermission(musicPermission) == PackageManager.PERMISSION_GRANTED

    val musicPermission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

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
        songNow.value = null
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
        if (list.isEmpty()) { status.value = "Sin estaciones todavía"; return }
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
            songNow.value = null
            noise.setLevel(0.55f)
            player?.volume = 0f
            status.value = if (stations.value.isEmpty()) "Sin estaciones todavía" else "Buscando…"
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
            }, ANNOUNCE, SystemClock.uptimeMillis() + 1500)
        }
    }

    private fun ensurePlayer(ctx: Context): ExoPlayer = player ?: ExoPlayer.Builder(ctx.applicationContext).build().also { pl ->
        pl.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus = */ true,
        )
        pl.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                status.value = when (state) {
                    Player.STATE_BUFFERING -> "Sintonizando…"
                    Player.STATE_READY -> when {
                        tuned.value == null -> "Buscando…"
                        tuned.value?.offline == true -> "Tu música · sin internet"
                        else -> "En el aire"
                    }
                    else -> status.value
                }
            }
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                val md = item?.mediaMetadata
                songNow.value = md?.title?.let { t -> listOfNotNull(t, md.artist).joinToString(" · ") }
                // En tus estaciones, el locutor sale cada 3 canciones
                val st = tuned.value ?: return
                if (!st.offline || reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
                songsSinceHost++
                val c = appCtx ?: return
                if (songsSinceHost >= 3 && Prefs.radioHost(c)) {
                    songsSinceHost = 0
                    val prevIdx = pl.previousMediaItemIndex
                    val prev = if (prevIdx != C.INDEX_UNSET) pl.getMediaItemAt(prevIdx).mediaMetadata else null
                    val fue = prev?.title?.let { "Eso fue $it" + (prev.artist?.let { a -> " de $a" } ?: "") + ". " } ?: ""
                    Speaker.say("${fue}Sigues en ${st.name}. ${hourLine()}.")
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                val t = tuned.value
                status.value = if (t != null && !t.offline) "No hay señal de internet para esta estación. Prueba una de tu música"
                else "No pude tocar esta estación"
                playingId = null
            }
        })
        player = pl
    }

    private fun play(ctx: Context, st: Station) {
        val p = ensurePlayer(ctx)
        playingId = st.id
        songsSinceHost = 0
        if (st.folder != null) {
            val songs = songsIn(ctx, st.folder).shuffled()
            if (songs.isEmpty()) { status.value = "Esa carpeta ya no tiene canciones"; return }
            p.setMediaItems(songs.map {
                MediaItem.Builder().setUri(it.uri)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(it.title).setArtist(it.artist).build())
                    .build()
            })
            p.repeatMode = Player.REPEAT_MODE_ALL
            // Como radio de verdad: ya iba a la mitad de una canción
            val first = songs.first()
            p.seekTo(0, if (first.durationMs > 60_000) Random.nextLong(first.durationMs / 5, first.durationMs / 2) else 0L)
        } else {
            songNow.value = null
            p.repeatMode = Player.REPEAT_MODE_OFF
            p.setMediaItem(MediaItem.fromUri(st.url))
        }
        p.prepare()
        p.playWhenReady = true
        status.value = "Sintonizando…"
    }

    private fun hourLine(): String {
        val c = Calendar.getInstance()
        val h = c.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val m = c.get(Calendar.MINUTE)
        return if (m == 0) "Son las $h en punto" else "Son las $h con $m"
    }

    private fun hostLine(st: Station): String {
        val c = Calendar.getInstance()
        val greet = when (c.get(Calendar.HOUR_OF_DAY)) { in 5..11 -> "Buenos días"; in 12..18 -> "Buenas tardes"; else -> "Buenas noches" }
        val dial = String.format(Locale.US, "%.1f", st.freq).replace(".", " punto ")
        if (st.offline) {
            return listOf(
                "$greet. Estás en ${st.name}, tu estación sin internet en el $dial. ${hourLine()}.",
                "Aquí ${st.name}, puro de lo tuyo, en el $dial. ${hourLine()}. Maneja con cuidado.",
            ).random()
        }
        val genre = st.tags.split(",").firstOrNull { it.isNotBlank() }?.trim()?.let { ", música $it" } ?: ""
        val where = if (st.local) ", desde la Huasteca" else ""
        return listOf(
            "$greet, motociclista. Estás en el $dial, ${st.name}$where$genre. ${hourLine()}. Maneja con cuidado.",
            "Aquí ${st.name}, en el $dial de tu cuadrante$where. ${hourLine()}.",
            "Sintonizaste ${st.name}. ${hourLine()}. Ojo con los topes.",
        ).random()
    }

    // ------------------------------------------------------------------ estaciones

    private fun publish() {
        stations.value = (online + offline).sortedBy { it.freq }
    }

    /** Lugares libres del cuadrante, lejos de los que ya están ocupados. */
    private fun freeSlots(used: List<Float>): List<Float> {
        val out = ArrayList<Float>()
        var f = MIN_FREQ + 0.3f
        while (f <= MAX_FREQ - 0.3f) {
            val r = Math.round(f * 10) / 10f
            if (used.none { abs(it - r) < 0.7f } && out.none { abs(it - r) < 0.7f }) out.add(r)
            f += 0.2f
        }
        return out
    }

    /** Cada carpeta de música del cel (con 3 canciones o más) se vuelve una estación. */
    fun scanMusic(ctx: Context) {
        if (!hasMusicPermission(ctx)) { offline = emptyList(); publish(); return }
        val folders = runCatching { musicFolders(ctx) }.getOrDefault(emptyMap())
            .filterValues { it >= 3 }.keys.sorted().take(12)
        val slots = freeSlots(online.map { it.freq })
        // Repartidas a lo largo del cuadrante, no todas juntas
        val stride = maxOf(1, slots.size / maxOf(folders.size, 1))
        offline = folders.mapIndexedNotNull { i, folder ->
            val f = slots.getOrNull(i * stride) ?: return@mapIndexedNotNull null
            Station("dir:$folder", "Radio ${folder.trimEnd('/').substringAfterLast('/').ifBlank { "Mi música" }}", "", "", f, folder = folder)
        }
        publish()
        if (on.value) retune(ctx, announce = false)
    }

    private fun musicFolders(ctx: Context): Map<String, Int> {
        val out = HashMap<String, Int>()
        val col = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH else MediaStore.Audio.Media.DATA
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(col),
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 60000", null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val raw = c.getString(0) ?: continue
                val folder = if (Build.VERSION.SDK_INT >= 29) raw else raw.substringBeforeLast('/') + "/"
                out[folder] = (out[folder] ?: 0) + 1
            }
        }
        return out
    }

    private fun songsIn(ctx: Context, folder: String): List<Song> {
        val out = ArrayList<Song>()
        val pathCol = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH else MediaStore.Audio.Media.DATA
        runCatching {
            ctx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, pathCol, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 60000", null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val raw = c.getString(1) ?: continue
                    val f = if (Build.VERSION.SDK_INT >= 29) raw else raw.substringBeforeLast('/') + "/"
                    if (f != folder) continue
                    val artist = c.getString(3)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: ""
                    out.add(Song(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getString(2) ?: "", artist, c.getLong(4)))
                }
            }
        }
        return out
    }

    /** Busca por internet las estaciones de aquí (y otras de México para llenar el cuadrante). */
    suspend fun refresh(ctx: Context): Boolean {
        init(ctx)
        if (loading.value) return false
        loading.value = true
        status.value = "Buscando estaciones de la Huasteca…"
        val ok = runCatching {
            val (locals, others) = withContext(Dispatchers.IO) {
                val l = LOCALS.mapNotNull { loc ->
                    loc.search.firstNotNullOfOrNull { term ->
                        runCatching { fetch("name=${URLEncoder.encode(term, "UTF-8")}&countrycode=MX&limit=3") }
                            .getOrNull()?.firstOrNull()
                    }?.let { (id, r) -> Station(id, loc.name, r.second, r.third, loc.freq, local = true) }
                }
                val hidalgo = runCatching { fetch("state=${URLEncoder.encode("Hidalgo", "UTF-8")}&countrycode=MX&limit=12") }.getOrDefault(emptyList())
                val popular = runCatching { fetch("countrycode=MX&limit=25") }.getOrDefault(emptyList())
                l to (hidalgo + popular).filter { o -> l.none { it.id == o.first } }.distinctBy { it.first }
            }
            if (locals.isEmpty() && others.isEmpty()) throw RuntimeException("sin conexión")
            val slots = freeSlots(locals.map { it.freq })
            // Las otras: en los huecos de la parte alta y baja, dejando lugar a tu música
            val step = maxOf(2, slots.size / maxOf(others.size.coerceAtMost(18), 1))
            val rest = others.take(18).mapIndexedNotNull { i, (id, r) ->
                val f = slots.getOrNull(i * step) ?: return@mapIndexedNotNull null
                Station(id, r.first, r.second, r.third, f)
            }
            online = locals + rest
            save()
            scanMusic(ctx) // vuelve a acomodar tus estaciones en los huecos que quedan
            status.value = "${locals.size} de aquí · ${rest.size} de México · ${offline.size} sin internet"
            if (on.value) retune(ctx, announce = true)
            true
        }.getOrElse {
            status.value = "Sin internet: solo tus estaciones de música (${offline.size})"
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
        online.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("name", it.name); put("url", it.url); put("tags", it.tags)
                put("freq", it.freq.toDouble()); put("local", it.local)
            })
        }
        runCatching { f.writeText(arr.toString()) }
    }

    private fun parseStored(arr: JSONArray) = (0 until arr.length()).mapNotNull { i ->
        runCatching {
            val o = arr.getJSONObject(i)
            Station(
                o.getString("id"), o.getString("name"), o.getString("url"), o.optString("tags"),
                o.getDouble("freq").toFloat(), local = o.optBoolean("local"),
            )
        }.getOrNull()
    }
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
