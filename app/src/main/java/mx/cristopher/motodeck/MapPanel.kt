package mx.cristopher.motodeck

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File

/** Centro de Huejutla de Reyes, por si todavía no hay señal de GPS. */
private val HUEJUTLA = GeoPoint(21.1406, -98.4194)

/**
 * Mapa de OpenStreetMap con tu ubicación. Te sigue mientras avanzas;
 * si lo mueves con el dedo, el botón de la mira lo vuelve a centrar en ti.
 */
@Composable
fun MapPanel(hasLocationPermission: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasPermission by rememberUpdatedState(hasLocationPermission)

    val mapView = remember {
        Configuration.getInstance().apply {
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.filesDir, "osmdroid")
            osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
        }
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            // Mapa oscuro para que combine y no deslumbre de noche
            overlayManager.tilesOverlay.setColorFilter(darkMapFilter())
            controller.setZoom(17.0)
            controller.setCenter(HUEJUTLA)
        }
    }
    val myLocation = remember {
        MyLocationNewOverlay(GpsMyLocationProvider(ctx), mapView).apply {
            isDrawAccuracyEnabled = true
        }
    }

    // Cuando hay permiso, prende el GPS y sigue tu punto
    LaunchedEffect(hasLocationPermission) {
        if (hasLocationPermission) {
            if (!mapView.overlays.contains(myLocation)) mapView.overlays.add(myLocation)
            myLocation.enableMyLocation()
            myLocation.enableFollowLocation()
            myLocation.runOnFirstFix {
                mapView.post { myLocation.myLocation?.let { mapView.controller.animateTo(it) } }
            }
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    mapView.onResume()
                    if (hasPermission) myLocation.enableMyLocation()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    mapView.onPause()
                    myLocation.disableMyLocation()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            myLocation.disableMyLocation()
            mapView.onDetach()
        }
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        FloatingActionButton(
            onClick = {
                myLocation.enableFollowLocation()
                val p = myLocation.myLocation ?: HUEJUTLA
                mapView.controller.animateTo(p, 17.0, 600L)
            },
            containerColor = Deck.Card,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).size(52.dp),
        ) {
            Icon(Icons.Filled.MyLocation, contentDescription = "Centrar en mí")
        }
    }
}

/** Invierte los colores del mapa y les baja un poco el brillo: modo noche. */
private fun darkMapFilter(): ColorMatrixColorFilter {
    val invert = ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        )
    )
    val dim = ColorMatrix().apply { setScale(0.85f, 0.85f, 0.9f, 1f) }
    invert.postConcat(dim)
    return ColorMatrixColorFilter(invert)
}
