package mx.cristopher.motodeck

import android.content.Intent
import android.content.res.Configuration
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
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DeckScreen(onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val nowPlaying by RideState.nowPlaying.collectAsState()
    val notifications by RideState.notifications.collectAsState()
    val voiceMode by RideState.voiceMode.collectAsState()
    val hasAccess by RideState.hasNotificationAccess.collectAsState()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // ---- Definición de los botones ----
    val prev = Key("Anterior", Icons.Filled.SkipPrevious, Deck.Key) { MediaActions.previous(ctx) }
    val play = Key(
        if (nowPlaying.isPlaying) "Pausa" else "Play",
        if (nowPlaying.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
        Deck.Play, weight = 1.4f,
    ) { MediaActions.playPause(ctx) }
    val next = Key("Siguiente", Icons.Filled.SkipNext, Deck.Key) { MediaActions.next(ctx) }
    val volDown = Key("Vol −", Icons.AutoMirrored.Filled.VolumeDown, Deck.Key) { MediaActions.volume(ctx, false) }
    val volUp = Key("Vol +", Icons.AutoMirrored.Filled.VolumeUp, Deck.Key) { MediaActions.volume(ctx, true) }
    val playlists = (0..1).map { slot ->
        Key(Prefs.playlistName(ctx, slot), Icons.Filled.LibraryMusic, Deck.Playlist) {
            if (!MediaActions.playPlaylist(ctx, Prefs.playlistLink(ctx, slot))) {
                Toast.makeText(ctx, "Pon el link de la playlist en Ajustes", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val readLast = Key("Leer último", Icons.Filled.Campaign, Deck.Accent) {
        val s = RideState.service
        if (s == null) Toast.makeText(ctx, "Falta el permiso de notificaciones", Toast.LENGTH_SHORT).show()
        else s.readLatest()
    }
    val voice = Key(
        voiceMode.label,
        if (voiceMode == VoiceMode.OFF) Icons.Filled.VoiceOverOff else Icons.Filled.RecordVoiceOver,
        if (voiceMode == VoiceMode.OFF) Deck.Key else Deck.Voice,
    ) {
        val nextMode = VoiceMode.entries[(voiceMode.ordinal + 1) % VoiceMode.entries.size]
        Prefs.setVoiceMode(ctx, nextMode)
    }

    val rows: List<List<Key>> = if (landscape) listOf(
        listOf(prev, play, next, volDown, volUp),
        listOf(playlists[0], playlists[1], readLast, voice),
    ) else listOf(
        listOf(prev, play, next),
        listOf(volDown, volUp),
        listOf(playlists[0], playlists[1]),
        listOf(readLast, voice),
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

        NowPlayingBar(nowPlaying, onOpenSettings)

        // La cuadrícula ocupa todo el espacio libre: botones lo más grandes posible
        Column(Modifier.weight(1f).fillMaxWidth()) {
            rows.forEach { row ->
                Row(Modifier.weight(1f).fillMaxWidth()) {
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
    val onClick: () -> Unit,
)

@Composable
fun RowScope.DeckButton(key: Key) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .weight(key.weight)
            .fillMaxSize()
            .padding(6.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(key.color)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress) // vibra para confirmar
                key.onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(key.icon, contentDescription = key.label, tint = Color.White, modifier = Modifier.size(52.dp))
            Spacer(Modifier.size(4.dp))
            Text(
                key.label,
                color = Color.White,
                fontSize = 18.sp,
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
private fun NowPlayingBar(np: NowPlaying, onOpenSettings: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Deck.Card)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val art = np.art
        if (art != null) {
            Image(
                art.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)),
            )
        } else {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(Deck.Key),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.MusicNote, null, tint = Deck.TextDim) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                np.title.ifBlank { "Nada sonando" },
                color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                np.artist.ifBlank { "Toca Play o elige una playlist" },
                color = Deck.TextDim, fontSize = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // Ajustes chiquito a propósito, para no picarle sin querer
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Filled.Settings, contentDescription = "Ajustes", tint = Deck.TextDim)
        }
    }
}

@Composable
private fun LastNotificationBar(n: RideNotification?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Deck.Card)
            .clickable(enabled = n != null) { RideState.service?.readLatest() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (n == null) {
            Text("Sin mensajes", color = Deck.TextDim, fontSize = 16.sp)
        } else {
            Column(Modifier.weight(1f)) {
                Text(
                    "${n.appLabel} · ${n.title}",
                    color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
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

private fun timeAgo(t: Long): String {
    val min = (System.currentTimeMillis() - t) / 60_000
    return when {
        min < 1 -> "ahora"
        min < 60 -> "hace $min min"
        else -> "hace ${min / 60} h"
    }
}

