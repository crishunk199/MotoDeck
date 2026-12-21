package mx.cristopher.motodeck

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * "Oye Moto": escucha todo el tiempo SOLO esa frase, sin internet (Vosk, código abierto).
 * Al oírla, el asistente te escucha la orden. Con la pantalla apagada, la orden también
 * se entiende con Vosk (sin internet); con la app a la vista se usa el de Google.
 *
 * El modelo de español (~40 MB) se descarga una vez con WiFi.
 * Todo se llama desde el hilo principal.
 */
object WakeWord {
    private const val MODEL_NAME = "vosk-model-small-es-0.42"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
    private const val RATE = 16000f
    /** Frases que despiertan al asistente (Vosk escribe sin acentos ni mayúsculas). */
    private val WAKE = listOf("oye moto", "hey moto", "oye moto deck")

    val status = MutableStateFlow("Sin descargar")
    val downloading = MutableStateFlow(false)
    val listening = MutableStateFlow(false)

    private var model: Model? = null
    private var loop: SpeechService? = null
    private var once: SpeechService? = null
    private var wanted = false
    private var appCtx: Context? = null
    private val main = Handler(Looper.getMainLooper())

    val ready get() = model != null

    private fun dir(ctx: Context) = File(ctx.filesDir, "vosk")
    private fun modelDir(ctx: Context) = File(dir(ctx), MODEL_NAME)
    fun isDownloaded(ctx: Context) = File(modelDir(ctx), "conf").exists() || File(modelDir(ctx), "am").exists()

    /** Descarga y descomprime el modelo de español. */
    suspend fun download(ctx: Context): Boolean {
        if (downloading.value) return false
        downloading.value = true
        val ok = runCatching {
            withContext(Dispatchers.IO) {
                val d = dir(ctx).apply { deleteRecursively(); mkdirs() }
                val c = URL(MODEL_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 60_000
                if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
                val total = c.contentLengthLong
                var read = 0L
                var lastPct = -1
                ZipInputStream(c.inputStream.buffered()).use { zip ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val e = zip.nextEntry ?: break
                        val out = File(d, e.name)
                        // Que ningún archivo del zip se salga de la carpeta
                        if (!out.canonicalPath.startsWith(d.canonicalPath + File.separator)) continue
                        if (e.isDirectory) { out.mkdirs(); continue }
                        out.parentFile?.mkdirs()
                        out.outputStream().use { o ->
                            while (true) {
                                val n = zip.read(buf); if (n < 0) break
                                o.write(buf, 0, n); read += n
                                val pct = if (total > 0) (read * 100 / (total * 2.2)).toInt().coerceAtMost(99) else -1
                                if (pct != lastPct && pct >= 0) { lastPct = pct; status.value = "Descargando… $pct%" }
                            }
                        }
                    }
                }
            }
            if (!isDownloaded(ctx)) throw RuntimeException("el archivo vino incompleto")
            true
        }.getOrElse {
            status.value = "No se pudo descargar (${it.message ?: "sin conexión"}). Intenta con WiFi"
            false
        }
        downloading.value = false
        if (ok) { status.value = "Descargado"; if (wanted) start(ctx) }
        return ok
    }

    /** Empieza a escuchar "Oye Moto" (si está activado, descargado y hay permiso del micrófono). */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        wanted = true
        if (!Prefs.wakeWord(app)) { status.value = "Apagado"; return }
        if (!Assistant.hasMicPermission(app)) { status.value = "Falta el permiso del micrófono: toca Asistente una vez"; return }
        if (!isDownloaded(app)) { status.value = "Falta descargar el modelo de voz"; return }
        if (model == null) {
            status.value = "Cargando…"
            val path = modelDir(app).absolutePath
            Thread {
                val m = runCatching { Model(path) }.getOrNull()
                main.post {
                    if (m == null) { status.value = "El modelo está dañado: descárgalo otra vez"; return@post }
                    model = m
                    if (wanted) resume()
                }
            }.start()
            return
        }
        resume()
    }

    fun stop() {
        wanted = false
        pause()
        status.value = if (ready) "Apagado" else status.value
    }

    /** Suelta el micrófono (para que escuche el asistente o mientras habla). */
    fun pause() {
        loop?.let { runCatching { it.stop(); it.shutdown() } }
        loop = null
        listening.value = false
    }

    /** Vuelve a escuchar "Oye Moto" si nada más está usando el micrófono. */
    fun resume() {
        val m = model ?: return
        if (!wanted || loop != null || once != null) return
        if (Assistant.phase.value != Assistant.Phase.IDLE || Assistant.busy) return
        val app = appCtx ?: return
        if (!Prefs.wakeWord(app)) return
        runCatching {
            val grammar = (WAKE + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
            val s = SpeechService(Recognizer(m, RATE, grammar), RATE)
            s.startListening(object : Listener() {
                override fun onPartialResult(hypothesis: String?) = check(hypothesis)
                override fun onResult(hypothesis: String?) = check(hypothesis)
                private fun check(h: String?) {
                    val t = text(h, partial = true)
                    if (WAKE.any { it in t }) {
                        pause()
                        Assistant.onWake(app)
                    }
                }
            })
            loop = s
            listening.value = true
            status.value = "Escuchando \"Oye Moto\""
        }.onFailure { status.value = "No pude abrir el micrófono" }
    }

    /** Escucha una sola frase libre (sin internet). [onText] recibe null si no oyó nada. */
    fun listenOnce(timeoutMs: Int, onText: (String?) -> Unit) {
        val m = model ?: return onText(null)
        pause()
        var done = false
        fun finish(t: String?) {
            if (done) return
            done = true
            once?.let { runCatching { it.stop(); it.shutdown() } }
            once = null
            onText(t?.takeIf { it.isNotBlank() })
        }
        runCatching {
            val s = SpeechService(Recognizer(m, RATE), RATE)
            once = s
            s.startListening(object : Listener() {
                override fun onPartialResult(hypothesis: String?) {
                    text(hypothesis, partial = true).takeIf { it.isNotBlank() }?.let { Assistant.heard.value = it }
                }
                override fun onResult(hypothesis: String?) = finish(text(hypothesis, partial = false))
                override fun onFinalResult(hypothesis: String?) = finish(text(hypothesis, partial = false))
                override fun onTimeout() = finish(null)
                override fun onError(exception: Exception?) = finish(null)
            }, timeoutMs)
        }.onFailure { finish(null) }
    }

    /** Deja de escuchar la frase libre sin avisar (el asistente se canceló). */
    fun cancelOnce() {
        once?.let { runCatching { it.cancel(); it.shutdown() } }
        once = null
    }

    private fun text(h: String?, partial: Boolean): String =
        runCatching { JSONObject(h ?: "{}").optString(if (partial) "partial" else "text").ifBlank { JSONObject(h ?: "{}").optString("text") } }
            .getOrDefault("").replace("[unk]", "").trim()

    private open class Listener : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {}
        override fun onResult(hypothesis: String?) {}
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) {}
        override fun onTimeout() {}
    }
}
