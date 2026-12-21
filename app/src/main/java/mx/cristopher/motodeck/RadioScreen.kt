package mx.cristopher.motodeck

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Colores del radio de bulbos (en modo retro toma el verde fósforo). */
private object Tube {
    val glow get() = if (Deck.retro) Color(0xFF4DFF85) else Color(0xFFFFB547)
    val glowDim get() = if (Deck.retro) Color(0xFF2BB35A) else Color(0xFFB37A2A)
    val panel get() = if (Deck.retro) Color(0xFF07110A) else Color(0xFF1A120B)
    val face get() = if (Deck.retro) Color(0xFF0B160D) else Color(0xFF2A1C10)
    val needle = Color(0xFFFF3B2F)
}

@Composable
fun RadioScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Permiso para leer tu música: cada carpeta se vuelve una estación sin internet
    val musicLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Radio.scanMusic(ctx)
    }
    LaunchedEffect(Unit) {
        Radio.init(ctx)
        if (!Radio.hasMusicPermission(ctx)) musicLauncher.launch(Radio.musicPermission)
        if (Radio.stations.value.none { !it.offline }) Radio.refresh(ctx)
    }
    val song by Radio.songNow.collectAsState()
    val on by Radio.on.collectAsState()
    val freq by Radio.freq.collectAsState()
    val tuned by Radio.tuned.collectAsState()
    val signal by Radio.signal.collectAsState()
    val status by Radio.status.collectAsState()
    val stations by Radio.stations.collectAsState()
    val loading by Radio.loading.collectAsState()

    Column(
        Modifier.fillMaxSize().background(Deck.Background).systemBarsPadding().padding(8.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar", tint = Deck.Text) }
            Text(if (Deck.retro) "> RADIO" else "Radio", color = Deck.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        // ---- Carátula: frecuencia, estación y señal ----
        Column(
            Modifier.fillMaxWidth().padding(4.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.verticalGradient(listOf(Tube.face, Tube.panel)))
                .border(2.dp, Tube.glowDim.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val lit = if (on) Tube.glow else Tube.glowDim.copy(alpha = 0.4f)
            Text(
                String.format(Locale.US, "%.1f", freq),
                color = lit, fontSize = 68.sp, fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace, lineHeight = 70.sp,
            )
            Text("MHz", color = lit.copy(alpha = 0.8f), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Text(
                if (!on) "— apagada —" else tuned?.name ?: "· · · estática · · ·",
                color = lit, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
            val kind = tuned?.let { t ->
                when {
                    t.offline -> "📀 TU MÚSICA · SIN INTERNET"
                    t.local -> "📍 DE LA HUASTECA · POR INTERNET"
                    else -> "🌐 MÉXICO · POR INTERNET"
                }
            }
            if (on && kind != null) Text(kind, color = Tube.glowDim, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            if (on && song != null) Text(
                "♪ $song", color = lit.copy(alpha = 0.85f), fontSize = 14.sp, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(status, color = Tube.glowDim, fontSize = 13.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            SignalMeter(if (on) signal else 0f)
        }

        // ---- Cuadrante: arrastra o toca para mover la aguja ----
        Dial(
            freq = freq, stations = stations, lit = on,
            onTune = { Radio.tuneTo(ctx, it) },
            modifier = Modifier.fillMaxWidth().height(96.dp).padding(4.dp),
        )

        // ---- Perilla (gírala) + botones grandes para los guantes ----
        Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
            Knob(freq, on, Modifier.size(170.dp).padding(6.dp)) { Radio.tuneTo(ctx, it) }
        }
        Row(Modifier.fillMaxWidth().height(84.dp)) {
            BigRadioButton("◀ Estación", Deck.Key, Modifier.weight(1f)) { Radio.seek(ctx, false) }
            BigRadioButton(if (on) "Apagar" else "Prender", if (on) Deck.Danger else Deck.Play, Modifier.weight(1f), power = true) {
                Radio.toggle(ctx)
            }
            BigRadioButton("Estación ▶", Deck.Key, Modifier.weight(1f)) { Radio.seek(ctx, true) }
        }

        // Lista de estaciones: tócala para ir directo
        Spacer(Modifier.height(10.dp))
        Text(if (Deck.retro) "> ESTACIONES" else "Estaciones", color = Deck.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp))
        stations.forEach { st ->
            val sel = tuned?.id == st.id && on
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(Deck.radius))
                    .background(if (sel) Tube.glowDim.copy(alpha = 0.35f) else Deck.Card)
                    .deckBorder(RoundedCornerShape(Deck.radius))
                    .clickable { if (!Radio.on.value) Radio.turnOn(ctx); Radio.tuneTo(ctx, st.freq) }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    String.format(Locale.US, "%5.1f", st.freq), color = Tube.glow, fontSize = 18.sp,
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.width(12.dp))
                Text(st.name, color = Deck.Text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(if (st.offline) "📀" else if (st.local) "📍" else "🌐", fontSize = 16.sp)
            }
        }
        if (!Radio.hasMusicPermission(ctx)) {
            BigRadioButton("Usar mi música como estaciones (sin internet)", Deck.Playlist, Modifier.fillMaxWidth().height(60.dp)) {
                musicLauncher.launch(Radio.musicPermission)
            }
        }

        Spacer(Modifier.height(12.dp))
        var host by remember { mutableStateOf(Prefs.radioHost(ctx)) }
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Locutor", color = Deck.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("Al sintonizar te dice la estación y la hora.", color = Deck.TextDim, fontSize = 13.sp)
            }
            Switch(checked = host, onCheckedChange = { host = it; Prefs.setRadioHost(ctx, it) })
        }
        Spacer(Modifier.height(8.dp))
        BigRadioButton(
            if (loading) "Buscando estaciones…" else "Actualizar estaciones (${stations.size})",
            Deck.Card, Modifier.fillMaxWidth().height(56.dp),
        ) { if (!loading) scope.launch { Radio.refresh(ctx) } }
        Text(
            "Tu cel no tiene radio FM, así que: 📍 las estaciones de Huejutla y la Huasteca están en su frecuencia real " +
                "y se oyen por internet (~1 MB cada 2 min); 🌐 otras de México llenan los huecos; 📀 cada carpeta de música " +
                "de tu cel es una estación que funciona SIN internet. Gira la perilla, arrastra el cuadrante, toca una de la " +
                "lista o di \"siguiente estación\" al asistente.",
            color = Deck.TextDim, fontSize = 12.sp, modifier = Modifier.padding(8.dp),
        )
    }
}

@Composable
private fun SignalMeter(signal: Float) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("SEÑAL ", color = Tube.glowDim, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        val bars = (signal * 10).toInt()
        for (i in 0 until 10) {
            Box(
                Modifier.width(10.dp).height((6 + i * 2).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i < bars) Tube.glow else Tube.glowDim.copy(alpha = 0.25f))
            )
        }
    }
}

