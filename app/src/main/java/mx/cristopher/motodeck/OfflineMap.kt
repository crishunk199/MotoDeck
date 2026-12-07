package mx.cristopher.motodeck

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import java.io.File

/**
 * Configuración del mapa y descarga para usarlo sin datos.
 *
 * Los servidores principales de OpenStreetMap no permiten descargas masivas,
 * así que usamos los mapas de CARTO (mismos datos de OpenStreetMap, estilo oscuro).
 */
object OfflineMap {

    val TILE_SOURCE = XYTileSource(
        "CartoDark", 0, 19, 256, ".png",
        arrayOf(
            "https://a.basemaps.cartocdn.com/dark_all/",
            "https://b.basemaps.cartocdn.com/dark_all/",
            "https://c.basemaps.cartocdn.com/dark_all/",
            "https://d.basemaps.cartocdn.com/dark_all/",
        ),
        "© OpenStreetMap · © CARTO",
    )

    /** Zonas a descargar: la región a poco detalle y la ciudad a mucho detalle. */
    private data class Area(val name: String, val box: BoundingBox, val zMin: Int, val zMax: Int)

    private val AREAS = listOf(
        // Huasteca: Huejutla, Chiconamel, Jaltocán, San Felipe Orizatlán y alrededores
        Area("Región Huasteca", BoundingBox(21.45, -98.10, 20.90, -98.75), 8, 15),
        // Huejutla ciudad con detalle de calles
        Area("Huejutla", BoundingBox(21.20, -98.36, 21.08, -98.50), 10, 17),
    )

    sealed class State {
        data object Idle : State()
        data class Downloading(val area: String, val done: Int, val total: Int) : State()
        data class Finished(val errors: Int) : State()
    }

    val state = MutableStateFlow<State>(State.Idle)

    private var configured = false

    /** Hay que llamarlo antes de crear cualquier mapa. */
    fun configure(ctx: Context) {
        if (configured) return
        configured = true
        Configuration.getInstance().apply {
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.filesDir, "osmdroid")
            osmdroidTileCache = File(ctx.filesDir, "osmdroid/tiles")
            // Guardar hasta 1 GB y no tirar los mapas descargados aunque "caduquen"
            tileFileSystemCacheMaxBytes = 1024L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 900L * 1024 * 1024
            expirationOverrideDuration = 1000L * 60 * 60 * 24 * 365
        }
    }

    fun isDownloading() = state.value is State.Downloading

    fun downloadRegion(ctx: Context) {
        if (isDownloading()) return
        configure(ctx)
        downloadArea(ctx.applicationContext, 0, 0)
    }

    private fun downloadArea(ctx: Context, index: Int, errorsSoFar: Int) {
        if (index >= AREAS.size) {
            state.value = State.Finished(errorsSoFar)
            return
        }
        val area = AREAS[index]
        val manager = CacheManager(TILE_SOURCE, SqlTileWriter(), area.zMin, area.zMax)
        var total = 0
        state.value = State.Downloading(area.name, 0, 0)

        manager.downloadAreaAsyncNoUI(ctx, area.box, area.zMin, area.zMax,
            object : CacheManager.CacheManagerCallback {
                override fun onTaskComplete() = downloadArea(ctx, index + 1, errorsSoFar)
                override fun onTaskFailed(errors: Int) = downloadArea(ctx, index + 1, errorsSoFar + errors)
                override fun updateProgress(progress: Int, currentZoomLevel: Int, zoomMin: Int, zoomMax: Int) {
                    state.value = State.Downloading(area.name, progress, total)
                }
                override fun downloadStarted() {}
                override fun setPossibleTilesInArea(total2: Int) {
                    total = total2
                    state.value = State.Downloading(area.name, 0, total)
                }
            })
    }
}
