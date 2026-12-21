package mx.cristopher.motodeck

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import mx.cristopher.motodeck.assistant.Command
import mx.cristopher.motodeck.assistant.Place
import mx.cristopher.motodeck.assistant.VoiceCommands
import mx.cristopher.motodeck.assistant.VoiceLevel
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Asistente de voz manos libres: tocas el botón grande, suena un "bip", le hablas
 * y hace la acción o te contesta con voz. Usa el reconocimiento de voz de Google del
 * teléfono (funciona sin datos si tienes el paquete de español descargado).
 */
object Assistant {
    enum class Phase { IDLE, LISTENING, THINKING }

    val phase = MutableStateFlow(Phase.IDLE)
    /** Lo último que escuchó (o va escuchando) para mostrarlo en pantalla. */
    val heard = MutableStateFlow("")
    val reply = MutableStateFlow("")

    /** Pregunta que le hice y cuya respuesta estoy esperando (charla automática). */
    private sealed class Ask {
        class Read(val n: RideNotification) : Ask()
        class Reply(val n: RideNotification) : Ask()
        class Dictate(val n: RideNotification) : Ask()
        class Confirm(val n: RideNotification, val text: String) : Ask()
        object Call : Ask()
    }

    private var ask: Ask? = null
        set(v) {
            field = v
            if (v == null) settle()
        }

    /** true mientras espera tu respuesta a una pregunta. */
    val busy get() = ask != null

