package mx.cristopher.motodeck

import android.Manifest
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun TelemetryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }

    // Mientras esta pantalla está abierta, sensores y GPS encendidos
    DisposableEffect(Unit) {
        val hasLoc = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (hasLoc) LocationHub.start(ctx, "telemetry")
        LeanMeter.start(ctx, "telemetry")
        onDispose {
            LocationHub.stop("telemetry")
            LeanMeter.stop("telemetry")
        }
    }

    Column(
        Modifier.fillMaxSize().background(Deck.Background).systemBarsPadding().padding(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar", tint = Deck.Text)
            }
            Text(
                if (Deck.retro) "> TELEMETRÍA" else "Telemetría",
                color = Deck.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
            )
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            listOf("En vivo", "Viajes", "Satélites").forEachIndexed { i, label ->
                val sel = tab == i
                Box(
                    Modifier
                        .weight(1f)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(Deck.radius))
                        .background(if (sel) Deck.Play else Deck.Card)
                        .deckBorder(RoundedCornerShape(Deck.radius))
                        .clickable { tab = i }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (Deck.retro) label.uppercase() else label,
                        color = if (sel) Deck.onKey(Deck.Play) else Deck.Text,
                        fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    )
                }
            }
        }
        when (tab) {
            0 -> LiveTab()
            1 -> TripsTab()
            else -> SatellitesTab()
        }
    }
}

// ---------------------------------------------------------------- EN VIVO

