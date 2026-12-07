package mx.cristopher.motodeck

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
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
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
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
        MapView(ctx).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var lastFix by remember { mutableStateOf<Location?>(null) }
    var gpsEnabled by remember { mutableStateOf(true) }
    val precise = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    LaunchedEffect(Unit) {
        mapView.getMapAsync { m ->
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isCompassEnabled = false
            m.cameraPosition = CameraPosition.Builder().target(HUEJUTLA).zoom(15.0).build()
            map = m
        }
    }

    // Carga el estilo (oscuro o claro)
    LaunchedEffect(map, light) {
        val m = map ?: return@LaunchedEffect
        style = null
        m.setStyle(Style.Builder().fromUri(OfflineMap.styleUrl(light))) { s -> style = s }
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
        lastFix?.let { lc.forceLocationUpdate(it) }
        lc.cameraMode = CameraMode.TRACKING_GPS
        lc.renderMode = RenderMode.GPS
        lc.zoomWhileTracking(16.0)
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
                val lc = map?.locationComponent
                if (lc != null && lc.isLocationComponentActivated) lc.forceLocationUpdate(location)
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

        runCatching {
            (lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER))?.let { lastFix = it }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 0f, listener, Looper.getMainLooper())
            }
        }
        onDispose { lm.removeUpdates(listener) }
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
            fix == null -> "Buscando GPS…" to Deck.Accent
            fix.provider != LocationManager.GPS_PROVIDER -> "Ubicación aproximada, buscando GPS…" to Deck.Accent
            else -> {
                val kmh = if (fix.hasSpeed()) (fix.speed * 3.6f).roundToInt() else 0
                "GPS ±${fix.accuracy.roundToInt()} m · $kmh km/h" to Deck.Play
            }
        }
        Text(
            statusText,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(statusColor.copy(alpha = 0.85f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )

        FloatingActionButton(
            onClick = {
                val m = map ?: return@FloatingActionButton
                val lc = m.locationComponent
                if (lc.isLocationComponentActivated && lc.isLocationComponentEnabled) {
                    lc.cameraMode = CameraMode.TRACKING_GPS
                    lc.zoomWhileTracking(16.0)
                } else {
                    m.cameraPosition = CameraPosition.Builder().target(HUEJUTLA).zoom(15.0).build()
                }
            },
            containerColor = Deck.Card,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).size(52.dp),
        ) {
            Icon(Icons.Filled.MyLocation, contentDescription = "Centrar en mí")
        }
    }
}
