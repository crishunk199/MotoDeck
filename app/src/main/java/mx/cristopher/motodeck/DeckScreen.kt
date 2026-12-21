package mx.cristopher.motodeck

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ======================================================================= PANTALLA (con estado)

@Composable
fun DeckScreen(
    onOpenSettings: () -> Unit,
    onOpenTelemetry: () -> Unit,
    onOpenNearby: () -> Unit,
    onOpenRadio: () -> Unit,
    onExit: () -> Unit,
) {
    val ctx = LocalContext.current
    var askExit by remember { mutableStateOf(false) }
    if (askExit) {
        val busy = TripRecorder.recording.value || LiveShare.active.value
        AlertDialog(
            onDismissRequest = { askExit = false },
            title = { Text("¿Cerrar MotoDeck?") },
            text = {
                Text(
                    "Deja de leer mensajes y de avisar." +
                        if (busy) " También se guarda la grabación y se deja de compartir el viaje." else ""
                )
            },
            confirmButton = { TextButton(onClick = { askExit = false; onExit() }) { Text("Cerrar", color = Deck.Danger) } },
            dismissButton = { TextButton(onClick = { askExit = false }) { Text("Cancelar") } },
        )
    }

    val nowPlaying by RideState.nowPlaying.collectAsState()
    val notifications by RideState.notifications.collectAsState()
    val voiceMode by RideState.voiceMode.collectAsState()
    val hasAccess by RideState.hasNotificationAccess.collectAsState()
    val assistantPhase by Assistant.phase.collectAsState()
    val heard by Assistant.heard.collectAsState()
    val radioOn by Radio.on.collectAsState()
    val radioStation by Radio.tuned.collectAsState()
    val radioFreq by Radio.freq.collectAsState()

    // Permiso de ubicación para el mapa (se pide una sola vez)
    var hasLocation by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasLocation = result.values.any { it }
        if (hasLocation) RideBrain.onLocationPermission(ctx)
    }
    LaunchedEffect(Unit) {
        if (!hasLocation) {
            locationLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Assistant.listen(ctx)
        else Toast.makeText(ctx, "Sin permiso del micrófono no puedo escucharte", Toast.LENGTH_SHORT).show()
    }

    // Hora y batería para la barra de arriba (cada 15 s basta)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val battery = remember(now) {
        ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }
    val clock = remember(now) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)) }

    val ui = DeckUi(
        // Con la radio prendida, la barra de "lo que suena" muestra la estación
        nowPlaying = if (radioOn) NowPlaying(
            title = radioStation?.name ?: "Estática…",
            artist = String.format(Locale.US, "📻 Radio %.1f", radioFreq),
            isPlaying = radioStation != null,
        ) else nowPlaying,
        lastNotification = notifications.firstOrNull(),
        voiceMode = voiceMode,
        hasNotificationAccess = hasAccess,
        assistantPhase = assistantPhase,
        heard = heard,
        playlistNames = (0..1).map { Prefs.playlistName(ctx, it) },
        clock = clock,
        battery = battery,
    )
    val actions = DeckActions(
        previous = { MediaActions.previous(ctx) },
        playPause = { MediaActions.playPause(ctx) },
        next = { MediaActions.next(ctx) },
        volume = { up -> MediaActions.volume(ctx, up) },
        playlist = { slot ->
            if (!MediaActions.playPlaylist(ctx, Prefs.playlistLink(ctx, slot))) {
                Toast.makeText(ctx, "Pon el link de la playlist en Ajustes", Toast.LENGTH_SHORT).show()
            }
        },
        readLast = {
            val s = RideState.service
            if (s == null) Toast.makeText(ctx, "Falta el permiso de notificaciones", Toast.LENGTH_SHORT).show()
            else s.readLatest()
        },
        cycleVoice = {
            val nextMode = VoiceMode.entries[(voiceMode.ordinal + 1) % VoiceMode.entries.size]
            Prefs.setVoiceMode(ctx, nextMode)
            Toast.makeText(ctx, nextMode.label, Toast.LENGTH_SHORT).show()
        },
        assistant = {
            if (Assistant.hasMicPermission(ctx)) Assistant.toggle(ctx)
            else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        },
        openPlayer = { if (Radio.on.value) onOpenRadio() else runCatching { MediaActions.openPlayer(ctx) } },
        openSettings = onOpenSettings,
        openTelemetry = onOpenTelemetry,
        openNearby = onOpenNearby,
        openRadio = onOpenRadio,
        exit = { askExit = true },
        fixPermission = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
    )

    DeckLayout(ui, actions) { mod -> MapPanel(hasLocationPermission = hasLocation, modifier = mod) }
}

// ======================================================================= DISEÑO (sin estado)

/** Todo lo que la pantalla principal muestra. Sin Android: se puede dibujar en pruebas. */
data class DeckUi(
    val nowPlaying: NowPlaying,
    val lastNotification: RideNotification?,
    val voiceMode: VoiceMode,
    val hasNotificationAccess: Boolean,
    val assistantPhase: Assistant.Phase,
    val heard: String,
    val playlistNames: List<String>,
    val clock: String,
    val battery: Int,
)