@Composable
private fun LiveTab() {
    val ctx = LocalContext.current
    val loc by LocationHub.location.collectAsState()
    val lean by LeanMeter.lean.collectAsState()
    val maxL by LeanMeter.maxLeft.collectAsState()
    val maxR by LeanMeter.maxRight.collectAsState()
    val latG by LeanMeter.lateralG.collectAsState()
    val longG by LeanMeter.longG.collectAsState()
    val maxBrake by LeanMeter.maxBrakeG.collectAsState()
    val maxAccel by LeanMeter.maxAccelG.collectAsState()
    val calibrated by LeanMeter.calibrated.collectAsState()
    val sensorsOk by LeanMeter.available.collectAsState()
    val recording by TripRecorder.recording.collectAsState()
    val trip by TripRecorder.current.collectAsState()
    @Suppress("UNUSED_VARIABLE") val tick = loc // recompone con cada posición
    val kmh = LocationHub.speedKmh()

    // Android 13+: permiso para mostrar la notificación de "grabando"
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        RecordingService.start(ctx)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // Velocidad grande
        Panel {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "${kmh.roundToInt()}",
                    color = Deck.Text, fontSize = 96.sp, fontWeight = FontWeight.Bold, lineHeight = 96.sp,
                )
                Text("km/h", color = Deck.TextDim, fontSize = 20.sp)
                val alt = loc?.takeIf { it.hasAltitude() }?.altitude
                Text(
                    "Altitud ${alt?.roundToInt() ?: "--"} m · rumbo ${loc?.takeIf { it.hasBearing() }?.bearing?.roundToInt() ?: "--"}°",
                    color = Deck.TextDim, fontSize = 15.sp,
                )
            }
        }

        // Inclinación
        Panel {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Label("Inclinación")
                LeanGauge(lean, maxL, maxR, Modifier.fillMaxWidth().height(150.dp))
                Text(
                    "${abs(lean).roundToInt()}° ${if (lean < -1) "IZQ" else if (lean > 1) "DER" else ""}",
                    color = Deck.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("máx izq ${maxL.roundToInt()}°", color = Deck.TextDim, fontSize = 15.sp)
                    Text("máx der ${maxR.roundToInt()}°", color = Deck.TextDim, fontSize = 15.sp)
                }
                Spacer(Modifier.height(6.dp))
                val status = when {
                    !sensorsOk -> "Tu cel no tiene giroscopio: no se puede medir la inclinación"
                    !calibrated -> "Calibrando: deja la moto derecha y parada 3 segundos"
                    else -> "Calibrado. Se recalibra solo cada vez que te detienes."
                }
                Text(status, color = if (calibrated) Deck.TextDim else Deck.Accent, fontSize = 14.sp, textAlign = TextAlign.Center)
                val vib by LeanMeter.vibration.collectAsState()
                val (vibTxt, vibColor) = when {
                    vib < 1f -> "Vibración baja" to Deck.TextDim
                    vib < 3f -> "Vibración media: filtro reforzado" to Deck.Accent
                    else -> "Vibración alta: filtro al máximo. Un amortiguador ayudaría" to Deck.Danger
                }
                Text(
                    String.format(Locale.US, "%s (%.1f m/s²)", vibTxt, vib),
                    color = vibColor, fontSize = 14.sp, textAlign = TextAlign.Center,
                )
                SmallButton("Calibrar ahora (moto derecha)") { LeanMeter.calibrateNow() }
            }
        }

        // Fuerzas G
        Panel {
            Column(Modifier.fillMaxWidth()) {
                Label("Fuerzas G")
                Row(Modifier.fillMaxWidth()) {
                    Stat("Lateral", String.format(Locale.US, "%.2f g", latG), Modifier.weight(1f))
                    Stat(
                        if (longG < 0) "Frenando" else "Acelerando",
                        String.format(Locale.US, "%.2f g", abs(longG)), Modifier.weight(1f),
                    )
                }
                Row(Modifier.fillMaxWidth()) {
                    Stat("Máx freno", String.format(Locale.US, "%.2f g", maxBrake), Modifier.weight(1f))
                    Stat("Máx acelerón", String.format(Locale.US, "%.2f g", maxAccel), Modifier.weight(1f))
                }
            }
        }

        // Grabación
        Panel {
            Column(Modifier.fillMaxWidth()) {
                Label(if (recording) "● Grabando viaje" else "Grabador de viajes")
                val t = trip
                if (recording && t != null) {
                    Row(Modifier.fillMaxWidth()) {
                        Stat("Distancia", String.format(Locale.US, "%.2f km", t.distanceM / 1000), Modifier.weight(1f))
                        Stat("Tiempo", formatDuration(t.durationS), Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Stat("Máx", "${t.maxKmh.roundToInt()} km/h", Modifier.weight(1f))
                        Stat("Promedio", "${t.avgMovingKmh.roundToInt()} km/h", Modifier.weight(1f))
                    }
                    Text("${t.points} puntos guardados", color = Deck.TextDim, fontSize = 14.sp)
                }
                BigButton(
                    if (recording) "Detener y guardar" else "Iniciar grabación",
                    if (recording) Deck.Danger else Deck.Play,
                ) {
                    if (recording) RecordingService.stop(ctx)
                    else if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else RecordingService.start(ctx)
                }
                Text(
                    "Sigue grabando aunque cambies de app o apagues la pantalla. Se detiene desde aquí o desde la notificación.",
                    color = Deck.TextDim, fontSize = 13.sp,
                )
            }
        }
    }
}

