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
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class BumpKind { TOPE, BACHE }

/** Un tope o bache aprendido. */
data class Bump(
    val lat: Double,
    val lon: Double,
    val hits: Int,          // pasadas en las que se sintió el golpe
    val misses: Int,        // pasadas por encima SIN golpe (para corregirse solo)
    val peak: Float,        // golpe más fuerte (m/s²)
    val lastMs: Long,
    val heading: Float,     // dirección de la calle cuando lo pasaste (0–360)
    val kind: BumpKind,
) {
    /** Confirmado: lo sentiste en 2+ pasadas y más veces de las que no. */
    val confirmed get() = hits >= 2 && hits > misses
    val key get() = "${(lat * 1e5).roundToInt()},${(lon * 1e5).roundToInt()}"
}

/**
 * Mapa de topes que aprende solo.
 *
 * DETECCIÓN: la aceleración vertical se filtra (paso bajo ~10 Hz) para quitar la vibración
 * del motor y quedarse con los golpes de la suspensión. Un TOPE tiene firma de DOBLE golpe
 * (llanta delantera y luego trasera, separados 0.12–0.7 s). Un BACHE es un golpe sencillo muy fuerte.
 * El umbral se adapta: tiene que sobresalir 5× de la vibración normal del momento.
 *
 * AVISOS: solo si el tope está sobre tu línea de avance (desviación lateral < 10 m) y lo
 * aprendiste yendo por la misma calle (dirección compatible). Así no confunde calles paralelas.
 *
 * AUTOCORRECCIÓN: si pasas por encima de uno y no hay golpe, suma un "fallo";
 * con 2+ fallos y más fallos que golpes, se borra.
 */
object Bumps {
    val list = MutableStateFlow<List<Bump>>(emptyList())

    private var file: File? = null

    // --- detección
    private var rms2 = 1f
    private var lastPeakNs = 0L
    private var pending = false
    private var firstPeakNs = 0L
    private var firstPeakVal = 0f
    private var lastEventMs = 0L

    // --- velocidad reciente (para saber si frenaste antes, típico de un tope)
    private val speedHist = ArrayDeque<Pair<Long, Float>>()

