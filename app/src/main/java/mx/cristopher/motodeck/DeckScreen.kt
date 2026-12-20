package mx.cristopher.motodeck

import android.Manifest
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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

@Composable
fun DeckScreen(
    onOpenSettings: () -> Unit,
    onOpenTelemetry: () -> Unit,
    onOpenNearby: () -> Unit,
    onExit: () -> Unit,
) {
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
    val ctx = LocalContext.current
    val nowPlaying by RideState.nowPlaying.collectAsState()
    val notifications by RideState.notifications.collectAsState()
    val voiceMode by RideState.voiceMode.collectAsState()
    val hasAccess by RideState.hasNotificationAccess.collectAsState()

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

    // ---- Definición de los botones ----
    val prev = Key("Anterior", Icons.Filled.SkipPrevious, Deck.Key) { MediaActions.previous(ctx) }
    val play = Key(
        if (nowPlaying.isPlaying) "Pausa" else "Play",
        if (nowPlaying.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
        Deck.Play, weight = 1.4f,
    ) { MediaActions.playPause(ctx) }
    val next = Key("Siguiente", Icons.Filled.SkipNext, Deck.Key) { MediaActions.next(ctx) }
    val volDown = Key("Vol −", Icons.AutoMirrored.Filled.VolumeDown, Deck.Key, small = true) { MediaActions.volume(ctx, false) }
    val volUp = Key("Vol +", Icons.AutoMirrored.Filled.VolumeUp, Deck.Key, small = true) { MediaActions.volume(ctx, true) }
    val playlists = (0..1).map { slot ->
        Key(Prefs.playlistName(ctx, slot), Icons.Filled.LibraryMusic, Deck.Playlist, small = true) {
            if (!MediaActions.playPlaylist(ctx, Prefs.playlistLink(ctx, slot))) {
                Toast.makeText(ctx, "Pon el link de la playlist en Ajustes", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val readLast = Key("Leer", Icons.Filled.Campaign, Deck.Accent, small = true) {
        val s = RideState.service
        if (s == null) Toast.makeText(ctx, "Falta el permiso de notificaciones", Toast.LENGTH_SHORT).show()
        else s.readLatest()
    }
    val voice = Key(
        voiceMode.shortLabel,
        if (voiceMode == VoiceMode.OFF) Icons.Filled.VoiceOverOff else Icons.Filled.RecordVoiceOver,
        if (voiceMode == VoiceMode.OFF) Deck.Key else Deck.Voice,
        small = true,
    ) {
        val nextMode = VoiceMode.entries[(voiceMode.ordinal + 1) % VoiceMode.entries.size]
        Prefs.setVoiceMode(ctx, nextMode)
    }

    // Asistente de voz: toca, habla ("pon música", "gasolinera cercana", "tope aquí"…)
    val assistantPhase by Assistant.phase.collectAsState()
    val heard by Assistant.heard.collectAsState()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Assistant.listen(ctx)
        else Toast.makeText(ctx, "Sin permiso del micrófono no puedo escucharte", Toast.LENGTH_SHORT).show()
    }
    val assistant = Key(
        when (assistantPhase) {
            Assistant.Phase.IDLE -> "Asistente"
            Assistant.Phase.LISTENING -> heard.ifBlank { "Te escucho…" }
            Assistant.Phase.THINKING -> heard.ifBlank { "…" }
        },
        if (assistantPhase == Assistant.Phase.IDLE) Icons.Filled.Mic else Icons.Filled.GraphicEq,
        if (assistantPhase == Assistant.Phase.IDLE) Deck.Voice else Deck.Play,
        weight = 1.3f,
    ) {
        if (Assistant.hasMicPermission(ctx)) Assistant.toggle(ctx)
        else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    // Vertical: controles grandes arriba, luego chicos, luego playlists con el asistente en medio
    val rows: List<Pair<Float, List<Key>>> = listOf(
        1.3f to listOf(prev, play, next),
        1f to listOf(volDown, volUp, readLast, voice),
        1f to listOf(playlists[0], assistant, playlists[1]),
    )

    Column(
        Modifier
            .fillMaxSize()
            .background(Deck.Background)
            .systemBarsPadding()
            .padding(8.dp)
    ) {
        if (!hasAccess) {
            PermissionBanner {
                ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        if (Deck.retro) RetroHeader()

        // Mapa con tu ubicación
        MapPanel(
            hasLocationPermission = hasLocation,
            onOpenNearby = onOpenNearby,
            onExit = { askExit = true },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(6.dp)
                .clip(RoundedCornerShape(Deck.radius))
                .deckBorder(RoundedCornerShape(Deck.radius)),
        )

        // Carátula grande + canción
        NowPlayingBar(nowPlaying, onOpenSettings, onOpenTelemetry)

        // Botones
        Column(Modifier.weight(1.15f).fillMaxWidth()) {
            rows.forEach { (w, row) ->
                Row(Modifier.weight(w).fillMaxWidth()) {
                    row.forEach { DeckButton(it) }
                }
            }
        }

        LastNotificationBar(notifications.firstOrNull())
    }
}

/** Descripción de un botón del deck. */
data class Key(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val weight: Float = 1f,
    val small: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
fun RowScope.DeckButton(key: Key) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .weight(key.weight)
            .fillMaxSize()
            .padding(5.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(key.color)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress) // vibra para confirmar
                key.onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val iconSize: Dp = if (key.small) 34.dp else 52.dp
            val textSize: TextUnit = if (key.small) 14.sp else 18.sp
            val content = Deck.onKey(key.color)
            Icon(key.icon, contentDescription = key.label, tint = content, modifier = Modifier.size(iconSize))
            Spacer(Modifier.size(2.dp))
            Text(
                if (Deck.retro) key.label.uppercase() else key.label,
                color = content,
                fontSize = textSize,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }
}

@Composable
private fun NowPlayingBar(np: NowPlaying, onOpenSettings: () -> Unit, onOpenTelemetry: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(Deck.Card)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val art = np.art
        if (art != null) {
            Image(
                art.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = Deck.artFilter,
                modifier = Modifier.size(112.dp).clip(RoundedCornerShape(Deck.radius)).deckBorder(RoundedCornerShape(Deck.radius)),
            )
        } else {
            Box(
                Modifier.size(112.dp).clip(RoundedCornerShape(16.dp)).background(Deck.Key),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.MusicNote, null, tint = Deck.TextDim, modifier = Modifier.size(48.dp)) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                np.title.ifBlank { "Nada sonando" }.let { if (Deck.retro) it.uppercase() else it },
                color = Deck.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 28.sp,
            )
            Spacer(Modifier.size(4.dp))
            Text(
                (if (Deck.retro) "> " else "") + np.artist.ifBlank { "Toca Play o elige una playlist" },
                color = Deck.TextDim, fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // Telemetría y ajustes chiquitos a propósito, para no picarles sin querer
        Column {
            IconButton(onClick = onOpenTelemetry) {
                Icon(Icons.Filled.Speed, contentDescription = "Telemetría", tint = Deck.TextDim)
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "Ajustes", tint = Deck.TextDim)
            }
        }
    }
}

@Composable
private fun LastNotificationBar(n: RideNotification?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(Deck.Card)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .clickable(enabled = n != null) { RideState.service?.readLatest() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (n == null) {
            Text("Sin mensajes", color = Deck.TextDim, fontSize = 16.sp)
        } else {
            Column(Modifier.weight(1f)) {
                Text(
                    (if (Deck.retro) "> " else "") + "${n.appLabel} · ${n.title}",
                    color = Deck.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    n.text, color = Deck.TextDim, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(timeAgo(n.time), color = Deck.TextDim, fontSize = 14.sp)
        }
    }
}

@Composable
private fun PermissionBanner(onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Deck.Danger)
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Text(
            "Falta el permiso de notificaciones. Toca aquí, busca MotoDeck y actívalo.",
            color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
        )
    }
}

/** Barra de arriba en modo retro: nombre, hora y batería. */
@Composable
private fun RetroHeader() {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val battery = remember(now) {
        ctx.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }
    val time = remember(now) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("> MOTODECK v0.8", color = Deck.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f))
        Text("$time  BAT $battery%", color = Deck.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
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

