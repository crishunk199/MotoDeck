package mx.cristopher.motodeck.assistant

import java.text.Normalizer

/**
 * Lo que entendió el asistente. Código puro de Kotlin (sin Android) para probarlo en la compu.
 */
sealed class Command {
    data object Play : Command()
    data object Pause : Command()
    data object Next : Command()
    data object Previous : Command()
    data object VolumeUp : Command()
    data object VolumeDown : Command()
    /** [slot] 0 o 1 = botón de playlist. */
    data class Playlist(val slot: Int) : Command()
    data object ReadLast : Command()
    data object WhoWrote : Command()
    /** [navigate] = abrir la ruta en la app de mapas, no solo decir dónde está. */
    data class Nearest(val place: Place, val navigate: Boolean) : Command()
    data object Weather : Command()
    data object Time : Command()
    data object Battery : Command()
    data object TripStatus : Command()
    data object RidingTime : Command()
    data object StartRecording : Command()
    data object StopRecording : Command()
    data object MarkBump : Command()
    data class SetVoice(val mode: VoiceLevel) : Command()
    /** "Contesta": la llamada que está entrando o, si no hay, el último mensaje. */
    data object Reply : Command()
    data object HangUp : Command()
    data object Help : Command()
    data object Cancel : Command()
    data class Unknown(val heard: String) : Command()
}

enum class Place { FUEL, TYRES, REPAIR }
enum class VoiceLevel { OFF, ANNOUNCE, FULL }

object VoiceCommands {

    /** Minúsculas y sin acentos: "Llévame a la gasolinera" -> "llevame a la gasolinera". */
    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9ñ ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /**
     * Elige el comando de entre varias transcripciones (el reconocedor da varias opciones):
     * la primera que se entienda gana.
     */
    fun parseBest(candidates: List<String>, playlistNames: List<String> = emptyList()): Command {
        for (c in candidates) {
            val cmd = parse(c, playlistNames)
            if (cmd !is Command.Unknown) return cmd
        }
        return Command.Unknown(candidates.firstOrNull().orEmpty())
    }

    /**
     * Respuesta de sí o no a una pregunta del asistente ("¿Contestas?").
     * null = no es ni sí ni no (puede ser, por ejemplo, el mensaje dictado).
     */
    fun yesNo(raw: String): Boolean? {
        val t = normalize(raw)
        if (t.isEmpty()) return null
        val words = t.split(" ")
        fun has(vararg w: String) = w.any { x -> if (' ' in x) t.contains(x) else x in words }
        val no = has("no", "nel", "nop", "nada", "despues", "luego", "ahorita no", "cancela", "cancelar", "ignora", "ignoralo", "olvidalo", "dejalo")
        val yes = has("si", "sip", "simon", "claro", "dale", "va", "ok", "okay", "orale", "sale", "por favor", "andale", "mandalo", "leelo", "contesta", "adelante", "correcto", "eso")
        if (no && words.size <= 4) return false
        if (yes && !no && words.size <= 4) return true
        return null
    }

