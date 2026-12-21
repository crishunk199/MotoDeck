package mx.cristopher.motodeck

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasAccess by RideState.hasNotificationAccess.collectAsState()
    val voiceMode by RideState.voiceMode.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .background(Deck.Background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar", tint = Color.White)
            }
            Text("Ajustes", color = Deck.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }

        // ---------- Estilo ----------
        Section("Estilo")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Terminal retro (verde fósforo)", color = Deck.Text, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Switch(checked = Deck.retro, onCheckedChange = { Prefs.setRetro(ctx, it) })
        }
        Hint("Letra de máquina, líneas de monitor viejo, y el mapa y la carátula en verde.")

        // ---------- Avisos de manejo ----------
        Section("Avisos de manejo")
        ToggleRow("Avisos por voz (topes, lluvia, descanso)", Prefs.voiceAlerts(ctx)) { Prefs.setVoiceAlerts(ctx, it) }
        ToggleRow("Seguir avisando con la pantalla apagada", Prefs.backgroundAlerts(ctx)) {
            Prefs.setBackgroundAlerts(ctx, it)
            if (it && LocationHub.hasPermission(ctx)) runCatching { RecordingService.startRide(ctx) }
            if (!it) RecordingService.stopRide(ctx)
        }
        Hint("Deja una notificación fija de MotoDeck. Usa un poco más de batería; apágalo cuando no vayas en la moto con el botón de salir.")

        val bumps by Bumps.list.collectAsState()
        ToggleRow("Avisar topes y baches", Prefs.bumpAlerts(ctx)) { Prefs.setBumpAlerts(ctx, it) }
        val roadsStatus by Roads.status.collectAsState()
        val roadsDownloading by Roads.downloading.collectAsState()
        val roadsReady by Roads.graphFlow.collectAsState()
        Status(roadsReady != null, "Calles: $roadsStatus")
        Button(
            onClick = { scope.launch { Roads.download(ctx) } },
            enabled = !roadsDownloading,
            colors = ButtonDefaults.buttonColors(containerColor = Deck.Playlist),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (roadsDownloading) "Descargando…" else if (roadsReady == null) "Descargar calles de Huejutla" else "Actualizar calles", color = Deck.Text) }
        Hint(
            "Necesario para los topes: con las calles, la app sabe en qué calle y sentido vas (map matching) " +
                "y cada tope queda amarrado a su calle. Así no te avisa los de la calle de al lado. " +
                "También trae los topes que ya están marcados en OpenStreetMap. Hazlo con WiFi."
        )
        Hint(
            "${bumps.count { it.confirmed }} confirmados · ${bumps.count { it.assigned && !it.confirmed }} por confirmar · " +
                "${bumps.count { !it.assigned }} sin calle. En el mapa: rojo = confirmado (avisa), naranja = 1 pasada, " +
                "gris = sin calle segura (nunca avisa). Si pasas por uno y no hay golpe 3 veces seguidas, se borra solo."
        )
        if (bumps.isNotEmpty()) {
            Button(
                onClick = { Bumps.clear() },
                colors = ButtonDefaults.buttonColors(containerColor = Deck.Key),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Borrar topes aprendidos", color = Deck.Text) }
        }

        val weather by Weather.now.collectAsState()
        ToggleRow("Avisar lluvia", Prefs.rainAlerts(ctx)) { Prefs.setRainAlerts(ctx, it) }
        Hint(
            "Revisa el pronóstico cada 15 min (Open-Meteo, necesita datos). " +
                (weather?.let { w ->
                    when {
                        w.raining -> "Ahora: lloviendo."
                        w.rainInMin != null -> "Ahora: lluvia en ~${w.rainInMin} min."
                        else -> "Ahora: sin lluvia próxima."
                    }
                } ?: "")
        )

        val riding by RestReminder.ridingMin.collectAsState()
        ToggleRow("Recordar descanso", Prefs.restAlerts(ctx)) { Prefs.setRestAlerts(ctx, it) }
        var restMin by remember { mutableStateOf(Prefs.restMinutes(ctx)) }
        Row(Modifier.fillMaxWidth()) {
            listOf(60, 90, 120).forEach { m ->
                val sel = restMin == m
                Button(
                    onClick = { restMin = m; Prefs.setRestMinutes(ctx, m) },
                    colors = ButtonDefaults.buttonColors(containerColor = if (sel) Deck.Play else Deck.Key),
                    modifier = Modifier.weight(1f).padding(horizontal = 3.dp),
                ) { Text(if (m == 60) "1 h" else if (m == 90) "1.5 h" else "2 h", color = Deck.onKey(if (sel) Deck.Play else Deck.Key)) }
            }
        }
        Hint("Llevas $riding min manejando sin parar. Una parada de 5 min reinicia la cuenta.")

        val sun by NightMode.sunTimes.collectAsState()
        val nightNow by NightMode.isNight.collectAsState()
        ToggleRow("Modo noche automático", Prefs.nightAuto(ctx)) { Prefs.setNightAuto(ctx, it) }
        Hint(
            "Mapa oscuro y pantalla tenue cuando se mete el sol o está muy oscuro. " +
                (sun?.let { "Hoy: amanecer ${it.first}, atardecer ${it.second}. " } ?: "") +
                (if (nightNow) "Ahora: noche." else "Ahora: día.")
        )

        // ---------- Viaje en vivo ----------
        Section("Viaje en vivo")
        Hint(
            "Con el botón 📡 del mapa mandas un link; quien lo abra ve dónde vas en tiempo real. " +
                "Se manda tu ubicación cada 30–60 s y se apaga solo si te quedas parado 15 min. " +
                "El link es aleatorio y solo lo ve quien lo tenga."
        )

        // ---------- Permisos ----------
        Section("Permisos")
        Status(hasAccess, "Acceso a notificaciones")
        Button(
            onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Abrir acceso a notificaciones") }

        val ignoringBattery = isIgnoringBattery(ctx)
        Status(ignoringBattery, "Sin restricción de batería")
        Button(
            onClick = { requestIgnoreBattery(ctx) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Quitar ahorro de batería") }
        Hint(
            "En tu Oppo también ve a Ajustes › Batería › MotoDeck y activa \"Permitir actividad en " +
                "segundo plano\". Y en la vista de apps recientes, baja la tarjeta de MotoDeck para " +
                "ponerle el candadito. Si no, ColorOS puede cerrarla mientras manejas."
        )

        // ---------- Mapa sin datos ----------
        Section("Mapa sin datos")
        val mapState by OfflineMap.state.collectAsState()
        Hint(
            "Descarga el mapa de Huejutla y la Huasteca para que se vea aunque no tengas datos. " +
                "El GPS funciona sin internet. Mejor con WiFi. Repítelo cada mes para tener calles al día."
        )
        val mapLight by OfflineMap.lightStyle.collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mapa claro (mejor con sol)", color = Deck.Text, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Switch(checked = mapLight, onCheckedChange = { Prefs.setMapLight(ctx, it) })
        }
        when (val st = mapState) {
            is OfflineMap.State.Downloading -> {
                val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
                Text(
                    "Descargando ${st.area}: ${st.done} de ${st.total}",
                    color = Deck.Text, fontSize = 16.sp,
                )
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
            is OfflineMap.State.Finished -> Status(
                st.errors == 0,
                if (st.errors == 0) "Mapa descargado. Ya funciona sin datos."
                else "Terminó con ${st.errors} pedazos fallidos. Vuelve a intentarlo con WiFi.",
            )
            OfflineMap.State.Idle -> {}
        }
        Button(
            onClick = { OfflineMap.downloadRegion(ctx) },
            enabled = mapState !is OfflineMap.State.Downloading,
            colors = ButtonDefaults.buttonColors(containerColor = Deck.Playlist),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Descargar mapa de mi región") }

        // ---------- Voz ----------
        Section("Voz")
        VoiceMode.entries.forEach { mode ->
            Row(
                Modifier.fillMaxWidth().clickable { Prefs.setVoiceMode(ctx, mode) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = voiceMode == mode, onClick = { Prefs.setVoiceMode(ctx, mode) })
                Text(mode.label, color = Deck.Text, fontSize = 17.sp)
            }
        }
        Button(
            onClick = {
                Speaker.init(ctx)
                Speaker.say("Hola Cristopher, así se escuchan tus mensajes")
            },
            colors = ButtonDefaults.buttonColors(containerColor = Deck.Voice),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Probar voz") }
        val voiceStatus by Speaker.status.collectAsState()
        val connected by RideState.listenerConnected.collectAsState()
        Status(voiceStatus.startsWith("Lista"), "Motor de voz: $voiceStatus")
        Status(connected, if (connected) "Lector de notificaciones conectado" else "Lector de notificaciones desconectado: revisa el permiso y la batería")
        Hint("Con el casco y audífonos Bluetooth, Spotify baja el volumen mientras te lee el mensaje. " +
            "El botón de voz de la pantalla principal cambia entre Sin voz → Quién (solo te dice quién escribe) → Todo (lee el mensaje completo).")

        // ---------- Asistente ----------
        Section("Asistente de voz")
        Hint(
            "Toca el botón Asistente, espera el bip y habla. Ejemplos: \"pon música\", \"siguiente\", " +
                "\"sube el volumen\", \"playlist uno\" (o el nombre que le pusiste), \"lee el mensaje\", " +
                "\"¿quién me escribió?\", \"gasolinera cercana\", \"llévame a la vulcanizadora\", " +
                "\"¿va a llover?\", \"graba el viaje\", \"¿cuántos kilómetros llevo?\", \"tope aquí\", " +
                "\"no me leas los mensajes\", \"¿qué hora es?\"."
        )
        Hint(
            "Para que funcione sin datos: Ajustes del cel › Google › Voz (o Reconocimiento de voz) › " +
                "Reconocimiento de voz sin conexión › descarga Español (México)."
        )
        ToggleRow("Preguntar y escuchar solo (\"¿Te lo leo?\", \"¿Contestas?\")", Prefs.autoConversation(ctx)) {
            Prefs.setAutoConversation(ctx, it)
        }
        Hint(
            "Al llegar un mensaje te pregunta si te lo lee y si quieres contestar; tú solo dices \"sí\" o \"no\" " +
                "y le dictas la respuesta. Se manda con el botón Responder de WhatsApp/Telegram, sin abrir la app. " +
                "En llamadas: \"contesta\" o \"cuelga\". Con la pantalla apagada necesita \"Oye Moto\" activado."
        )
        ToggleRow("Grabar el viaje solo al arrancar", Prefs.autoRecord(ctx)) { Prefs.setAutoRecord(ctx, it) }
        Hint("Empieza a grabar tras un minuto a más de 20 km/h y lo guarda cuando llevas 10 minutos parado.")

        Section("\"Oye Moto\" (sin tocar nada)")
        val wakeStatus by WakeWord.status.collectAsState()
        val wakeDownloading by WakeWord.downloading.collectAsState()
        val wakeListening by WakeWord.listening.collectAsState()
        var wakeOn by remember { mutableStateOf(Prefs.wakeWord(ctx)) }
        var wakeDownloaded by remember { mutableStateOf(WakeWord.isDownloaded(ctx)) }
        ToggleRow("Escuchar \"Oye Moto\" todo el tiempo", wakeOn) {
            wakeOn = it
            Prefs.setWakeWord(ctx, it)
            if (it) WakeWord.start(ctx) else WakeWord.stop()
            RecordingService.refreshType(ctx)
        }
        Status(wakeListening, "Estado: $wakeStatus")
        Button(
            onClick = { scope.launch { wakeDownloaded = WakeWord.download(ctx) || WakeWord.isDownloaded(ctx) } },
            enabled = !wakeDownloading,
            colors = ButtonDefaults.buttonColors(containerColor = Deck.Playlist),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (wakeDownloading) "Descargando…" else if (wakeDownloaded) "Volver a descargar la voz sin internet" else "Descargar voz sin internet (40 MB)",
                color = Deck.Text,
            )
        }
        Hint(
            "Funciona sin datos: el teléfono reconoce \"Oye Moto\" él solo. Descárgalo una vez con WiFi. " +
                "Con la pantalla apagada también entiende tus respuestas sin internet. " +
                "Para que siga con la pantalla apagada deja activado \"Seguir avisando con la pantalla apagada\". " +
                "Usa algo más de batería."
        )
        Button(
            onClick = { Assistant.execute(ctx, mx.cristopher.motodeck.assistant.Command.Help) },
            colors = ButtonDefaults.buttonColors(containerColor = Deck.Voice),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Escuchar qué puedo pedirle") }

        // ---------- Apps ----------
        Section("¿De qué apps te aviso?")
        var allowAll by remember { mutableStateOf(Prefs.allowAll(ctx)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Todas las apps", color = Deck.Text, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Switch(checked = allowAll, onCheckedChange = { allowAll = it; Prefs.setAllowAll(ctx, it) })
        }
        if (!allowAll) {
            Prefs.KNOWN_APPS.forEach { (pkg, name) ->
                var checked by remember { mutableStateOf(pkg in Prefs.enabledApps(ctx)) }
                Row(
                    Modifier.fillMaxWidth().clickable {
                        checked = !checked; Prefs.setAppEnabled(ctx, pkg, checked)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = {
                        checked = it; Prefs.setAppEnabled(ctx, pkg, it)
                    })
                    Text(name, color = Deck.Text, fontSize = 17.sp)
                }
            }
        }
        Hint("Las llamadas entrantes siempre se anuncian.")

        // ---------- Playlists ----------
        Section("Botones de playlist")
        Hint("En Spotify: abre la playlist › ⋯ › Compartir › Copiar enlace, y pégalo aquí.")
        (0..1).forEach { slot -> PlaylistEditor(ctx, slot) }

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun PlaylistEditor(ctx: Context, slot: Int) {
    var name by remember { mutableStateOf(Prefs.playlistName(ctx, slot)) }
    var link by remember { mutableStateOf(Prefs.playlistLink(ctx, slot)) }
    val valid = link.isBlank() || MediaActions.toSpotifyUri(link) != null

    Column(Modifier.padding(vertical = 8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it; Prefs.setPlaylist(ctx, slot, it, link) },
            label = { Text("Nombre del botón ${slot + 1}") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = link,
            onValueChange = { link = it; Prefs.setPlaylist(ctx, slot, name, it) },
            label = { Text("Link de Spotify") },
            singleLine = true,
            isError = !valid,
            supportingText = { if (!valid) Text("Ese link no parece de Spotify") },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ToggleRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
    var checked by remember { mutableStateOf(initial) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Text(label, color = Deck.Text, fontSize = 17.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = { checked = it; onChange(it) })
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title, color = Deck.Accent, fontSize = 19.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Status(ok: Boolean, label: String) {
    Text(
        (if (ok) "✅ " else "❌ ") + label,
        color = Deck.Text, fontSize = 16.sp,
        modifier = Modifier.padding(vertical = 6.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Deck.TextDim, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp))
}

private fun isIgnoringBattery(ctx: Context): Boolean =
    ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@SuppressLint("BatteryLife")
private fun requestIgnoreBattery(ctx: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${ctx.packageName}"))
    runCatching { ctx.startActivity(intent) }
        .onFailure { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
}