/** Cuadrante de FM con marcas, puntitos donde hay estación y la aguja roja. */
@Composable
private fun Dial(freq: Float, stations: List<Station>, lit: Boolean, onTune: (Float) -> Unit, modifier: Modifier) {
    val tune by rememberUpdatedState(onTune)
    val current by rememberUpdatedState(freq)
    val span = Radio.MAX_FREQ - Radio.MIN_FREQ
    Canvas(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Tube.panel)
            .border(2.dp, Tube.glowDim.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                detectTapGestures { o -> tune(Radio.MIN_FREQ + span * (o.x / size.width)) }
            }
            .pointerInput(Unit) {
                var f = 0f
                detectHorizontalDragGestures(onDragStart = { f = current }) { _, dx ->
                    f = (f + dx / size.width * span).coerceIn(Radio.MIN_FREQ, Radio.MAX_FREQ)
                    tune(Math.round(f * 10) / 10f)
                }
            }
    ) {
        val pad = 14.dp.toPx()
        val w = size.width - 2 * pad
        fun x(f: Float) = pad + (f - Radio.MIN_FREQ) / span * w
        val glow = if (lit) Tube.glow else Tube.glowDim.copy(alpha = 0.5f)
        // Marcas cada 0.5 MHz; números cada 2
        var f = Radio.MIN_FREQ
        val paint = android.graphics.Paint().apply {
            color = glow.toArgb(); textSize = 12.sp.toPx(); textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.MONOSPACE; isAntiAlias = true
        }
        while (f <= Radio.MAX_FREQ + 0.01f) {
            val major = (Math.round(f * 10) % 20) == 0
            val h = if (major) size.height * 0.35f else size.height * 0.18f
            drawLine(glow.copy(alpha = if (major) 0.9f else 0.5f), Offset(x(f), size.height - pad), Offset(x(f), size.height - pad - h), strokeWidth = if (major) 2.5f else 1.5f)
            if (major) drawContext.canvas.nativeCanvas.drawText(f.toInt().toString(), x(f), pad + 8.dp.toPx(), paint)
            f += 0.5f
        }
        // Estaciones
        // Estaciones: punto grande = de aquí, aro = tu música (sin internet), punto chico = México
        stations.forEach { s ->
            val c = Offset(x(s.freq), size.height * 0.45f)
            when {
                s.offline -> drawCircle(glow, radius = 4.dp.toPx(), center = c, style = Stroke(2.dp.toPx()))
                s.local -> drawCircle(glow, radius = 5.dp.toPx(), center = c)
                else -> drawCircle(glow.copy(alpha = 0.7f), radius = 2.5f.dp.toPx(), center = c)
            }
        }
        // Aguja
        val nx = x(freq)
        drawLine(Tube.needle.copy(alpha = 0.35f), Offset(nx, 4f), Offset(nx, size.height - 4f), strokeWidth = 10f)
        drawLine(Tube.needle, Offset(nx, 4f), Offset(nx, size.height - 4f), strokeWidth = 4f)
    }
}

