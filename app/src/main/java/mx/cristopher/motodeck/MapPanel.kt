package mx.cristopher.motodeck

import android.Manifest
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.geojson.LineString
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/** Centro de Huejutla de Reyes, por si todavía no hay señal de GPS. */
private val HUEJUTLA = LatLng(21.1406, -98.4194)

/**
 * Mapa (OpenFreeMap) con tu ubicación. Te sigue mientras avanzas; si lo mueves
 * con el dedo, el botón de la mira lo vuelve a centrar en ti.
 */
@SuppressLint("MissingPermission")
@Composable
fun MapPanel(
    hasLocationPermission: Boolean,
    modifier: Modifier = Modifier,
    onOpenNearby: () -> Unit = {},
    onExit: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val light by OfflineMap.lightStyle.collectAsState()
    val night by NightMode.isNight.collectAsState()

    val mapView = remember {
        MapLibre.getInstance(ctx.applicationContext)
        val options = MapLibreMapOptions.createFromAttributes(ctx).textureMode(true)
        MapView(ctx, options).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val lastFix by LocationHub.location.collectAsState()
    val gpsEnabled by LocationHub.gpsEnabled.collectAsState()
    val sats by LocationHub.satellites.collectAsState()
    val satsUsed = sats.count { it.used }
    val satsSeen = sats.size
    val recording by TripRecorder.recording.collectAsState()
    val trip by TripRecorder.current.collectAsState()
    var following by remember { mutableStateOf(true) }
    var lastGestureMs by remember { mutableLongStateOf(0L) }
    var updates by remember { mutableIntStateOf(0) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            nowMs = System.currentTimeMillis()
            if (!following && nowMs - lastGestureMs > 8_000) following = true
        }
    }
    val precise = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    LaunchedEffect(Unit) {
        mapView.getMapAsync { m ->
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isCompassEnabled = false
            m.cameraPosition = CameraPosition.Builder().target(HUEJUTLA).zoom(15.0).build()
            // Si mueves el mapa con el dedo, deja de seguirte
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    following = false
                    lastGestureMs = System.currentTimeMillis()
                }
            }
            map = m
        }
    }

    // Carga el estilo (oscuro o claro)
    val retro = Deck.retro
    LaunchedEffect(map, light, retro, night) {
        val m = map ?: return@LaunchedEffect
        style = null
        m.setStyle(Style.Builder().fromUri(OfflineMap.styleUrl(light && !retro && !night))) { s -> style = s }
    }

    // Capas: topes y puntos útiles (se vuelven a poner si cambia el estilo)
    val bumps by Bumps.list.collectAsState()
    val pois by Pois.list.collectAsState()
    LaunchedEffect(style, bumps) {
        val s = style ?: return@LaunchedEffect
        val confirmed = bumps.filter { it.confirmed }.map { Point.fromLngLat(it.lon, it.lat) }
        val maybe = bumps.filter { it.assigned && !it.confirmed }.map { Point.fromLngLat(it.lon, it.lat) }
        val loose = bumps.filter { !it.assigned }.map { Point.fromLngLat(it.lon, it.lat) }
        upsertCircles(s, "bumps-ok", confirmed, "#FF3D00", 7f)
        upsertCircles(s, "bumps-maybe", maybe, "#FFA000", 5f)
        upsertCircles(s, "bumps-loose", loose, "#9E9E9E", 3.5f)
    }

    // Tramo de calle donde el map matching dice que vas (para verificar que no se confunda)
    val road by Roads.state.collectAsState()
    val roadsReady by Roads.graphFlow.collectAsState()
    LaunchedEffect(style, road?.match?.edge) {
        val s = style ?: return@LaunchedEffect
        val pts = road?.line.orEmpty().map { Point.fromLngLat(it.second, it.first) }
        val fc = if (pts.size >= 2) FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(pts)))
        else FeatureCollection.fromFeatures(emptyList())
        val src = s.getSourceAs<GeoJsonSource>("matched")
        if (src != null) src.setGeoJson(fc)
        else {
            s.addSource(GeoJsonSource("matched", fc))
            s.addLayer(
                LineLayer("matched-layer", "matched").withProperties(
                    PropertyFactory.lineColor("#00E5FF"),
                    PropertyFactory.lineWidth(7f),
                    PropertyFactory.lineOpacity(0.55f),
                )
            )
        }
    }
    LaunchedEffect(style, pois) {
        val s = style ?: return@LaunchedEffect
        PoiType.entries.forEach { t ->
            upsertCircles(
                s, "poi-${t.name}",
                pois.filter { it.type == t }.map { Point.fromLngLat(it.lon, it.lat) },
                t.color, 6f,
            )
        }
    }

    // Mapa en verde fósforo (modo retro): filtro sobre la superficie donde se dibuja.
    // De día, mucho más contraste para que se lea con sol.
    LaunchedEffect(map, retro, night) {
        if (map == null) return@LaunchedEffect
        val texture = findTextureView(mapView) ?: return@LaunchedEffect
        if (retro) {
            val matrix = if (night) GREEN_PHOSPHOR else GREEN_PHOSPHOR_DAY
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
            texture.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            texture.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    // Punto con tu ubicación (GPS, funciona sin datos)
    LaunchedEffect(style, hasLocationPermission) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (!hasLocationPermission) return@LaunchedEffect
        val lc = m.locationComponent
        lc.activateLocationComponent(
            LocationComponentActivationOptions.builder(ctx, s)
                .useDefaultLocationEngine(false) // nosotros le pasamos el GPS directo
                .build()
        )
        lc.isLocationComponentEnabled = true
        lc.cameraMode = CameraMode.NONE
        lc.renderMode = RenderMode.GPS
        lastFix?.let {
            lc.forceLocationUpdate(it)
            m.cameraPosition = CameraPosition.Builder().target(LatLng(it.latitude, it.longitude)).zoom(16.0).build()
        }
    }

    // ---- GPS compartido (LocationHub) ----
    DisposableEffect(hasLocationPermission) {
        if (!hasLocationPermission) return@DisposableEffect onDispose {}
        LocationHub.start(ctx, "map")
        onDispose { LocationHub.stop("map") }
    }

    // Cada posición nueva: mover el punto y, si te sigue, la cámara
    LaunchedEffect(lastFix, map) {
        val location = lastFix ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        updates++
        val lc = m.locationComponent
        if (lc.isLocationComponentActivated) lc.forceLocationUpdate(location)
        if (following) {
            val speedKmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
            // Más rápido = más lejos, para ver lo que viene
            val zoom = when {
                speedKmh > 70 -> 15.0
                speedKmh > 35 -> 16.0
                else -> 17.0
            }
            // Gira el mapa hacia donde vas (solo en movimiento, para que no baile parado)
            val bearing = if (location.hasBearing() && speedKmh > 6) location.bearing.toDouble()
            else m.cameraPosition.bearing
            val camera = CameraPosition.Builder()
                .target(LatLng(location.latitude, location.longitude))
                .zoom(zoom)
                .bearing(bearing)
                .tilt(if (speedKmh > 6) 40.0 else 0.0)
                .build()
            m.animateCamera(CameraUpdateFactory.newCameraPosition(camera), 950)
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // Indicador de GPS: precisión y velocidad
        val fix = lastFix
        val (statusText, statusColor) = when {
            !hasLocationPermission -> "Sin permiso de ubicación" to Deck.Danger
            !gpsEnabled -> "Prende la ubicación del cel" to Deck.Danger
            !precise -> "Activa 'ubicación precisa'" to Deck.Accent
            fix == null -> "Buscando GPS… satélites $satsUsed/$satsSeen" to Deck.Accent
            fix.provider != LocationManager.GPS_PROVIDER ->
                "Aproximada · satélites $satsUsed/$satsSeen" to Deck.Accent
            else -> {
                val ageS = ((nowMs - fix.time) / 1000).coerceAtLeast(0)
                val kmh = if (fix.hasSpeed()) (fix.speed * 3.6f).roundToInt() else 0
                if (ageS > 10) "Sin señal hace ${ageS}s · sat $satsUsed/$satsSeen" to Deck.Accent
                else "GPS ±${fix.accuracy.roundToInt()} m · $kmh km/h · #$updates" to Deck.Play
            }
        }
        Text(
            statusText,
            color = if (Deck.retro) statusColor else Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .clip(RoundedCornerShape(if (Deck.retro) 4.dp else 12.dp))
                .background(if (Deck.retro) Deck.Background.copy(alpha = 0.85f) else statusColor.copy(alpha = 0.85f))
                .deckBorder(RoundedCornerShape(4.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )

        // Calle detectada por el map matching
        val (roadTxt, roadCol) = when {
            roadsReady == null -> "🛣️ Descarga las calles en Ajustes" to Deck.Accent
            road == null -> "🛣️ Buscando calle…" to Deck.TextDim
            road!!.offNetwork -> "🛣️ Calle no mapeada · sin avisos" to Deck.Accent
            else -> {
                val c = ((road!!.match?.confidence ?: 0.0) * 100).roundToInt()
                "🛣️ ${road!!.street} · $c%" to if (c >= 80) Deck.Text else Deck.Accent
            }
        }
        Text(
            roadTxt,
            color = if (Deck.retro) roadCol else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 10.dp, top = 50.dp, end = 60.dp)
                .clip(RoundedCornerShape(if (Deck.retro) 4.dp else 12.dp))
                .background(Deck.Card.copy(alpha = 0.88f))
                .deckBorder(RoundedCornerShape(4.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
        )

        // Botón de salir
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .size(40.dp)
                .clip(RoundedCornerShape(if (Deck.retro) 6.dp else 20.dp))
                .background(Deck.Card.copy(alpha = 0.92f))
                .deckBorder(RoundedCornerShape(6.dp))
                .clickable(onClick = onExit),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.PowerSettingsNew, contentDescription = "Salir", tint = Deck.Danger, modifier = Modifier.size(24.dp))
        }

        // Chips: grabación, en vivo, clima
        val live by LiveShare.active.collectAsState()
        val weather by Weather.now.collectAsState()
        Column(
            Modifier.align(Alignment.TopEnd).padding(top = 92.dp, end = 10.dp),
            horizontalAlignment = Alignment.End,
        ) {
            val t = trip
            if (recording && t != null) {
                MapChip(String.format(java.util.Locale.US, "● REC %.1f km", t.distanceM / 1000), Deck.Danger)
            }
            if (live) MapChip("📡 EN VIVO", Deck.Danger)
            weather?.let { w ->
                val temp = w.tempC?.let { "${it.roundToInt()}°" } ?: ""
                val (txt, col) = when {
                    w.raining -> "🌧️ $temp lloviendo" to Color(0xFF1565C0)
                    w.rainInMin != null -> "☔ $temp lluvia ~${w.rainInMin} min" to Color(0xFFEF6C00)
                    else -> "☀️ $temp" to Deck.Card
                }
                MapChip(txt.trim(), col)
            }
        }

        // Botones: cerca de mí y viaje en vivo
        Row(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
            MapButton("🔧", "Cerca") { onOpenNearby() }
            Spacer(Modifier.width(8.dp))
            MapButton(if (live) "⏹" else "📡", if (live) "Parar" else "En vivo") {
                if (live) RecordingService.stopShare(ctx) else LiveShare.begin(ctx)
            }
        }

        FloatingActionButton(
            onClick = {
                val m = map ?: return@FloatingActionButton
                following = true
                val target = lastFix?.let { LatLng(it.latitude, it.longitude) } ?: HUEJUTLA
                m.animateCamera(CameraUpdateFactory.newLatLngZoom(target, 16.0), 600)
            },
            containerColor = Deck.Card,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).size(52.dp),
        ) {
            Icon(Icons.Filled.MyLocation, contentDescription = "Centrar en mí")
        }
    }
}

@Composable
private fun MapChip(text: String, bg: Color) {
    Text(
        text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(if (Deck.retro) 4.dp else 12.dp))
            .background(bg.copy(alpha = 0.9f))
            .deckBorder(RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun MapButton(emoji: String, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(if (Deck.retro) 6.dp else 16.dp))
            .background(Deck.Card.copy(alpha = 0.92f))
            .deckBorder(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(emoji, fontSize = 20.sp)
        Text(if (Deck.retro) label.uppercase() else label, color = Deck.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Crea o actualiza una capa de círculos a partir de puntos. */
private fun upsertCircles(style: Style, id: String, points: List<Point>, color: String, radius: Float) {
    val fc = FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(it) })
    val src = style.getSourceAs<GeoJsonSource>(id)
    if (src != null) { src.setGeoJson(fc); return }
    style.addSource(GeoJsonSource(id, fc))
    style.addLayer(
        CircleLayer("$id-layer", id).withProperties(
            PropertyFactory.circleColor(color),
            PropertyFactory.circleRadius(radius),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(1.5f),
        )
    )
}

/**
 * Versión de día: estira mucho el contraste. Fondo casi negro, calles verde brillante
 * y letreros casi blancos (con un toque de amarillo), para que se lea con sol.
 */
private val GREEN_PHOSPHOR_DAY = floatArrayOf(
    0.36f, 0.71f, 0.13f, 0f, -55f,
    0.90f, 1.77f, 0.33f, 0f, -45f,
    0.15f, 0.30f, 0.06f, 0f, -25f,
    0f, 0f, 0f, 1f, 0f,
)

/** Convierte el mapa a tonos de verde según su brillo (calles brillantes, fondo negro). */
private val GREEN_PHOSPHOR = floatArrayOf(
    0.04f, 0.08f, 0.02f, 0f, 0f,
    0.45f, 0.90f, 0.18f, 0f, 8f,
    0.12f, 0.25f, 0.05f, 0f, 0f,
    0f, 0f, 0f, 1f, 0f,
)

private fun findTextureView(v: View): TextureView? {
    if (v is TextureView) return v
    if (v is ViewGroup) for (i in 0 until v.childCount) findTextureView(v.getChildAt(i))?.let { return it }
    return null
}