class DeckActions(
    val previous: () -> Unit = {},
    val playPause: () -> Unit = {},
    val next: () -> Unit = {},
    val volume: (up: Boolean) -> Unit = {},
    val playlist: (slot: Int) -> Unit = {},
    val readLast: () -> Unit = {},
    val cycleVoice: () -> Unit = {},
    val assistant: () -> Unit = {},
    val openPlayer: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openTelemetry: () -> Unit = {},
    val openNearby: () -> Unit = {},
    val openRadio: () -> Unit = {},
    val exit: () -> Unit = {},
    val fixPermission: () -> Unit = {},
)

/**
 * Pantalla principal, pensada para usarse con guantes y de reojo:
 *  - Arriba, una barra con hora, batería y los accesos poco usados (lejos de los botones grandes).
 *  - El mapa con lo esencial encima (velocidad, calle, GPS, clima).
 *  - Lo que suena (tócalo para abrir Spotify).
 *  - Botones grandes: música, asistente al centro, volumen, playlists y mensajes.
 */
@Composable
fun DeckLayout(ui: DeckUi, actions: DeckActions, map: @Composable (Modifier) -> Unit) {
    val np = ui.nowPlaying
    val prev = Key("Anterior", Icons.Filled.SkipPrevious, Deck.Key, onClick = actions.previous)
    val play = Key(
        if (np.isPlaying) "Pausa" else "Play",
        if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
        Deck.Play, weight = 1.5f, big = true,
        onLongClick = actions.openPlayer, onClick = actions.playPause,
    )
    val next = Key("Siguiente", Icons.Filled.SkipNext, Deck.Key, onClick = actions.next)

    val volDown = Key("Vol −", Icons.AutoMirrored.Filled.VolumeDown, Deck.Key) { actions.volume(false) }
    val volUp = Key("Vol +", Icons.AutoMirrored.Filled.VolumeUp, Deck.Key) { actions.volume(true) }
    val assistant = Key(
        when (ui.assistantPhase) {
            Assistant.Phase.IDLE -> "Asistente"
            Assistant.Phase.LISTENING -> ui.heard.ifBlank { "Te escucho…" }
            Assistant.Phase.THINKING -> ui.heard.ifBlank { "Pensando…" }
        },
        if (ui.assistantPhase == Assistant.Phase.IDLE) Icons.Filled.Mic else Icons.Filled.GraphicEq,
        if (ui.assistantPhase == Assistant.Phase.IDLE) Deck.Assistant else Deck.Danger,
        weight = 1.5f, big = true, onClick = actions.assistant,
    )

    val playlists = (0..1).map { slot ->
        Key(ui.playlistNames.getOrElse(slot) { "Playlist ${slot + 1}" }, Icons.Filled.LibraryMusic, Deck.Playlist, small = true) {
            actions.playlist(slot)
        }
    }
    val readLast = Key("Leer", Icons.Filled.Campaign, Deck.Accent, small = true, onClick = actions.readLast)
    val voice = Key(
        ui.voiceMode.shortLabel,
        if (ui.voiceMode == VoiceMode.OFF) Icons.Filled.VoiceOverOff else Icons.Filled.RecordVoiceOver,
        if (ui.voiceMode == VoiceMode.OFF) Deck.Key else Deck.Voice,
        small = true, onClick = actions.cycleVoice,
    )

    val rows: List<Pair<Float, List<Key>>> = listOf(
        1.25f to listOf(prev, play, next),
        1.15f to listOf(volDown, assistant, volUp),
        0.85f to listOf(playlists[0], playlists[1], readLast, voice),
    )

    Column(
        Modifier
            .fillMaxSize()
            .background(Deck.Background)
            .systemBarsPadding()
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        TopBar(ui.clock, ui.battery, actions)

        if (!ui.hasNotificationAccess) PermissionBanner(actions.fixPermission)

        map(
            Modifier
                .weight(0.95f)
                .fillMaxWidth()
                .padding(4.dp)
                .clip(RoundedCornerShape(Deck.radius))
                .deckBorder(RoundedCornerShape(Deck.radius))
        )

        NowPlayingBar(np, actions.openPlayer)

        Column(Modifier.weight(1.2f).fillMaxWidth()) {
            rows.forEach { (w, row) ->
                Row(Modifier.weight(w).fillMaxWidth()) { row.forEach { DeckButton(it) } }
            }
        }

        LastNotificationBar(ui.lastNotification, actions.readLast)
    }
}

