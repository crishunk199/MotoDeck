package mx.cristopher.motodeck

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import mx.cristopher.motodeck.roads.EdgeHazard
import mx.cristopher.motodeck.roads.HazardLogic
import mx.cristopher.motodeck.roads.Match
import mx.cristopher.motodeck.roads.RoadGraph
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

enum class BumpKind { TOPE, BACHE }

/**
 * Un tope o bache. Se guarda amarrado a su CALLE de OpenStreetMap ([wayId]) y su posición
 * a lo largo de ella; lat/lon se guarda como respaldo. [edge] se calcula al cargar el mapa
 * de calles (los números de tramo pueden cambiar si se vuelven a descargar).
 */
data class Bump(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val wayId: Long,          // 0 = todavía sin calle asignada
    val edge: Int,            // -1 = sin tramo
    val offset: Double,       // metros desde el inicio del tramo
    val hits: Int,
    val misses: Int,
    val consecMisses: Int,
    val peak: Float,
    val lastMs: Long,
    val kind: BumpKind,
    val source: String,       // "sensor" o "osm"
) {
    val assigned get() = edge >= 0
    /** Avisa solo si está en una calle concreta y está confirmado. */
    val confirmed get() = assigned && (source == "osm" || (hits >= 2 && hits > misses))
}

/**
 * Topes que aprende solo, ahora con map matching:
 *
 *  1. DETECCIÓN: doble golpe en la aceleración vertical filtrada (igual que antes).
 *  2. ASIGNACIÓN: el golpe se amarra al tramo de calle donde el map matching dice que vas,
 *     solo si está seguro (≥ 75%). Si no, queda "sin calle" y nunca avisa.
 *  3. AVISO: solo topes de tu tramo, más adelante en tu sentido, o del tramo que sigue cuando
 *     la calle continúa sin ambigüedad. La distancia es por la calle, no en línea recta.
 *  4. VERIFICACIÓN: cada vez que pasas por encima (map matching seguro, a más de 10 km/h)
 *     cuenta golpe o fallo. Tope confirmado con 2 golpes; se retira con 3 fallos seguidos.
 */
object Bumps {
    val list = MutableStateFlow<List<Bump>>(emptyList())

    private var file: File? = null
    private var nextId = 1L

    private val main = Handler(Looper.getMainLooper())

    // detección (corre en el hilo de sensores)
    private var rms2 = 1f
    private var lastPeakNs = 0L
    private var pending = false
    private var firstPeakNs = 0L
    private var firstPeakVal = 0f
    private var lastEventMs = 0L
    private val speedHist = ArrayDeque<Pair<Long, Float>>()

