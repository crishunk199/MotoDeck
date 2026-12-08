package mx.cristopher.motodeck

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Un tope o bache detectado. */
data class Bump(
    val lat: Double,
    val lon: Double,
    val hits: Int,
    val peak: Float,     // golpe más fuerte medido (m/s²)
    val lastMs: Long,
) {
    /** Confirmado si lo pasaste 2+ veces o si el golpe fue muy fuerte. */
    val confirmed get() = hits >= 2 || peak > 14f
}

/**
 * Mapa de topes y baches que aprende solo:
 *  1. Detecta golpes verticales fuertes con el acelerómetro (comparados con la vibración normal de la moto).
 *  2. Los guarda con su ubicación; si pasas otra vez por el mismo punto, suma confirmaciones.
 *  3. Cuando vas hacia uno confirmado, avisa por voz.
 */
object Bumps {
    val list = MutableStateFlow<List<Bump>>(emptyList())

    private var file: File? = null
    private var lastDetectMs = 0L
    private val warned = HashMap<String, Long>()

    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "bumps.json")
        file = f
        if (f.exists()) runCatching {
            val arr = JSONArray(f.readText())
            list.value = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Bump(o.getDouble("lat"), o.getDouble("lon"), o.getInt("hits"),
                    o.getDouble("peak").toFloat(), o.getLong("lastMs"))
            }
        }
    }

    /**
     * Llamado ~200 veces por segundo con la desviación de la aceleración respecto a la gravedad.
     * [vibRms] es la vibración "normal" del momento: el golpe tiene que sobresalir mucho de ella.
     */
    fun onAccel(deviation: Float, vibRms: Float) {
        val now = System.currentTimeMillis()
        if (now - lastDetectMs < 2500) return
        val threshold = maxOf(6.5f, vibRms * 4.5f)
        if (abs(deviation) < threshold) return
        if (LocationHub.speedKmh() < 8f) return
        val loc = LocationHub.location.value ?: return
        if (loc.provider != LocationManager.GPS_PROVIDER || loc.accuracy > 20f) return
        if (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 3_000_000_000L) return
        lastDetectMs = now
        record(loc.latitude, loc.longitude, abs(deviation), now)
    }

    private fun record(lat: Double, lon: Double, peak: Float, now: Long) {
        val current = list.value.toMutableList()
        val idx = current.indexOfFirst { Geo.distance(it.lat, it.lon, lat, lon) < 20f }
        if (idx >= 0) {
            val b = current[idx]
            // Promedia la posición para que se vaya afinando con cada pasada
            val n = b.hits
            current[idx] = b.copy(
                lat = (b.lat * n + lat) / (n + 1),
                lon = (b.lon * n + lon) / (n + 1),
                hits = n + 1,
                peak = maxOf(b.peak, peak),
                lastMs = now,
            )
        } else {
            current.add(Bump(lat, lon, 1, peak, now))
        }
        list.value = current
        save()
    }

    /** Revisa si vas hacia un tope confirmado y avisa. */
    fun onLocation(ctx: Context, loc: Location) {
        if (!Prefs.bumpAlerts(ctx)) return
        if (loc.provider != LocationManager.GPS_PROVIDER || !loc.hasBearing()) return
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        if (kmh < 12f) return
        val now = System.currentTimeMillis()
        // Distancia de aviso: unos 7 s antes, mínimo 70 m
        val lookAhead = maxOf(70f, kmh / 3.6f * 7f)

        val ahead = list.value.asSequence()
            .filter { it.confirmed }
            .map { it to Geo.distance(loc.latitude, loc.longitude, it.lat, it.lon) }
            .filter { (_, d) -> d in 25f..lookAhead }
            .filter { (b, _) ->
                val brg = Geo.bearing(loc.latitude, loc.longitude, b.lat, b.lon)
                abs(Geo.angleDiff(brg, loc.bearing)) < 25f
            }
            .minByOrNull { it.second } ?: return

        val (bump, dist) = ahead
        val key = "${(bump.lat * 1e4).roundToInt()},${(bump.lon * 1e4).roundToInt()}"
        if (now - (warned[key] ?: 0L) < 90_000) return
        warned[key] = now
        Speaker.alert(ctx, "Tope a ${Geo.spokenDistance(dist)}")
    }

    fun clear() {
        list.value = emptyList()
        save()
    }

    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        list.value.forEach {
            arr.put(JSONObject().apply {
                put("lat", it.lat); put("lon", it.lon); put("hits", it.hits)
                put("peak", it.peak.toDouble()); put("lastMs", it.lastMs)
            })
        }
        runCatching { f.writeText(arr.toString()) }
    }
}
