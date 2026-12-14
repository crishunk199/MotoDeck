package mx.cristopher.motodeck.roads

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Código puro de Kotlin (sin Android) para poder probarlo en la computadora.
 * Todo se calcula en metros sobre un plano local centrado en la zona (Huejutla).
 */

/** Proyección equirectangular local: suficiente para una zona de ~30 km. */
class LocalProj(val lat0: Double, val lon0: Double) {
    private val kx = cos(Math.toRadians(lat0)) * 111_320.0
    private val ky = 110_540.0
    fun x(lon: Double) = (lon - lon0) * kx
    fun y(lat: Double) = (lat - lat0) * ky
    fun lon(x: Double) = x / kx + lon0
    fun lat(y: Double) = y / ky + lat0
}

/** Calle de OpenStreetMap tal como llega de la descarga. */
class OsmWay(val id: Long, val nodeIds: LongArray, val name: String, val highway: String)

/** Un tramo de calle entre dos esquinas (o extremos). */
class Edge(
    val id: Int,
    val wayId: Long,
    val name: String,
    val highway: String,
    val nodes: IntArray,       // índices de nodos (incluye los de forma)
    val cum: DoubleArray,      // distancia acumulada en cada nodo (m)
) {
    val from get() = nodes.first()
    val to get() = nodes.last()
    val length get() = cum.last()
    /** Nodo por el que sales si vas en el sentido [dir] (+1 = de from a to). */
    fun exitNode(dir: Int) = if (dir > 0) to else from
    fun entryNode(dir: Int) = if (dir > 0) from else to
    /** Metros que faltan para salir del tramo. */
    fun remaining(offset: Double, dir: Int) = if (dir > 0) length - offset else offset
}

class Projection(val dist: Double, val offset: Double, val x: Double, val y: Double)