    fun parse(raw: String, playlistNames: List<String> = emptyList()): Command {
        val t = normalize(raw)
        if (t.isEmpty()) return Command.Unknown(raw)
        fun has(vararg words: String) = words.any { w -> Regex("\\b${Regex.escape(w)}\\b").containsMatchIn(t) }

        // Cancelar primero: "nada", "olvidalo"
        if (t in setOf("nada", "cancela", "cancelar", "olvidalo", "ninguno", "no")) return Command.Cancel
        if (has("ayuda", "que puedes hacer", "que sabes hacer", "comandos")) return Command.Help

        // Lugares cercanos
        val place = when {
            has("gasolinera", "gasolina", "gas", "pemex", "cargar") -> Place.FUEL
            has("vulcanizadora", "vulka", "vulca", "llantera", "llanta", "ponchadura", "ponche", "ponchada") -> Place.TYRES
            has("taller", "mecanico", "refaccionaria") -> Place.REPAIR
            else -> null
        }
        if (place != null) {
            val nav = has("llevame", "ruta", "navega", "navegar", "como llego", "guiame", "vamos")
            return Command.Nearest(place, nav)
        }

        // Grabación
        if (has("graba", "grabar", "grabacion")) {
            return if (has("deten", "detener", "para", "parar", "termina", "terminar", "apaga", "guarda", "guardar", "quita"))
                Command.StopRecording else Command.StartRecording
        }

        // Topes: "tope aqui", "marca un bache"
        if (has("tope", "bache", "hoyo", "reductor") && has("aqui", "marca", "marcar", "hay", "guarda", "apunta")) return Command.MarkBump

        // Modo de voz para los mensajes
        if (has("no leas", "no me leas", "silencio", "modo silencio", "apaga la voz", "voz off", "no hables")) return Command.SetVoice(VoiceLevel.OFF)
        if (has("lee todo", "leeme todo", "lee completo", "mensajes completos")) return Command.SetVoice(VoiceLevel.FULL)
        if (has("solo quien", "nada mas quien", "solo el nombre")) return Command.SetVoice(VoiceLevel.ANNOUNCE)

        // Llamadas y respuestas
        if (has("cuelga", "colgar", "rechaza", "rechazar", "rechazala")) return Command.HangUp
        if (has("contesta", "contestale", "contestar", "responde", "respondele", "responder", "atiende", "contestala")) return Command.Reply

        // Mensajes
        if (has("quien me escribio", "quien escribio", "quien me hablo", "quien me mando", "quien era")) return Command.WhoWrote
        if (has("lee", "leeme", "leer", "mensaje", "mensajes", "que dice", "que me dijo", "que me dijeron", "whatsapp")) return Command.ReadLast

        // Playlists: por número o por el nombre que le pusiste
        if (has("playlist", "lista")) {
            when {
                has("1", "uno", "una", "primera", "primer") -> return Command.Playlist(0)
                has("2", "dos", "segunda", "segundo") -> return Command.Playlist(1)
            }
        }
        playlistNames.forEachIndexed { i, name ->
            val n = normalize(name)
            if (n.length >= 3 && !n.startsWith("playlist") && Regex("\\b${Regex.escape(n)}\\b").containsMatchIn(t)) {
                return Command.Playlist(i)
            }
        }

        // Volumen
        if (has("volumen", "fuerte", "bajito", "alto", "despacio")) {
            return if (has("baja", "bajale", "menos", "bajito", "despacio", "mas bajo")) Command.VolumeDown else Command.VolumeUp
        }
        if (has("subele", "sube")) return Command.VolumeUp
        if (has("bajale", "baja")) return Command.VolumeDown

        // Música
        if (has("siguiente", "otra cancion", "otra rola", "cambia", "cambiala", "salta", "adelanta", "la que sigue")) return Command.Next
        if (has("anterior", "regresa", "atras", "la de antes")) return Command.Previous
        if (has("pausa", "pausala", "deten", "para la musica", "quita la musica", "apaga la musica", "callate", "stop")) return Command.Pause
        if (has("pon", "ponme", "play", "reproduce", "musica", "continua", "sigue", "dale", "rola", "cancion")) return Command.Play

        // Información
        if (has("llover", "lluvia", "llueve", "clima", "tiempo hace", "temperatura", "calor", "frio")) return Command.Weather
        if (has("cuanto tiempo llevo", "cuanto llevo manejando", "descanso", "cansado", "manejando")) return Command.RidingTime
        if (has("que hora", "la hora", "hora es")) return Command.Time
        if (has("bateria", "pila", "carga")) return Command.Battery
        if (has("cuanto llevo", "kilometros", "distancia", "velocidad", "que tan rapido", "a cuanto voy", "recorrido", "viaje")) return Command.TripStatus

        return Command.Unknown(raw)
    }
}