    private var recognizer: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())

    fun hasMicPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isAvailable(ctx: Context) = SpeechRecognizer.isRecognitionAvailable(ctx)

    /** Botón del asistente: empieza a escuchar, o cancela si ya estaba escuchando. */
    fun toggle(ctx: Context) {
        if (phase.value == Phase.LISTENING) { cancel(); return }
        listen(ctx)
    }

    fun listen(context: Context) {
        val ctx = context.applicationContext
        WakeWord.pause() // suelta el micrófono para Google
        if (!isAvailable(ctx)) {
            answer("No encuentro el reconocimiento de voz. Instala la app de Google desde la Play Store.")
            return
        }
        Speaker.stop() // si estaba hablando, que se calle para escucharte
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(ctx).also {
            it.setRecognitionListener(Listener(ctx))
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        heard.value = ""
        phase.value = Phase.LISTENING
        beep()
        // Un respiro para que el bip no se cuele en lo que escucha
        main.postDelayed({
            if (phase.value == Phase.LISTENING) runCatching { r.startListening(intent) }
                .onFailure { phase.value = Phase.IDLE; answer("No pude abrir el micrófono") }
        }, 250)
    }

    fun cancel() {
        runCatching { recognizer?.cancel() }
        WakeWord.cancelOnce()
        phase.value = Phase.IDLE
        ask = null
        settle()
    }

    /** Cuando ya no está escuchando ni esperando respuesta, que vuelva el "Oye Moto". */
    private fun settle() {
        main.postDelayed({ WakeWord.resume() }, 600)
    }

    // ------------------------------------------------------------------ charla automática

    /** ¿Puede preguntar y escuchar la respuesta solo? (sin que toques nada) */
    fun canConverse(ctx: Context): Boolean =
        hasMicPermission(ctx) && phase.value == Phase.IDLE && ask == null &&
            (RideState.uiVisible.value || WakeWord.ready)

    /** "WhatsApp, mensaje de Juan. ¿Te lo leo?" y escucha sí o no. */
    fun offerRead(ctx: Context, n: RideNotification, question: String) = askThen(ctx, Ask.Read(n), question)

    /** "Juan dice: ... ¿Contestas?" y escucha sí o no. */
    fun offerReply(ctx: Context, n: RideNotification, question: String) = askThen(ctx, Ask.Reply(n), question)

    /** "Llamada de Juan. ¿Contestas?" y escucha sí, no o cuelga. */
    fun offerCall(ctx: Context, question: String) = askThen(ctx, Ask.Call, question)

    /** La llamada ya se fue (colgaron o la contestaste en la pantalla). */
    fun onCallGone() {
        if (ask is Ask.Call) {
            if (phase.value != Phase.IDLE) cancel() else ask = null
        }
    }

    /** Escuchó "Oye Moto": te escucha la orden. */
    fun onWake(context: Context) {
        if (phase.value != Phase.IDLE) return
        ask = null
        listenFor(context.applicationContext)
    }

    private fun askThen(context: Context, a: Ask, question: String) {
        val ctx = context.applicationContext
        ask = a
        reply.value = question
        Speaker.say(question) { if (ask === a && phase.value == Phase.IDLE) listenFor(ctx) }
        // Por si la voz se interrumpe y nunca avisa que terminó
        main.postDelayed({ if (ask === a && phase.value == Phase.IDLE) ask = null }, 45_000)
    }

    /** Escucha con Google si la app está a la vista; con la pantalla apagada, sin internet (Vosk). */
    private fun listenFor(ctx: Context) {
        if (!RideState.uiVisible.value && WakeWord.ready) {
            WakeWord.pause()
            heard.value = ""
            phase.value = Phase.LISTENING
            beep()
            main.postDelayed({
                if (phase.value != Phase.LISTENING) return@postDelayed
                WakeWord.listenOnce(7000) { t ->
                    if (phase.value == Phase.IDLE) return@listenOnce // cancelado
                    phase.value = Phase.IDLE
                    onHeard(ctx, listOfNotNull(t))
                }
            }, 300)
        } else listen(ctx)
    }

    private fun onHeard(ctx: Context, list: List<String>) {
        val a = ask
        val names = (0..1).map { Prefs.playlistName(ctx, it) }
        val raw = list.firstOrNull().orEmpty().trim()
        if (raw.isNotBlank()) heard.value = raw
        if (a == null) {
            if (list.isEmpty()) { answer("No te escuché"); settle(); return }
            execute(ctx, VoiceCommands.parseBest(list, names))
            settle()
            return
        }
        val yn = list.firstNotNullOfOrNull { VoiceCommands.yesNo(it) }
        val words = raw.split(" ").count { it.isNotBlank() }
        val s = RideState.service
        when (a) {
            is Ask.Read -> when {
                yn == true -> {
                    val text = s?.fullPhraseOf(a.n) ?: "${a.n.title} dice: ${a.n.text}"
                    if (s?.canReply(a.n.id) == true) askThen(ctx, Ask.Reply(a.n), "$text. ¿Contestas?")
                    else { ask = null; answer(text) }
                }
                yn == false || raw.isBlank() -> { ask = null; reply.value = "Ok" }
                else -> { ask = null; execute(ctx, VoiceCommands.parseBest(list, names)) }
            }
            is Ask.Reply -> when {
                yn == true -> askThen(ctx, Ask.Dictate(a.n), "Dime el mensaje")
                yn == false || raw.isBlank() -> { ask = null; reply.value = "Ok" }
                // Ya dijo el mensaje de una vez ("dile que ya voy")
                words >= 3 -> confirm(ctx, a.n, stripDile(raw))
                else -> { ask = null; execute(ctx, VoiceCommands.parseBest(list, names)) }
            }
            is Ask.Dictate -> when {
                raw.isBlank() -> { ask = null; answer("No te escuché. No mandé nada") }
                yn == false && words <= 2 -> { ask = null; answer("Ok, no mandé nada") }
                else -> confirm(ctx, a.n, stripDile(raw))
            }
            is Ask.Confirm -> {
                ask = null
                if (yn == true) {
                    answer(if (s?.sendReply(a.n.id, a.text) == true) "Enviado" else "No pude mandarlo. Ábrelo en ${a.n.appLabel}")
                } else answer("No lo mandé")
            }
            Ask.Call -> {
                ask = null
                val cmd = VoiceCommands.parseBest(list, names)
                when {
                    cmd == Command.HangUp || yn == false -> if (s?.declineCall() == true) reply.value = "Llamada rechazada"
                    yn == true || cmd == Command.Reply -> if (s?.answerCall() == true) reply.value = "Contestando"
                        else answer("No pude contestar. Usa el botón de la llamada")
                    else -> reply.value = "Ok"
                }
            }
        }
    }

    private fun confirm(ctx: Context, n: RideNotification, text: String) =
        askThen(ctx, Ask.Confirm(n, text), "Le mando a ${n.title}: $text. ¿Lo mando?")

    /** "dile que ya voy" → "ya voy" */
    private fun stripDile(t: String): String {
        val r = Regex("^(dile|contestale|contéstale|responde|respondele|respóndele|ponle|escribele|escríbele)\\s+(que\\s+)?", RegexOption.IGNORE_CASE)
        return t.replace(r, "").trim().ifBlank { t }.replaceFirstChar { it.uppercase() }
    }

    private fun beep() = runCatching {
        val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        main.postDelayed({ tg.release() }, 400)
    }

    private class Listener(val ctx: Context) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { phase.value = Phase.THINKING }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partial: Bundle?) {
            partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                ?.takeIf { it.isNotBlank() }?.let { heard.value = it }
        }

        override fun onError(error: Int) {
            if (phase.value == Phase.IDLE) return // cancelado
            phase.value = Phase.IDLE
            val pending = ask
            if (pending != null) {
                // Le pregunté algo y no contestó: no insistir
                ask = null
                if (pending is Ask.Dictate || pending is Ask.Confirm) answer("No te escuché. No mandé nada")
                return
            }
            settle()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    answer("No te escuché. Toca el botón y vuelve a intentar")
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    answer("Necesito permiso para usar el micrófono")
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                    answer("Sin datos no te entiendo. Descarga el español sin conexión en los ajustes de voz de Google")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    // Se quedó trabado: lo recreamos la próxima vez
                    runCatching { recognizer?.destroy() }
                    recognizer = null
                    answer("Intenta otra vez")
                }
                else -> answer("No te entendí, intenta otra vez")
            }
        }

        override fun onResults(results: Bundle?) {
            phase.value = Phase.IDLE
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            onHeard(ctx, list)
        }
    }

    private fun answer(text: String) {
        reply.value = text
        Speaker.say(text)
    }

    // ------------------------------------------------------------------ acciones

    fun execute(ctx: Context, cmd: Command) {
        when (cmd) {
            Command.Play -> { MediaActions.playPause(ctx, forcePlay = true); reply.value = "▶ Play" }
            Command.Pause -> { MediaActions.pause(ctx); reply.value = "⏸ Pausa" }
            Command.Next -> { MediaActions.next(ctx); reply.value = "⏭ Siguiente" }
            Command.Previous -> { MediaActions.previous(ctx); reply.value = "⏮ Anterior" }
            Command.VolumeUp -> { repeat(2) { MediaActions.volume(ctx, true) }; reply.value = "🔊 Más volumen" }
            Command.VolumeDown -> { repeat(2) { MediaActions.volume(ctx, false) }; reply.value = "🔉 Menos volumen" }
            is Command.Playlist -> {
                val name = Prefs.playlistName(ctx, cmd.slot)
                if (MediaActions.playPlaylist(ctx, Prefs.playlistLink(ctx, cmd.slot))) answer("Poniendo $name")
                else answer("La playlist ${cmd.slot + 1} no tiene link. Ponlo en Ajustes")
            }
            Command.ReadLast -> {
                val s = RideState.service
                if (s == null) answer("Me falta el permiso de notificaciones")
                else { reply.value = "Leyendo el último mensaje"; s.readLatest() }
            }
            Command.WhoWrote -> answer(whoWrote())
            Command.Reply -> {
                val s = RideState.service
                when {
                    s == null -> answer("Me falta el permiso de notificaciones")
                    s.callRinging -> if (s.answerCall()) reply.value = "Contestando" else answer("No pude contestar la llamada")
                    else -> {
                        val n = RideState.notifications.value.firstOrNull { !it.isCall && s.canReply(it.id) }
                        if (n == null) answer("No tengo mensajes para contestar")
                        else askThen(ctx, Ask.Dictate(n), "¿Qué le digo a ${n.title}?")
                    }
                }
            }
            Command.HangUp -> {
                if (RideState.service?.declineCall() == true) reply.value = "Llamada rechazada"
                else answer("No hay ninguna llamada")
            }
            is Command.Nearest -> nearest(ctx, cmd.place, cmd.navigate)
            Command.Weather -> answer(weather())
            Command.Time -> {
                val c = Calendar.getInstance()
                val h = c.get(Calendar.HOUR); val m = c.get(Calendar.MINUTE)
                val hh = if (h == 0) 12 else h
                val part = when (c.get(Calendar.HOUR_OF_DAY)) { in 0..11 -> "de la mañana"; in 12..18 -> "de la tarde"; else -> "de la noche" }
                answer(if (m == 0) "Son las $hh $part" else "Son las $hh y $m $part")
            }
            Command.Battery -> {
                val b = ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                answer("Tienes $b por ciento de batería" + if (b in 0..20) ". Conecta el cargador" else "")
            }
            Command.TripStatus -> answer(tripStatus())
            Command.RidingTime -> {
                val min = RestReminder.ridingMin.value
                answer(if (min < 1) "Acabas de arrancar" else "Llevas ${spokenMinutes(min)} manejando sin parar")
            }
            Command.StartRecording -> {
                if (TripRecorder.recording.value) answer("Ya estoy grabando el viaje")
                else if (!LocationHub.hasPermission(ctx)) answer("Necesito permiso de ubicación para grabar")
                else { RecordingService.start(ctx); answer("Grabando el viaje") }
            }
            Command.StopRecording -> {
                if (!TripRecorder.recording.value) answer("No estaba grabando")
                else {
                    val km = (TripRecorder.current.value?.distanceM ?: 0.0) / 1000
                    RecordingService.stop(ctx)
                    answer(String.format(Locale.US, "Viaje guardado: %.1f kilómetros", km))
                }
            }
            Command.MarkBump -> answer(Bumps.markHere()?.let { "No lo pude marcar. $it" } ?: "Tope marcado. Te avisaré la próxima vez")
            is Command.SetVoice -> {
                val mode = when (cmd.mode) {
                    VoiceLevel.OFF -> VoiceMode.OFF
                    VoiceLevel.ANNOUNCE -> VoiceMode.ANNOUNCE
                    VoiceLevel.FULL -> VoiceMode.FULL
                }
                Prefs.setVoiceMode(ctx, mode)
                answer(when (mode) {
                    VoiceMode.OFF -> "Ya no te leo los mensajes"
                    VoiceMode.ANNOUNCE -> "Solo te digo quién te escribe"
                    VoiceMode.FULL -> "Te leo los mensajes completos"
                })
            }
            Command.Help -> answer(
                "Puedes decirme: pon música, siguiente, sube el volumen, playlist uno, lee el mensaje, " +
                    "quién me escribió, contesta, cuelga, gasolinera cercana, llévame a la vulcanizadora, va a llover, " +
                    "graba el viaje, cuántos kilómetros llevo, o tope aquí"
            )
            Command.Cancel -> { reply.value = "Cancelado" }
            is Command.Unknown -> answer(
                if (cmd.heard.isBlank()) "No te escuché" else "No entendí ${cmd.heard}. Di ayuda para ver qué puedo hacer"
            )
        }
    }

    private fun whoWrote(): String {
        val list = RideState.notifications.value.filter { !it.isCall }.take(3)
        if (list.isEmpty()) return "No tienes mensajes nuevos"
        val names = list.map { it.title.ifBlank { it.appLabel } }.distinct()
        return when (names.size) {
            1 -> "Te escribió ${names[0]}"
            else -> "Te escribieron ${names.dropLast(1).joinToString(", ")} y ${names.last()}"
        }
    }

    private fun nearest(ctx: Context, place: Place, navigate: Boolean) {
        val type = when (place) {
            Place.FUEL -> PoiType.FUEL
            Place.TYRES -> PoiType.TYRES
            Place.REPAIR -> PoiType.REPAIR
        }
        val here = LocationHub.location.value
        if (here == null) { answer("No tengo tu ubicación todavía"); return }
        Pois.init(ctx)
        val best = Pois.list.value.filter { it.type == type }
            .minByOrNull { Geo.distance(here.latitude, here.longitude, it.lat, it.lon) }
        if (best == null) {
            answer("No tengo ${type.label.lowercase()}s guardadas. Descárgalas en Cerca de mí, con datos")
            return
        }
        val d = Geo.distance(here.latitude, here.longitude, best.lat, best.lon)
        val dir = Geo.cardinal(Geo.bearing(here.latitude, here.longitude, best.lat, best.lon))
        if (navigate) {
            answer("Abriendo la ruta a ${best.name}, a ${Geo.spokenDistance(d)}")
            openRoute(ctx, best)
        } else {
            answer("La ${type.label.lowercase()} más cercana es ${best.name}, a ${Geo.spokenDistance(d)} al $dir. Di llévame si quieres la ruta")
        }
    }

    private fun openRoute(ctx: Context, p: Poi) {
        // Google Maps en modo moto si existe; si no, cualquier app de mapas
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${p.lat},${p.lon}&mode=l"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(nav)
        } catch (e: ActivityNotFoundException) {
            val geo = Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(p.name)})")
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, geo).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun weather(): String {
        val w = Weather.now.value ?: return "Todavía no tengo el pronóstico. Necesito datos y que el GPS tenga señal"
        val temp = w.tempC?.let { "${it.roundToInt()} grados. " } ?: ""
        return temp + when {
            w.raining -> "Está lloviendo, maneja con cuidado"
            w.rainInMin != null && w.rainInMin <= 10 -> "Va a llover en unos minutos"
            w.rainInMin != null -> "Se espera lluvia en unos ${w.rainInMin} minutos"
            else -> "No se espera lluvia en las próximas dos horas"
        }
    }

    private fun tripStatus(): String {
        val kmh = LocationHub.speedKmh().roundToInt()
        val t = TripRecorder.current.value
        if (TripRecorder.recording.value && t != null) {
            return String.format(
                Locale.US, "Llevas %.1f kilómetros en %s. Vas a %d kilómetros por hora",
                t.distanceM / 1000, spokenMinutes((t.durationS / 60).toInt()), kmh,
            )
        }
        return "Vas a $kmh kilómetros por hora. Si quieres contar los kilómetros, di graba el viaje"
    }

    private fun spokenMinutes(min: Int): String {
        val h = min / 60; val m = min % 60
        return when {
            h == 0 -> if (m == 1) "un minuto" else "$m minutos"
            m == 0 -> if (h == 1) "una hora" else "$h horas"
            else -> (if (h == 1) "una hora" else "$h horas") + " y $m minutos"
        }
    }
}
