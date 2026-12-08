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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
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
fun MapPanel(hasLocationPermission: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val light by OfflineMap.lightStyle.collectAsState()

    val mapView = remember {
        MapLibre.getInstance(ctx.applicationContext)
        val options = MapLibreMapOptions.createFromAttributes(ctx).textureMode(true)
        MapView(ctx, options).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var lastFix by remember { mutableStateOf<Location?>(null) }
    var gpsEnabled by remember { mutableStateOf(true) }
    var following by remember { mutableStateOf(true) }
    var lastGestureMs by remember { mutableLongStateOf(0L) }
    var updates by remember { mutableIntStateOf(0) }
    var satsUsed by remember { mutableIntStateOf(0) }
    var satsSeen by remember { mutableIntStateOf(0) }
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
    LaunchedEffect(map, light, retro) {
        val m = map ?: return@LaunchedEffect
        style = null
        m.setStyle(Style.Builder().fromUri(OfflineMap.styleUrl(light && !retro))) { s -> style = s }
    }

    // Mapa en verde fósforo (modo retro): filtro sobre la superficie donde se dibuja
    LaunchedEffect(map, retro) {
        if (map == null) return@LaunchedEffect
        val texture = findTextureView(mapView) ?: return@LaunchedEffect
        if (retro) {
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(GREEN_PHOSPHOR) }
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

    // ---- GPS directo del teléfono, cada segundo ----
    DisposableEffect(hasLocationPermission) {
        if (!hasLocationPermission) return@DisposableEffect onDispose {}
        val lm = ctx.getSystemService(LocationManager::class.java)
        gpsEnabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        var lastGpsTime = 0L

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val isGps = location.provider == LocationManager.GPS_PROVIDER
                if (isGps) lastGpsTime = SystemClock.elapsedRealtime()
                // Si hay GPS reciente, ignoramos la ubicación aproximada de la red
                else if (SystemClock.elapsedRealtime() - lastGpsTime < 10_000) return
                lastFix = location
                updates++
                val m = map ?: return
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
            override fun onProviderEnabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) gpsEnabled = true
            }
            override fun onProviderDisabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) gpsEnabled = false
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        val gnss = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                satsSeen = status.satelliteCount
                satsUsed = (0 until status.satelliteCount).count { status.usedInFix(it) }
            }
        }
        val main = Handler(Looper.getMainLooper())

        runCatching {
            (lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER))?.let { lastFix = it }
        }
        runCatching {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
        }
        runCatching {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 0f, listener, Looper.getMainLooper())
            }
        }
        runCatching { lm.registerGnssStatusCallback(gnss, main) }

        onDispose {
            lm.removeUpdates(listener)
            runCatching { lm.unregisterGnssStatusCallback(gnss) }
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
