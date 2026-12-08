package mx.cristopher.motodeck

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** "Cerca de mí": vulcanizadoras, talleres y gasolineras con flecha y distancia, sin datos. */
@Composable
fun NearbyScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pois by Pois.list.collectAsState()
    val loc by LocationHub.location.collectAsState()
    val downloading by Pois.downloading.collectAsState()
    val result by Pois.lastResult.collectAsState()
    var type by remember { mutableStateOf(PoiType.TYRES) }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    val here = loc
    val moving = here != null && here.hasBearing() && here.hasSpeed() && here.speed > 2f
    val sorted = remember(pois, here, type) {
        if (here == null) emptyList()
        else pois.filter { it.type == type }
            .map { it to Geo.distance(here.latitude, here.longitude, it.lat, it.lon) }
            .sortedBy { it.second }
            .take(30)
    }

    Column(Modifier.fillMaxSize().background(Deck.Background).systemBarsPadding().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar", tint = Deck.Text) }
            Text(if (Deck.retro) "> CERCA DE MÍ" else "Cerca de mí", color = Deck.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        // Categorías grandes
        Row(Modifier.fillMaxWidth()) {
            PoiType.entries.forEach { t ->
                val sel = t == type
                Box(
                    Modifier.weight(1f).padding(4.dp)
                        .clip(RoundedCornerShape(Deck.radius))
                        .background(if (sel) Deck.Play else Deck.Card)
                        .deckBorder(RoundedCornerShape(Deck.radius))
                        .clickable { type = t }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t.emoji, fontSize = 26.sp)
                        Text(
                            if (Deck.retro) t.label.uppercase() else t.label,
                            color = if (sel) Deck.onKey(Deck.Play) else Deck.Text,
                            fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        if (pois.isEmpty()) {
            Text(
                "Todavía no hay puntos. Con WiFi o datos, descarga los de la Huasteca (una sola vez):",
                color = Deck.TextDim, fontSize = 15.sp, modifier = Modifier.padding(8.dp),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            ActionChip(if (downloading) "Descargando…" else "Descargar de OpenStreetMap", Modifier.weight(1f)) {
                if (!downloading) scope.launch { Pois.download() }
            }
            ActionChip("+ Agregar aquí", Modifier.weight(1f)) {
                if (here == null) Toast.makeText(ctx, "Esperando GPS…", Toast.LENGTH_SHORT).show()
                else adding = !adding
            }
        }
        result?.let { Text(it, color = Deck.TextDim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp)) }

        if (adding && here != null) {
            Column(Modifier.fillMaxWidth().padding(6.dp)) {
                OutlinedTextField(
                    value = newName, onValueChange = { newName = it },
                    label = { Text("Nombre (${type.label} donde estás ahora)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                ActionChip("Guardar ${type.emoji}", Modifier.fillMaxWidth()) {
                    Pois.addMine(type, newName, here.latitude, here.longitude)
                    newName = ""; adding = false
                    Toast.makeText(ctx, "Guardado", Toast.LENGTH_SHORT).show()
                }
            }
        }

        if (here == null) {
            Text("Esperando señal de GPS…", color = Deck.Accent, fontSize = 16.sp, modifier = Modifier.padding(8.dp))
        } else if (sorted.isEmpty() && pois.isNotEmpty()) {
            Text("No hay ${type.label.lowercase()}s guardadas en la zona.", color = Deck.TextDim, fontSize = 15.sp, modifier = Modifier.padding(8.dp))
        }
        if (here != null && !moving) {
            Text("Flechas con el norte arriba. En movimiento giran según hacia dónde vas.",
                color = Deck.TextDim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(sorted, key = { it.first.id }) { (p, d) ->
                val brg = Geo.bearing(here!!.latitude, here.longitude, p.lat, p.lon)
                val arrow = if (moving) Geo.angleDiff(brg, here.bearing) else brg
                Row(
                    Modifier.fillMaxWidth().padding(5.dp)
                        .clip(RoundedCornerShape(Deck.radius))
                        .background(Deck.Card)
                        .deckBorder(RoundedCornerShape(Deck.radius))
                        .clickable {
                            // Abrir en una app de mapas (Google Maps, OsmAnd…) para ruta por calles
                            val uri = Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(p.name)})")
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Navigation, contentDescription = null, tint = Deck.Play,
                        modifier = Modifier.size(44.dp).rotate(arrow),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (p.mine) "★ " else "") + p.name, color = Deck.Text, fontSize = 18.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text("al ${Geo.cardinal(brg)}", color = Deck.TextDim, fontSize = 14.sp)
                    }
                    Text(
                        if (d < 1000) "${d.roundToInt()} m" else String.format(Locale.US, "%.1f km", d / 1000),
                        color = Deck.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    )
                    if (p.mine) {
                        IconButton(onClick = { Pois.remove(p.id) }) { Text("✕", color = Deck.Danger, fontSize = 18.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.padding(4.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(Deck.Key)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (Deck.retro) label.uppercase() else label, color = Deck.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}