/** Descripción de un botón del deck. */
data class Key(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val weight: Float = 1f,
    val small: Boolean = false,
    val big: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowScope.DeckButton(key: Key) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Se "hunde" un poco al tocarlo: con guantes se nota que sí le diste
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, label = "press")
    val shape = RoundedCornerShape(Deck.radius)
    val content = Deck.onKey(key.color)
    Box(
        modifier = Modifier
            .weight(key.weight)
            .fillMaxHeight()
            .padding(4.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (pressed) key.color.copy(alpha = 0.75f) else key.color)
            .deckBorder(shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onLongClick = key.onLongClick?.let { lc -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); lc() } },
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress) // vibra para confirmar
                    key.onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            val iconSize = when { key.big -> 54.dp; key.small -> 28.dp; else -> 42.dp }
            val textSize = when {
                key.big -> 19.sp
                key.small -> 13.sp
                Deck.retro -> 14.sp // la letra de máquina es más ancha
                else -> 16.sp
            }
            Icon(key.icon, contentDescription = key.label, tint = content, modifier = Modifier.size(iconSize))
            Spacer(Modifier.height(2.dp))
            Text(
                if (Deck.retro) key.label.uppercase() else key.label,
                color = content,
                fontSize = textSize,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = if (key.big) 2 else 1,
                softWrap = key.big,
                overflow = TextOverflow.Ellipsis,
                lineHeight = textSize * 1.1f,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

/** Barra de arriba: hora, batería y accesos (Cerca, Telemetría, Ajustes, Salir). */
@Composable
private fun TopBar(clock: String, battery: Int, actions: DeckActions) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(clock, color = Deck.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            val batColor = when {
                battery in 0..15 -> Deck.Danger
                battery in 16..30 -> Deck.Accent
                else -> Deck.TextDim
            }
            Text(
                "🔋 ${if (battery >= 0) "$battery%" else "--"}",
                color = batColor, fontSize = 13.sp, maxLines = 1,
            )
        }
        TopIcon(Icons.Filled.Radio, "Radio", Deck.Text, actions.openRadio)
        TopIcon(Icons.Filled.Build, "Cerca", Deck.Text, actions.openNearby)
        TopIcon(Icons.Filled.Speed, "Viaje", Deck.Text, actions.openTelemetry)
        TopIcon(Icons.Filled.Settings, "Ajustes", Deck.Text, actions.openSettings)
        TopIcon(Icons.Filled.PowerSettingsNew, "Salir", Deck.Danger, actions.exit)
    }
}

@Composable
private fun TopIcon(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Column(
        Modifier
            .padding(start = 4.dp)
            .size(width = 50.dp, height = 48.dp)
            .clip(RoundedCornerShape(if (Deck.retro) 4.dp else 12.dp))
            .background(Deck.Card)
            .deckBorder(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Text(if (Deck.retro) label.uppercase() else label, color = Deck.TextDim, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun NowPlayingBar(np: NowPlaying, onOpenPlayer: () -> Unit) {
    val shape = RoundedCornerShape(Deck.radius)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(shape)
            .background(Deck.Card)
            .deckBorder(shape)
            .clickable(onClick = onOpenPlayer)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val art = np.art
        val artShape = RoundedCornerShape(if (Deck.retro) 4.dp else 14.dp)
        if (art != null) {
            Image(
                art.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = Deck.artFilter,
                modifier = Modifier.size(76.dp).clip(artShape).deckBorder(artShape),
            )
        } else {
            Box(
                Modifier.size(76.dp).clip(artShape).background(Deck.Key),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.MusicNote, null, tint = Deck.TextDim, modifier = Modifier.size(38.dp)) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                np.title.ifBlank { "Nada sonando" }.let { if (Deck.retro) it.uppercase() else it },
                color = Deck.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp,
            )
            Text(
                (if (Deck.retro) "> " else "") + np.artist.ifBlank { "Toca Play o di \"pon música\"" },
                color = Deck.TextDim, fontSize = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (np.isPlaying) {
            Icon(Icons.Filled.GraphicEq, contentDescription = "Sonando", tint = Deck.Play, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun LastNotificationBar(n: RideNotification?, onRead: () -> Unit) {
    val shape = RoundedCornerShape(Deck.radius)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(shape)
            .background(Deck.Card)
            .deckBorder(shape)
            .clickable(enabled = n != null, onClick = onRead)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (n == null) {
            Text("Sin mensajes nuevos", color = Deck.TextDim, fontSize = 16.sp)
            return@Row
        }
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (n.isCall) Deck.Danger else Deck.Accent))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                (if (Deck.retro) "> " else "") + "${n.title.ifBlank { n.appLabel }} · ${n.appLabel}",
                color = Deck.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(n.text, color = Deck.TextDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(timeAgo(n.time), color = Deck.TextDim, fontSize = 13.sp)
            Text(if (Deck.retro) "TOCA: LEER" else "Toca: leer", color = Deck.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun PermissionBanner(onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(Deck.Danger)
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Text(
            "Falta el permiso de notificaciones. Toca aquí, busca MotoDeck y actívalo.",
            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
        )
    }
}

private fun timeAgo(t: Long): String {
    val min = (System.currentTimeMillis() - t) / 60_000
    return when {
        min < 1 -> "ahora"
        min < 60 -> "hace $min min"
        else -> "hace ${min / 60} h"
    }
}
