package mx.cristopher.motodeck

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

/**
 * Estilos del mapa (OpenFreeMap: gratis, sin clave) y descarga de la región
 * para que el mapa se vea aunque no haya datos.
 */
object OfflineMap {

    private const val STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
    private const val STYLE_LIGHT = "https://tiles.openfreemap.org/styles/liberty"

    /** false = oscuro (noche), true = claro (mejor con sol). */
    val lightStyle = MutableStateFlow(false)

    fun styleUrl(light: Boolean) = if (light) STYLE_LIGHT else STYLE_DARK

    private data class Area(val name: String, val bounds: LatLngBounds, val zMin: Double, val zMax: Double)

    private val AREAS = listOf(
        // Huasteca: Huejutla, Chiconamel, Jaltocán, San Felipe Orizatlán y alrededores
        Area("Región Huasteca", LatLngBounds.from(21.45, -98.10, 20.90, -98.75), 8.0, 14.0),
        // Huejutla ciudad con todo el detalle de calles
        Area("Huejutla", LatLngBounds.from(21.20, -98.36, 21.08, -98.50), 10.0, 16.0),
    )

    sealed class State {
        data object Idle : State()
        data class Downloading(val area: String, val done: Long, val total: Long) : State()
        data class Finished(val errors: Int) : State()
    }

    val state = MutableStateFlow<State>(State.Idle)

    fun downloadRegion(ctx: Context) {
        if (state.value is State.Downloading) return
        val app = ctx.applicationContext
        MapLibre.getInstance(app)
        // Se bajan los dos estilos (oscuro y claro); las calles se comparten, así que el segundo es rápido
        val jobs = listOf(false, true).flatMap { light -> AREAS.map { light to it } }
        next(app, jobs, 0, 0)
    }

    private fun next(ctx: Context, jobs: List<Pair<Boolean, Area>>, index: Int, errors: Int) {
        if (index >= jobs.size) {
            state.value = State.Finished(errors)
            return
        }
        val (light, area) = jobs[index]
        val label = "${area.name} (${if (light) "claro" else "oscuro"})"
        state.value = State.Downloading(label, 0, 0)

        val definition = OfflineTilePyramidRegionDefinition(
            styleUrl(light), area.bounds, area.zMin, area.zMax,
            ctx.resources.displayMetrics.density,
        )
        OfflineManager.getInstance(ctx).createOfflineRegion(
            definition,
            label.toByteArray(),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    var finished = false
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (finished) return
                            state.value = State.Downloading(
                                label, status.completedResourceCount, status.requiredResourceCount,
                            )
                            if (status.isComplete) {
                                finished = true
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                next(ctx, jobs, index + 1, errors)
                            }
                        }

                        // Errores pasajeros: MapLibre reintenta solo
                        override fun onError(error: OfflineRegionError) {}

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            if (finished) return
                            finished = true
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            next(ctx, jobs, index + 1, errors + 1)
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    next(ctx, jobs, index + 1, errors + 1)
                }
            },
        )
    }
}