/** Semicírculo con aguja: 0° arriba, izquierda/derecha hasta 60°. */
@Composable
private fun LeanGauge(lean: Float, maxL: Float, maxR: Float, modifier: Modifier) {
    val text = Deck.Text
    val dim = Deck.TextDim
    val accent = Deck.Accent
    Canvas(modifier) {
        val cx = size.width / 2
        val cy = size.height * 0.95f
        val r = minOf(size.width / 2, size.height) * 0.9f
        fun point(deg: Float, rr: Float): Offset {
            val a = Math.toRadians((deg - 90).toDouble())
            return Offset(cx + (rr * cos(a)).toFloat(), cy + (rr * sin(a)).toFloat())
        }
        // Arco de -60° a +60°
        drawArc(
            dim, startAngle = -150f, sweepAngle = 120f, useCenter = false,
            topLeft = Offset(cx - r, cy - r), size = androidx.compose.ui.geometry.Size(2 * r, 2 * r),
            style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
        )
        // Marcas cada 15°
        for (d in -60..60 step 15) {
            drawLine(dim, point(d.toFloat(), r * 0.82f), point(d.toFloat(), r * 1.0f), strokeWidth = 3.dp.toPx())
        }
        // Máximos
        drawLine(accent, point(-maxL.coerceAtMost(60f), r * 0.7f), point(-maxL.coerceAtMost(60f), r * 1.05f), strokeWidth = 4.dp.toPx())
        drawLine(accent, point(maxR.coerceAtMost(60f), r * 0.7f), point(maxR.coerceAtMost(60f), r * 1.05f), strokeWidth = 4.dp.toPx())
        // Aguja
        drawLine(text, Offset(cx, cy), point(lean.coerceIn(-60f, 60f), r * 0.95f), strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(text, radius = 8.dp.toPx(), center = Offset(cx, cy))
    }
}

// ---------------------------------------------------------------- VIAJES

@Composable
private fun TripsTab() {
    val ctx = LocalContext.current
    val version by TripRecorder.tripsVersion.collectAsState()
    val trips = remember(version) { TripRecorder.listTrips(ctx) }
    val fmt = remember { SimpleDateFormat("EEE d MMM · HH:mm", Locale("es", "MX")) }

    if (trips.isEmpty()) {
        Panel {
            Text(
                "Todavía no hay viajes. Ve a \"En vivo\" y toca Iniciar grabación.",
                color = Deck.TextDim, fontSize = 16.sp,
            )
        }
        return
    }
    val totalKm = trips.sumOf { it.distanceM } / 1000
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                String.format(Locale.US, "%d viajes · %.1f km en total", trips.size, totalKm),
                color = Deck.TextDim, fontSize = 15.sp, modifier = Modifier.padding(8.dp),
            )
        }
        items(trips, key = { it.id }) { t ->
            Panel {
                Column(Modifier.fillMaxWidth()) {
                    Text(fmt.format(Date(t.startMs)), color = Deck.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth()) {
                        Stat("Distancia", String.format(Locale.US, "%.2f km", t.distanceM / 1000), Modifier.weight(1f))
                        Stat("Tiempo", formatDuration(t.durationS), Modifier.weight(1f))
                        Stat("Máx", "${t.maxKmh.roundToInt()} km/h", Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Stat("Prom.", "${t.avgMovingKmh.roundToInt()} km/h", Modifier.weight(1f))
                        Stat("Incl.", "${t.maxLeanL.roundToInt()}° / ${t.maxLeanR.roundToInt()}°", Modifier.weight(1f))
                        Stat("Freno", String.format(Locale.US, "%.2f g", t.maxBrakeG), Modifier.weight(1f))
                    }
                    if (!t.minAltM.isNaN()) {
                        Text(
                            "Altitud ${t.minAltM.roundToInt()}–${t.maxAltM.roundToInt()} m · ${t.points} puntos",
                            color = Deck.TextDim, fontSize = 13.sp,
                        )
                    }
                    Row(Modifier.fillMaxWidth()) {
                        SmallButton("GPX", Modifier.weight(1f)) { TripRecorder.share(ctx, t.id, "gpx") }
                        SmallButton("CSV", Modifier.weight(1f)) { TripRecorder.share(ctx, t.id, "csv") }
                        SmallButton("Borrar", Modifier.weight(1f), danger = true) { TripRecorder.delete(ctx, t.id) }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- SATÉLITES

private data class Constellation(val name: String, val flag: String, val color: Color)

private fun constellation(type: Int) = when (type) {
    GnssStatus.CONSTELLATION_GPS -> Constellation("GPS", "🇺🇸", Color(0xFF4FC3F7))
    GnssStatus.CONSTELLATION_GLONASS -> Constellation("GLONASS", "🇷🇺", Color(0xFFFF7043))
    GnssStatus.CONSTELLATION_GALILEO -> Constellation("Galileo", "🇪🇺", Color(0xFFFFD54F))
    GnssStatus.CONSTELLATION_BEIDOU -> Constellation("BeiDou", "🇨🇳", Color(0xFFEF5350))
    GnssStatus.CONSTELLATION_QZSS -> Constellation("QZSS", "🇯🇵", Color(0xFFBA68C8))
    GnssStatus.CONSTELLATION_SBAS -> Constellation("SBAS", "🛰", Color(0xFF90A4AE))
    else -> Constellation("Otro", "?", Color(0xFF9E9E9E))
}

@Composable
private fun SatellitesTab() {
    val sats by LocationHub.satellites.collectAsState()
    val loc by LocationHub.location.collectAsState()
    val retro = Deck.retro

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Panel {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Label("Cielo (arriba = norte)")
                SkyPlot(sats, retro, Modifier.fillMaxWidth().aspectRatio(1f))
                Text(
                    "${sats.count { it.used }} en uso de ${sats.size} visibles" +
                        (loc?.let { " · ±${it.accuracy.roundToInt()} m" } ?: ""),
                    color = Deck.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                )
                Text("Relleno = usado para ubicarte · tamaño = fuerza de la señal", color = Deck.TextDim, fontSize = 13.sp)
            }
        }
        Panel {
            Column(Modifier.fillMaxWidth()) {
                Label("Por constelación")
                sats.groupBy { it.constellation }.toList().sortedByDescending { it.second.size }.forEach { (type, list) ->
                    val c = constellation(type)
                    val avg = list.filter { it.cn0 > 0 }.map { it.cn0 }.average().takeIf { !it.isNaN() } ?: 0.0
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp).clip(RoundedCornerShape(7.dp)).background(if (retro) Deck.Text else c.color))
                        Spacer(Modifier.size(8.dp))
                        Text("${c.flag} ${c.name}", color = Deck.Text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Text(
                            "${list.count { it.used }}/${list.size} · ${avg.roundToInt()} dB-Hz",
                            color = Deck.TextDim, fontSize = 15.sp,
                        )
                    }
                }
                if (sats.isEmpty()) Text("Sal al aire libre para ver satélites.", color = Deck.TextDim, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun SkyPlot(sats: List<Sat>, retro: Boolean, modifier: Modifier) {
    val grid = Deck.TextDim
    val green = Deck.Text
    Canvas(modifier.padding(8.dp)) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = minOf(size.width, size.height) / 2 * 0.95f
        // Anillos: horizonte (0°), 30°, 60°, cenit
        listOf(1f, 2f / 3f, 1f / 3f).forEach {
            drawCircle(grid, radius = r * it, center = c, style = Stroke(width = 2f))
        }
        drawLine(grid, Offset(c.x - r, c.y), Offset(c.x + r, c.y), strokeWidth = 1.5f)
        drawLine(grid, Offset(c.x, c.y - r), Offset(c.x, c.y + r), strokeWidth = 1.5f)

        sats.forEach { s ->
            if (s.elevation < 0) return@forEach
            val dist = r * (1f - s.elevation / 90f)
            val a = Math.toRadians((s.azimuth - 90).toDouble())
            val p = Offset(c.x + (dist * cos(a)).toFloat(), c.y + (dist * sin(a)).toFloat())
            val color = if (retro) green else constellation(s.constellation).color
            val dot = (4f + s.cn0.coerceIn(0f, 50f) / 50f * 10f).dp.toPx()
            if (s.used) drawCircle(color, radius = dot, center = p)
            else drawCircle(color, radius = dot, center = p, style = Stroke(width = 2.dp.toPx()))
        }
    }
}

// ---------------------------------------------------------------- PIEZAS

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(Deck.Card)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .padding(14.dp)
    ) { content() }
}

@Composable
private fun Label(text: String) {
    Text(
        if (Deck.retro) "> ${text.uppercase()}" else text,
        color = Deck.Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(vertical = 4.dp)) {
        Text(label, color = Deck.TextDim, fontSize = 13.sp)
        Text(value, color = Deck.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BigButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(color)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .clickable(onClick = onClick)
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (Deck.retro) label.uppercase() else label,
            color = Deck.onKey(color).let { if (color == Deck.Danger) Color.White else it },
            fontSize = 20.sp, fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SmallButton(
    label: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .padding(4.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(if (danger) Deck.Danger.copy(alpha = 0.25f) else Deck.Key)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (Deck.retro) label.uppercase() else label,
            color = if (danger) Deck.Danger else Deck.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold,
        )
    }
}

private fun formatDuration(s: Long): String {
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m}m ${s % 60}s"
}