class RoadGraph(
    val proj: LocalProj,
    val nx: DoubleArray,
    val ny: DoubleArray,
    val edges: List<Edge>,
) {
    /** nodo → tramos que lo tocan */
    val adj: Array<IntArray>
    private val byWay = HashMap<Long, MutableList<Int>>()
    private val grid = HashMap<Long, IntArray>()
    private val cell = 50.0

    init {
        val tmp = Array(nx.size) { ArrayList<Int>(4) }
        val g = HashMap<Long, MutableList<Int>>()
        for (e in edges) {
            tmp[e.from].add(e.id)
            if (e.to != e.from) tmp[e.to].add(e.id)
            byWay.getOrPut(e.wayId) { ArrayList(2) }.add(e.id)
            for (i in 0 until e.nodes.size - 1) {
                val a = e.nodes[i]; val b = e.nodes[i + 1]
                val x0 = floor(minOf(nx[a], nx[b]) / cell).toLong()
                val x1 = floor(maxOf(nx[a], nx[b]) / cell).toLong()
                val y0 = floor(minOf(ny[a], ny[b]) / cell).toLong()
                val y1 = floor(maxOf(ny[a], ny[b]) / cell).toLong()
                for (cx in x0..x1) for (cy in y0..y1) {
                    val l = g.getOrPut(key(cx, cy)) { ArrayList(4) }
                    if (l.isEmpty() || l.last() != e.id) l.add(e.id)
                }
            }
        }
        adj = Array(nx.size) { tmp[it].toIntArray() }
        g.forEach { (k, v) -> grid[k] = v.distinct().toIntArray() }
    }

    private fun key(cx: Long, cy: Long) = (cx shl 32) or (cy and 0xffffffffL)

    /** Tramos con algún pedazo dentro de [r] metros (aproximado por celdas). */
    fun nearEdges(x: Double, y: Double, r: Double): Set<Int> {
        val out = HashSet<Int>()
        val x0 = floor((x - r) / cell).toLong(); val x1 = floor((x + r) / cell).toLong()
        val y0 = floor((y - r) / cell).toLong(); val y1 = floor((y + r) / cell).toLong()
        for (cx in x0..x1) for (cy in y0..y1) grid[key(cx, cy)]?.forEach { out.add(it) }
        return out
    }

    /** Punto más cercano del tramo a (x, y). */
    fun project(e: Edge, x: Double, y: Double): Projection {
        var best = Double.MAX_VALUE
        var bestOff = 0.0; var bx = 0.0; var by = 0.0
        for (i in 0 until e.nodes.size - 1) {
            val ax = nx[e.nodes[i]]; val ay = ny[e.nodes[i]]
            val vx = nx[e.nodes[i + 1]] - ax; val vy = ny[e.nodes[i + 1]] - ay
            val l2 = vx * vx + vy * vy
            val t = if (l2 == 0.0) 0.0 else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0.0, 1.0)
            val qx = ax + t * vx; val qy = ay + t * vy
            val d = hypot(x - qx, y - qy)
            if (d < best) { best = d; bestOff = e.cum[i] + t * sqrt(l2); bx = qx; by = qy }
        }
        return Projection(best, bestOff, bx, by)
    }

    /** Coordenadas (x, y) a cierta distancia del inicio del tramo. */
    fun pointAt(e: Edge, offset: Double): Pair<Double, Double> {
        val o = offset.coerceIn(0.0, e.length)
        for (i in 0 until e.nodes.size - 1) {
            if (o <= e.cum[i + 1] || i == e.nodes.size - 2) {
                val seg = e.cum[i + 1] - e.cum[i]
                val t = if (seg == 0.0) 0.0 else ((o - e.cum[i]) / seg).coerceIn(0.0, 1.0)
                val a = e.nodes[i]; val b = e.nodes[i + 1]
                return Pair(nx[a] + t * (nx[b] - nx[a]), ny[a] + t * (ny[b] - ny[a]))
            }
        }
        return Pair(nx[e.from], ny[e.from])
    }

    /** Rumbo (0 = norte, 90 = este) del tramo en ese punto, en el sentido [dir]. */
    fun bearingAt(e: Edge, offset: Double, dir: Int): Double {
        val o = offset.coerceIn(0.0, e.length)
        var i = 0
        while (i < e.nodes.size - 2 && o > e.cum[i + 1]) i++
        val a = e.nodes[i]; val b = e.nodes[i + 1]
        var deg = Math.toDegrees(atan2(nx[b] - nx[a], ny[b] - ny[a]))
        if (dir < 0) deg += 180.0
        return (deg % 360 + 360) % 360
    }

    fun latLonAt(e: Edge, offset: Double): Pair<Double, Double> {
        val (x, y) = pointAt(e, offset)
        return Pair(proj.lat(y), proj.lon(x))
    }

    /**
     * Distancias por la red desde [start] (ya con [startCost] recorridos), hasta [limit] metros.
     * No respeta sentido único: en moto hay contraflujos y los datos de OSM a veces fallan.
     */
    fun dijkstra(start: Int, startCost: Double, limit: Double): Map<Int, Double> {
        val dist = HashMap<Int, Double>()
        if (startCost > limit) return dist
        val pq = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        dist[start] = startCost
        pq.add(Pair(startCost, start))
        while (pq.isNotEmpty()) {
            val (d, n) = pq.poll()!!
            if (d > (dist[n] ?: Double.MAX_VALUE)) continue
            for (eid in adj[n]) {
                val e = edges[eid]
                val other = if (e.from == n) e.to else e.from
                val nd = d + e.length
                if (nd > limit) continue
                if (nd < (dist[other] ?: Double.MAX_VALUE)) {
                    dist[other] = nd
                    pq.add(Pair(nd, other))
                }
            }
        }
        return dist
    }

    /**
     * Ubica un punto guardado en su tramo. Si se conoce la calle de OSM ([wayId] > 0), busca solo en
     * esa calle; si no, acepta el tramo más cercano solo si no hay otro casi igual de cerca (ambiguo).
     */
    fun resolve(wayId: Long, x: Double, y: Double, maxDist: Double = 15.0): Pair<Edge, Projection>? {
        if (wayId > 0) {
            val ids = byWay[wayId] ?: return null
            return ids.map { edges[it] to project(edges[it], x, y) }
                .minByOrNull { it.second.dist }
                ?.takeIf { it.second.dist <= maxDist * 2 }
        }
        val near = nearEdges(x, y, maxDist).map { edges[it] to project(edges[it], x, y) }
            .filter { it.second.dist <= maxDist }
            .sortedBy { it.second.dist }
        if (near.isEmpty()) return null
        // Ambiguo: otra calle distinta casi igual de cerca
        val other = near.firstOrNull { it.first.wayId != near[0].first.wayId }
        if (other != null && other.second.dist - near[0].second.dist < 6.0) return null
        return near[0]
    }

    companion object {
        /** Arma el grafo partiendo cada calle en las esquinas (nodos compartidos por 2+ calles). */
        fun build(nodes: Map<Long, Pair<Double, Double>>, ways: List<OsmWay>): RoadGraph {
            val usage = HashMap<Long, Int>()
            for (w in ways) for (n in w.nodeIds) usage[n] = (usage[n] ?: 0) + 1
            var latSum = 0.0; var lonSum = 0.0; var cnt = 0
            nodes.values.forEach { latSum += it.first; lonSum += it.second; cnt++ }
            val proj = LocalProj(if (cnt > 0) latSum / cnt else 21.14, if (cnt > 0) lonSum / cnt else -98.42)

            val index = HashMap<Long, Int>()
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            fun idx(id: Long): Int? {
                index[id]?.let { return it }
                val ll = nodes[id] ?: return null
                val i = xs.size
                xs.add(proj.x(ll.second)); ys.add(proj.y(ll.first))
                index[id] = i
                return i
            }

            val edges = ArrayList<Edge>()
            for (w in ways) {
                val ids = w.nodeIds.filter { nodes.containsKey(it) }
                if (ids.size < 2) continue
                var current = ArrayList<Int>()
                for ((k, nid) in ids.withIndex()) {
                    val i = idx(nid) ?: continue
                    if (current.isNotEmpty() && current.last() == i) continue
                    current.add(i)
                    val split = k == ids.size - 1 || (k > 0 && (usage[nid] ?: 0) > 1)
                    if (split && current.size >= 2) {
                        val arr = current.toIntArray()
                        val cum = DoubleArray(arr.size)
                        for (j in 1 until arr.size) {
                            cum[j] = cum[j - 1] + hypot(xs[arr[j]] - xs[arr[j - 1]], ys[arr[j]] - ys[arr[j - 1]])
                        }
                        if (cum.last() > 0.5) edges.add(Edge(edges.size, w.id, w.name, w.highway, arr, cum))
                        current = arrayListOf(i)
                    }
                }
            }
            return RoadGraph(proj, xs.toDoubleArray(), ys.toDoubleArray(), edges)
        }

        fun angleDiff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0
        fun streetDiff(a: Double, b: Double): Double {
            val d = abs(angleDiff(a, b))
            return if (d > 90) 180 - d else d
        }
    }
}