    // avisos y verificación
    private val warned = HashMap<Long, Long>()
    private val crossing = HashMap<Long, Long>() // id → cuándo pasaste por encima (esperando golpe)

    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "bumps.json")
        file = f
        if (f.exists()) runCatching {
            val arr = JSONArray(f.readText())
            // Los de versiones anteriores (sin calle) se descartan: eran los que confundían calles
            list.value = (0 until arr.length()).mapNotNull { k ->
                val o = arr.getJSONObject(k)
                if (!o.has("wayId")) return@mapNotNull null
                Bump(
                    id = o.optLong("id", 1000L + k),
                    lat = o.getDouble("lat"), lon = o.getDouble("lon"),
                    wayId = o.optLong("wayId", 0L), edge = -1, offset = o.optDouble("offset", 0.0),
                    hits = o.optInt("hits", 1), misses = o.optInt("misses", 0),
                    consecMisses = o.optInt("consecMisses", 0),
                    peak = o.optDouble("peak", 0.0).toFloat(), lastMs = o.optLong("lastMs", 0L),
                    kind = runCatching { BumpKind.valueOf(o.getString("kind")) }.getOrDefault(BumpKind.TOPE),
                    source = o.optString("source", "sensor"),
                )
            }
            nextId = (list.value.maxOfOrNull { it.id } ?: 0L) + 1
        }
        Roads.graph?.let { onGraphReady(it, Roads.calming) }
    }

    /**
     * Al cargar o descargar las calles: ubica cada tope en su tramo y agrega los topes que ya
     * están marcados en OpenStreetMap. Los que quedan ambiguos (entre dos calles) se quedan
     * "sin calle" y no avisan hasta que los vuelvas a sentir con el map matching.
     */
    fun onGraphReady(g: RoadGraph, calming: List<OsmCalming>) {
        if (file == null) return
        val out = ArrayList<Bump>()
        for (b in list.value) {
            val r = g.resolve(b.wayId, g.proj.x(b.lon), g.proj.y(b.lat))
            out.add(
                if (r == null) b.copy(edge = -1)
                else b.copy(edge = r.first.id, wayId = r.first.wayId, offset = r.second.offset)
            )
        }
        for (c in calming) {
            val r = g.resolve(c.wayId, g.proj.x(c.lon), g.proj.y(c.lat)) ?: continue
            val dup = out.any { it.edge == r.first.id && abs(it.offset - r.second.offset) < 10.0 }
            if (dup) continue
            out.add(
                Bump(nextId++, c.lat, c.lon, r.first.wayId, r.first.id, r.second.offset,
                    hits = 0, misses = 0, consecMisses = 0, peak = 0f, lastMs = 0L,
                    kind = BumpKind.TOPE, source = "osm")
            )
        }
        list.value = out
        save()
    }

    private fun alpha(dt: Float, tau: Float) = 1f - exp(-dt / tau)

    /**
     * ~200 veces por segundo, desde el hilo de sensores: aceleración vertical filtrada
     * (m/s², sin gravedad). Solo detecta; el golpe se registra en el hilo principal.
     */
    fun onVertical(v: Float, dtS: Float, tsNs: Long) {
        val a = abs(v)
        rms2 += (v * v - rms2) * alpha(dtS, 2f)
        val thr = maxOf(3.5f, 5f * sqrt(rms2))

        if (pending && tsNs - firstPeakNs > 700_000_000L) {
            pending = false
            if (firstPeakVal > thr * 1.6f) postEvent(BumpKind.BACHE, firstPeakVal)
        }
        if (a > thr && tsNs - lastPeakNs > 100_000_000L) {
            val gap = tsNs - firstPeakNs
            if (pending && gap in 120_000_000L..700_000_000L) {
                pending = false
                postEvent(BumpKind.TOPE, maxOf(firstPeakVal, a))
            } else {
                pending = true
                firstPeakNs = tsNs
                firstPeakVal = a
            }
            lastPeakNs = tsNs
        }
    }

    private fun postEvent(kind: BumpKind, peak: Float) {
        main.post { event(kind, peak) }
    }

    private fun event(kind: BumpKind, peak: Float) {
        val now = System.currentTimeMillis()
        if (now - lastEventMs < 2500) return
        val kmh = LocationHub.speedKmh()
        if (kmh < 5f || kmh > 70f) return
        val loc = LocationHub.location.value ?: return
        if (loc.provider != LocationManager.GPS_PROVIDER || loc.accuracy > 20f) return
        if (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 3_000_000_000L) return
        if (kind == BumpKind.TOPE && kmh > 35f && !slowedDown()) return
        lastEventMs = now
        record(loc, kind, peak, now, newHits = 1)
    }

    /**
     * Desde el asistente de voz ("tope aquí"): lo marcas tú, así que cuenta como confirmado
     * desde la primera vez. Si al pasar varias veces no hay golpe, se retira solo como los demás.
     * Devuelve null si se guardó, o la razón por la que no.
     */
    fun markHere(kind: BumpKind = BumpKind.TOPE): String? {
        val loc = LocationHub.location.value ?: return "No tengo tu ubicación todavía"
        if (loc.provider != LocationManager.GPS_PROVIDER || loc.accuracy > 30f) return "La señal de GPS está muy débil"
        if (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 10_000_000_000L) return "No tengo señal de GPS"
        val now = System.currentTimeMillis()
        lastEventMs = now // que el golpe de ese mismo tope no se cuente doble
        record(loc, kind, 0f, now, newHits = 2)
        return null
    }

    private fun record(loc: Location, kind: BumpKind, peak: Float, now: Long, newHits: Int) {
        val g = Roads.graph
        val st = Roads.state.value
        val m = st?.match
        if (g != null && m != null && !st.offNetwork && m.confidence >= 0.75) {
            // Amarrado al tramo donde vas
            val e = g.edges[m.edge]
            val p = g.project(e, g.proj.x(loc.longitude), g.proj.y(loc.latitude))
            recordOnEdge(g, e.id, e.wayId, p.offset, peak, kind, now, newHits)
        } else {
            recordLoose(loc.latitude, loc.longitude, peak, kind, now, newHits)
        }
    }

    private fun slowedDown(): Boolean {
        val now = System.currentTimeMillis()
        val max = speedHist.filter { now - it.first < 6000 }.maxOfOrNull { it.second } ?: return false
        return max - LocationHub.speedKmh() >= 5f
    }

    private fun recordOnEdge(
        g: RoadGraph, edge: Int, wayId: Long, offset: Double, peak: Float, kind: BumpKind, now: Long, newHits: Int,
    ) {
        val cur = list.value.toMutableList()
        val idx = cur.indexOfFirst { it.edge == edge && abs(it.offset - offset) < 12.0 }
        if (idx >= 0) {
            val b = cur[idx]
            crossing.remove(b.id)
            if (now - b.lastMs < 30_000) return // misma pasada
            val n = maxOf(b.hits, 1)
            val newOff = (b.offset * n + offset) / (n + 1)
            val (lat, lon) = g.latLonAt(g.edges[edge], newOff)
            cur[idx] = b.copy(
                lat = lat, lon = lon, offset = newOff, hits = b.hits + 1, consecMisses = 0,
                peak = maxOf(b.peak, peak), lastMs = now,
                kind = if (kind == BumpKind.TOPE) BumpKind.TOPE else b.kind,
            )
        } else {
            val (lat, lon) = g.latLonAt(g.edges[edge], offset)
            cur.add(Bump(nextId++, lat, lon, wayId, edge, offset, newHits, 0, 0, peak, now, kind, "sensor"))
        }
        list.value = cur
        save()
    }

    /** Sin map matching seguro: se guarda suelto (gris en el mapa) y nunca avisa. */
    private fun recordLoose(lat: Double, lon: Double, peak: Float, kind: BumpKind, now: Long, newHits: Int) {
        val cur = list.value.toMutableList()
        val idx = cur.indexOfFirst { !it.assigned && Geo.distance(it.lat, it.lon, lat, lon) < 12f }
        if (idx >= 0) {
            val b = cur[idx]
            if (now - b.lastMs < 30_000) return
            cur[idx] = b.copy(hits = b.hits + 1, peak = maxOf(b.peak, peak), lastMs = now)
        } else {
            cur.add(Bump(nextId++, lat, lon, 0L, -1, 0.0, newHits, 0, 0, peak, now, kind, "sensor"))
        }
        list.value = cur
        save()
    }

    /** Cada lectura de GPS (después de actualizar el map matching): avisos y verificación. */
    fun onLocation(ctx: Context, loc: Location) {
        if (loc.provider != LocationManager.GPS_PROVIDER) return
        val now = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        speedHist.addLast(now to kmh)
        while (speedHist.isNotEmpty() && now - speedHist.first().first > 10_000) speedHist.removeFirst()

        val g = Roads.graph ?: return
        val st = Roads.state.value ?: return
        val m = st.match ?: return
        if (st.offNetwork || m.confidence < 0.8) return

        verify(st.prev, m, kmh, now)

        if (!Prefs.bumpAlerts(ctx) || kmh < 12f) return
        val lookahead = maxOf(70.0, kmh / 3.6 * 7.0) // ~7 s antes
        val hazards = list.value.filter { it.confirmed }.map { EdgeHazard(it.id, it.edge, it.offset) }
        val (h, dist) = HazardLogic.ahead(g, m, hazards, lookahead).firstOrNull() ?: return
        if (now - (warned[h.id] ?: 0L) < 90_000) return
        warned[h.id] = now
        val b = list.value.firstOrNull { it.id == h.id } ?: return
        Speaker.alert(ctx, "${if (b.kind == BumpKind.BACHE) "Bache" else "Tope"} a ${Geo.spokenDistance(dist.toFloat())}")
    }

    /** ¿Pasaste por encima de un tope de tu tramo? Si en 4 s no hubo golpe, es un fallo. */
    private fun verify(prev: Match?, m: Match, kmh: Float, now: Long) {
        if (prev != null && prev.confidence >= 0.8 && kmh > 10f) {
            list.value.forEach { b ->
                if (!b.assigned || b.id in crossing) return@forEach
                if (now - b.lastMs < 8000) return@forEach // ya se sintió el golpe (el GPS va ~1 s atrasado)
                if (HazardLogic.crossed(prev, m, b.edge, b.offset)) crossing[b.id] = now
            }
        }
        val expired = crossing.filterValues { now - it > 4000 }.keys
        if (expired.isEmpty()) return
        val updated = list.value.mapNotNull { b ->
            if (b.id !in expired) return@mapNotNull b
            val nb = b.copy(misses = b.misses + 1, consecMisses = b.consecMisses + 1)
            val retire = if (nb.source == "osm") nb.consecMisses >= 4
            else nb.consecMisses >= 3 || (nb.misses >= 2 && nb.misses >= nb.hits + 1)
            if (retire) null else nb
        }
        expired.forEach { crossing.remove(it) }
        list.value = updated
        save()
    }

    fun clear() {
        list.value = emptyList()
        crossing.clear()
        save()
        Roads.graph?.let { onGraphReady(it, Roads.calming) } // vuelve a poner los de OSM
    }

    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        list.value.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("lat", it.lat); put("lon", it.lon); put("wayId", it.wayId)
                put("offset", it.offset); put("hits", it.hits); put("misses", it.misses)
                put("consecMisses", it.consecMisses); put("peak", it.peak.toDouble())
                put("lastMs", it.lastMs); put("kind", it.kind.name); put("source", it.source)
            })
        }
        runCatching { f.writeText(arr.toString()) }
    }
}