/** Perilla redonda: gírala con el dedo. Una vuelta = 4 MHz. */
@Composable
private fun Knob(freq: Float, lit: Boolean, modifier: Modifier, onTune: (Float) -> Unit) {
    val tune by rememberUpdatedState(onTune)
    val current by rememberUpdatedState(freq)
    var angle by remember { mutableFloatStateOf(0f) }
    Canvas(
        modifier.pointerInput(Unit) {
            var last = 0f
            var f = 0f
            detectDragGestures(
                onDragStart = { o ->
                    last = Math.toDegrees(atan2((o.y - size.height / 2).toDouble(), (o.x - size.width / 2).toDouble())).toFloat()
                    f = current
                },
            ) { change, _ ->
                val p = change.position
                val a = Math.toDegrees(atan2((p.y - size.height / 2).toDouble(), (p.x - size.width / 2).toDouble())).toFloat()
                var d = a - last
                if (d > 180) d -= 360
                if (d < -180) d += 360
                last = a
                angle += d
                f = (f + d / 360f * 4f).coerceIn(Radio.MIN_FREQ, Radio.MAX_FREQ)
                tune(Math.round(f * 10) / 10f)
            }
        }
    ) {
        val r = size.minDimension / 2
        val c = Offset(size.width / 2, size.height / 2)
        // Aro con luz
        drawCircle(if (lit) Tube.glow.copy(alpha = 0.25f) else Color.Transparent, radius = r, center = c)
        drawCircle(Brush.radialGradient(listOf(Color(0xFF4A4A52), Color(0xFF16161A)), center = c, radius = r * 0.92f), radius = r * 0.92f, center = c)
        drawCircle(Color(0xFF000000).copy(alpha = 0.5f), radius = r * 0.92f, center = c, style = Stroke(3f))
        // Estrías
        rotate(angle, c) {
            for (i in 0 until 24) {
                val t = Math.toRadians(i * 15.0)
                drawLine(
                    Color(0xFF6A6A74),
                    Offset(c.x + (r * 0.74f) * cos(t).toFloat(), c.y + (r * 0.74f) * sin(t).toFloat()),
                    Offset(c.x + (r * 0.88f) * cos(t).toFloat(), c.y + (r * 0.88f) * sin(t).toFloat()),
                    strokeWidth = 3f,
                )
            }
            // Marca
            drawLine(if (lit) Tube.glow else Tube.glowDim, c, Offset(c.x, c.y - r * 0.6f), strokeWidth = 8f)
        }
        drawCircle(Color(0xFF26262C), radius = r * 0.22f, center = c)
    }
}

@Composable
private fun BigRadioButton(label: String, color: Color, modifier: Modifier, power: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier.padding(4.dp)
            .clip(RoundedCornerShape(Deck.radius))
            .background(color)
            .deckBorder(RoundedCornerShape(Deck.radius))
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (power) Icon(Icons.Filled.PowerSettingsNew, null, tint = Deck.onKey(color), modifier = Modifier.size(26.dp))
        if (power) Spacer(Modifier.width(6.dp))
        Text(
            if (Deck.retro) label.uppercase() else label, color = Deck.onKey(color),
            fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2,
        )
    }
}