    // --- avisos y autocorrección
    private val warned = HashMap<String, Long>()
    private val overSince = HashMap<String, Long>() // pasando por encima, esperando golpe

    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "bumps.json")
        file = f
        if (!f.exists()) return
        runCatching {
            val arr = JSONArray(f.readText())
            // Los de la versión anterior no guardaban la dirección: se descartan (estaban mal aprendidos)
            list.value = (0 until arr.length()).mapNotNull {
                val o = arr.getJSONObject(it)
                if (!o.has("heading")) return@mapNotNull null
                Bump(
                    o.getDouble("lat"), o.getDouble("lon"), o.getInt("hits"), o.optInt("misses"),
                    o.getDouble("peak").toFloat(), o.getLong("lastMs"), o.getDouble("heading").toFloat(),
                    runCatching { BumpKind.valueOf(o.getString("kind")) }.getOrDefault(BumpKind.TOPE),
                )
            }
            save()
        }
    }

    private fun alpha(dt: Float, tau: Float) = 1f - exp(-dt / tau)

    /**
     * ~200 veces por segundo: aceleración vertical ya filtrada (m/s², sin gravedad).
     */
    fun onVertical(v: Float, dtS: Float, tsNs: Long) {
        val a = abs(v)
        rms2 += (v * v - rms2) * alpha(dtS, 2f)
        val thr = maxOf(3.5f, 5f * sqrt(rms2))

        // Golpe sencillo que no tuvo segundo golpe: ¿bache?
        if (pending && tsNs - firstPeakNs > 700_000_000L) {
            pending = false
            if (firstPeakVal > thr * 1.6f) event(BumpKind.BACHE, firstPeakVal)
        }

        if (a > thr && tsNs - lastPeakNs > 100_000_000L) {
            val gap = tsNs - firstPeakNs
            if (pending && gap in 120_000_000L..700_000_000L) {
                pending = false
                event(BumpKind.TOPE, maxOf(firstPeakVal, a))
            } else {
                pending = true
                firstPeakNs = tsNs
                firstPeakVal = a
            }
            lastPeakNs = tsNs
        }
    }

    private fun event(kind: BumpKind, peak: Float) {
        val now = System.currentTimeMillis()
        if (now - lastEventMs < 2500) return
        val kmh = LocationHub.speedKmh()
        if (kmh < 5f || kmh > 70f) return
        val loc = LocationHub.location.value ?: return
        if (loc.provider != LocationManager.GPS_PROVIDER || loc.accuracy > 15f) return
        if (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 3_000_000_000L) return
        if (!loc.hasBearing()) return
        // Un tope casi siempre se pasa despacio o frenando; un golpe sencillo a alta velocidad sin frenar
        // suele ser junta de pavimento o vibración: solo se acepta si es muy fuerte
        if (kind == BumpKind.TOPE && kmh > 35f && !sloweddown()) return
        lastEventMs = now
        record(loc.latitude, loc.longitude, loc.bearing, peak, kind, now)
    }

    private fun sloweddown(): Boolean {
        val now = System.currentTimeMillis()
        val recent = speedHist.filter { now - it.first < 6000 }.map { it.second }
        val max = recent.maxOrNull() ?: return false
        return max - LocationHub.speedKmh() >= 5f
    }

    /** Diferencia de dirección de calle (sirve en ambos sentidos): 0–90°. */
    private fun streetDiff(a: Float, b: Float): Float {
        val d = abs(Geo.angleDiff(a, b))
        return if (d > 90f) 180f - d else d
    }

    private fun record(lat: Double, lon: Double, heading: Float, peak: Float, kind: BumpKind, now: Long) {
        val current = list.value.toMutableList()
        val idx = current.indexOfFirst {
            Geo.distance(it.lat, it.lon, lat, lon) < 15f && streetDiff(it.heading, heading) < 35f
        }
        if (idx >= 0) {
            val b = current[idx]
            overSince.remove(b.key)
            if (now - b.lastMs < 30_000) return // misma pasada
            val n = b.hits
            current[idx] = b.copy(
                lat = (b.lat * n + lat) / (n + 1),
                lon = (b.lon * n + lon) / (n + 1),
                hits = n + 1,
                peak = maxOf(b.peak, peak),
                lastMs = now,
                kind = if (kind == BumpKind.TOPE) BumpKind.TOPE else b.kind,
            )
        } else {
            current.add(Bump(lat, lon, 1, 0, peak, now, heading, kind))
        }
        list.value = current
        save()
    }

    /** Cada posición (1 por segundo): avisos y autocorrección. */
    fun onLocation(ctx: Context, loc: Location) {
        if (loc.provider != LocationManager.GPS_PROVIDER) return
        val now = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        speedHist.addLast(now to kmh)
        while (speedHist.isNotEmpty() && now - speedHist.first().first > 10_000) speedHist.removeFirst()
        if (!loc.hasBearing()) return

        checkMisses(loc, kmh, now)

        if (!Prefs.bumpAlerts(ctx) || kmh < 12f) return
        val lookAhead = maxOf(70f, kmh / 3.6f * 7f) // ~7 s antes

        val ahead = list.value.asSequence()
            .filter { it.confirmed && streetDiff(it.heading, loc.bearing) < 35f }
            .mapNotNull { b ->
                val d = Geo.distance(loc.latitude, loc.longitude, b.lat, b.lon)
                if (d !in 25f..lookAhead) return@mapNotNull null
                val ad = Geo.angleDiff(Geo.bearing(loc.latitude, loc.longitude, b.lat, b.lon), loc.bearing)
                if (abs(ad) > 20f) return@mapNotNull null
                // Desviación lateral respecto a tu línea de avance: si es mayor que una calle, es otra calle
                val lateral = abs(d * sin(Math.toRadians(ad.toDouble()))).toFloat()
                if (lateral > 10f) return@mapNotNull null
                b to d
            }
            .minByOrNull { it.second } ?: return

        val (bump, dist) = ahead
        if (now - (warned[bump.key] ?: 0L) < 90_000) return
        warned[bump.key] = now
        val what = if (bump.kind == BumpKind.BACHE) "Bache" else "Tope"
        Speaker.alert(ctx, "$what a ${Geo.spokenDistance(dist)}")
    }

    /** Si pasaste por encima de uno confirmado y no hubo golpe en 4 s, cuenta un fallo. */
    private fun checkMisses(loc: Location, kmh: Float, now: Long) {
        if (kmh > 12f) {
            list.value.forEach { b ->
                if (b.key in overSince) return@forEach
                // El GPS va ~1 s atrasado: si el golpe ya se sintió hace poco, no es fallo
                if (now - b.lastMs < 8000) return@forEach
                if (Geo.distance(loc.latitude, loc.longitude, b.lat, b.lon) < 12f &&
                    streetDiff(b.heading, loc.bearing) < 35f
                ) overSince[b.key] = now
            }
        }
        val expired = overSince.filterValues { now - it > 4000 }.keys
        if (expired.isEmpty()) return
        var changed = false
        val updated = list.value.mapNotNull { b ->
            if (b.key !in expired) return@mapNotNull b
            changed = true
            val m = b.copy(misses = b.misses + 1)
            // 2+ fallos y más fallos que golpes: no era tope
            if (m.misses >= 2 && m.misses >= m.hits) null else m
        }
        expired.forEach { overSince.remove(it) }
        if (changed) { list.value = updated; save() }
    }

    fun clear() {
        list.value = emptyList()
        overSince.clear()
        save()
    }

    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        list.value.forEach {
            arr.put(JSONObject().apply {
                put("lat", it.lat); put("lon", it.lon); put("hits", it.hits); put("misses", it.misses)
                put("peak", it.peak.toDouble()); put("lastMs", it.lastMs)
                put("heading", it.heading.toDouble()); put("kind", it.kind.name)
            })
        }
        runCatching { f.writeText(arr.toString()) }
    }
}
