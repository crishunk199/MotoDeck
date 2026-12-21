package mx.cristopher.motodeck.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandsTest {

    private fun p(s: String, names: List<String> = emptyList()) = VoiceCommands.parse(s, names)

    @Test fun musica() {
        assertEquals(Command.Play, p("Pon música"))
        assertEquals(Command.Play, p("dale play"))
        assertEquals(Command.Pause, p("Pausa"))
        assertEquals(Command.Pause, p("quita la música"))
        assertEquals(Command.Next, p("siguiente canción"))
        assertEquals(Command.Next, p("cámbiala"))
        assertEquals(Command.Next, p("pon la que sigue"))
        assertEquals(Command.Previous, p("la anterior"))
    }

    @Test fun volumen() {
        assertEquals(Command.VolumeUp, p("sube el volumen"))
        assertEquals(Command.VolumeUp, p("más fuerte"))
        assertEquals(Command.VolumeDown, p("bájale al volumen"))
        assertEquals(Command.VolumeDown, p("más bajito"))
    }

    @Test fun playlists() {
        assertEquals(Command.Playlist(0), p("pon la playlist uno"))
        assertEquals(Command.Playlist(1), p("playlist 2"))
        assertEquals(Command.Playlist(1), p("pon mi rock", listOf("Banda", "Rock")))
        assertEquals(Command.Playlist(0), p("ponme banda", listOf("Banda", "Rock")))
    }

    @Test fun mensajes() {
        assertEquals(Command.ReadLast, p("léeme el mensaje"))
        assertEquals(Command.ReadLast, p("¿qué dice?"))
        assertEquals(Command.WhoWrote, p("¿quién me escribió?"))
        assertEquals(Command.SetVoice(VoiceLevel.OFF), p("no me leas los mensajes"))
        assertEquals(Command.SetVoice(VoiceLevel.FULL), p("lee todo"))
        assertEquals(Command.SetVoice(VoiceLevel.ANNOUNCE), p("solo quién"))
    }

    @Test fun lugares() {
        assertEquals(Command.Nearest(Place.FUEL, false), p("¿dónde hay una gasolinera?"))
        assertEquals(Command.Nearest(Place.FUEL, true), p("llévame a la gasolinera"))
        assertEquals(Command.Nearest(Place.TYRES, false), p("se me ponchó la llanta"))
        assertEquals(Command.Nearest(Place.TYRES, true), p("ruta a la vulcanizadora"))
        assertEquals(Command.Nearest(Place.REPAIR, false), p("taller mecánico cerca"))
    }

    @Test fun viajeYAvisos() {
        assertEquals(Command.StartRecording, p("graba el viaje"))
        assertEquals(Command.StopRecording, p("detén la grabación"))
        assertEquals(Command.MarkBump, p("tope aquí"))
        assertEquals(Command.MarkBump, p("marca un bache"))
        assertEquals(Command.Weather, p("¿va a llover?"))
        assertEquals(Command.Time, p("¿qué hora es?"))
        assertEquals(Command.Battery, p("¿cuánta batería tengo?"))
        assertEquals(Command.RidingTime, p("¿cuánto tiempo llevo manejando?"))
        assertEquals(Command.TripStatus, p("¿cuántos kilómetros llevo?"))
    }

    @Test fun llamadasYRespuestas() {
        assertEquals(Command.Reply, p("contesta"))
        assertEquals(Command.Reply, p("contesta la llamada"))
        assertEquals(Command.Reply, p("respóndele"))
        assertEquals(Command.HangUp, p("cuelga"))
        assertEquals(Command.HangUp, p("recházala"))
    }

    @Test fun siNo() {
        assertEquals(true, VoiceCommands.yesNo("sí"))
        assertEquals(true, VoiceCommands.yesNo("sí, mándalo"))
        assertEquals(true, VoiceCommands.yesNo("órale"))
        assertEquals(false, VoiceCommands.yesNo("no"))
        assertEquals(false, VoiceCommands.yesNo("ahorita no"))
        assertEquals(false, VoiceCommands.yesNo("no, déjalo"))
        // Un mensaje dictado no es ni sí ni no
        assertEquals(null, VoiceCommands.yesNo("voy llegando en diez minutos, no me esperes a comer"))
        assertEquals(null, VoiceCommands.yesNo("ya casi llego"))
    }

    @Test fun otros() {
        assertEquals(Command.Help, p("ayuda"))
        assertEquals(Command.Cancel, p("nada"))
        assert(p("hola qué tal") is Command.Unknown)
        assert(p("") is Command.Unknown)
        // Varias transcripciones: gana la primera que se entienda
        assertEquals(Command.Next, VoiceCommands.parseBest(listOf("siguiente es", "siguiente")))
        assertEquals(Command.Pause, VoiceCommands.parseBest(listOf("ola", "pausa")))
    }
}
