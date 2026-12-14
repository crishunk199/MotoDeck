package mx.cristopher.motodeck.roads

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/** Una lectura de GPS ya en metros locales. */
data class Fix(
    val x: Double,
    val y: Double,
    val accuracy: Double,
    val bearing: Double?,   // null si vas muy lento (el rumbo del GPS es ruido)
    val speed: Double,      // m/s
    val timeMs: Long,
)

/** Dónde estás: tramo, metros desde su inicio, sentido y qué tan seguro está. */
data class Match(
    val edge: Int,
    val offset: Double,
    val dir: Int,
    val confidence: Double,
    val dist: Double,
)

/**
 * Map matching en tiempo real con un modelo oculto de Markov (HMM), como Newson & Krumm (2009)
 * en su variante "online" (filtro), igual que barefoot de BMW:
 *
 *  - Estados: candidatos (tramo, posición, sentido) cerca de cada lectura de GPS.
 *  - Emisión: qué tan lejos está el GPS del candidato, comparado con la precisión que reporta
 *    el GPS (gaussiana con σ = accuracy), más qué tan parecido es el rumbo.
 *  - Transición: la distancia por la red entre candidatos consecutivos debe parecerse a la
 *    distancia en línea recta. Saltar a la calle paralela exige rodear la manzana (100–200 m)
 *    cuando el GPS solo avanzó 8–10 m: esa transición es casi imposible. Eso es lo que
 *    elimina la confusión con la calle de al lado.
 *
 * Costo por lectura: a lo más 8 búsquedas de caminos cortos acotadas: milisegundos.
 */
class MapMatcher(
    private val g: RoadGraph,
    private val beta: Double = 5.0,
    private val maxCands: Int = 8,
) {
    private class Cand(val edge: Int, val offset: Double, val dir: Int, val dist: Double, val emission: Double)

    var match: Match? = null
        private set
    /** Fuera de las calles mapeadas (o muy lejos de ellas). */
    var offNetwork = false
        private set

    /** Lo que diría el HMM en este segundo, sin el filtro de estabilidad. */
    var raw: Match? = null
        private set
    private var pendingEdge = -1

    private var prev: List<Pair<Cand, Double>> = emptyList()
    private var prevFix: Fix? = null
    private var emptyCount = 0

    fun reset() {
        prev = emptyList(); prevFix = null; match = null; raw = null; emptyCount = 0; offNetwork = false; pendingEdge = -1
    }

    fun update(f: Fix): Match? {
        val sigma = max(f.accuracy, 4.0)
        val radius = (3 * sigma).coerceIn(15.0, 45.0)
        val cands = candidates(f, sigma, radius)

        if (cands.isEmpty()) {
            emptyCount++
            if (emptyCount >= 3) { offNetwork = true; match = null; raw = null; prev = emptyList() }
            prevFix = f
            return match
        }
        emptyCount = 0
        offNetwork = false

        val pf = prevFix
        val gap = if (pf == null) Double.MAX_VALUE else (f.timeMs - pf.timeMs) / 1000.0
        var scores = DoubleArray(cands.size) { cands[it].emission }

        if (prev.isNotEmpty() && pf != null && gap in 0.0..15.0) {
            val straight = hypot(f.x - pf.x, f.y - pf.y)
            val limit = straight + 60.0 + gap * 5.0
            val trans = DoubleArray(cands.size) { Double.NEGATIVE_INFINITY }
            for ((p, ps) in prev) {
                val pe = g.edges[p.edge]
                val net = g.dijkstra(pe.exitNode(p.dir), pe.remaining(p.offset, p.dir), limit)
                for ((i, c) in cands.withIndex()) {
                    val route = routeDistance(p, c, net) ?: continue
                    val t = ps - abs(route - straight) / beta
                    if (t > trans[i]) trans[i] = t
                }
            }
            if (trans.any { it > Double.NEGATIVE_INFINITY }) {
                scores = DoubleArray(cands.size) { trans[it] + cands[it].emission }
            }
            // Si ninguna transición fue posible ("ruptura" del HMM): se reinicia solo con la emisión
        }

        // Normalizar a probabilidades (log)
        val mx = scores.max()
        val lse = mx + ln(scores.sumOf { if (it == Double.NEGATIVE_INFINITY) 0.0 else exp(it - mx) })
        val post = scores.map { it - lse }
        prev = cands.indices.sortedByDescending { post[it] }.take(maxCands).map { cands[it] to post[it] }
        prevFix = f

        val (best, _) = prev.first()
        // Confianza del TRAMO (suma de ambos sentidos del mismo tramo)
        val conf = prev.filter { it.first.edge == best.edge }.sumOf { exp(it.second) }.coerceAtMost(1.0)
        val r = Match(best.edge, best.offset, best.dir, conf, best.dist)
        raw = r
        match = stabilize(r)
        return match
    }

    /**
     * Estabilidad: seguir por la misma calle (el tramo que continúa derecho) es inmediato;
     * cambiar a otra calle requiere 2 lecturas seguidas. Mientras duda, baja la confianza
     * para que no se avise nada. Evita que un salto de GPS de 1 segundo en una esquina
     * te "mande" a la calle de al lado.
     */
    private fun stabilize(r: Match): Match {
        val s = match ?: return r.also { pendingEdge = -1 }
        if (r.edge == s.edge) { pendingEdge = -1; return r }
        val next = HazardLogic.continuation(g, g.edges[s.edge], s.dir)
        if (next != null && next.first.id == r.edge && next.second == r.dir) { pendingEdge = -1; return r }
        if (pendingEdge == r.edge) { pendingEdge = -1; return r }
        pendingEdge = r.edge
        return s.copy(confidence = s.confidence * 0.5)
    }

    private fun candidates(f: Fix, sigma: Double, radius: Double): List<Cand> {
        val out = ArrayList<Cand>()
        for (eid in g.nearEdges(f.x, f.y, radius)) {
            val e = g.edges[eid]
            val p = g.project(e, f.x, f.y)
            if (p.dist > radius) continue
            for (dir in intArrayOf(1, -1)) {
                var em = -0.5 * (p.dist / sigma) * (p.dist / sigma)
                if (f.bearing != null && f.speed > 2.0) {
                    val d = RoadGraph.angleDiff(f.bearing, g.bearingAt(e, p.offset, dir))
                    em += -0.5 * (d / 25.0) * (d / 25.0)
                }
                out.add(Cand(eid, p.offset, dir, p.dist, em))
            }
        }
        return out.sortedByDescending { it.emission }.take(maxCands * 2)
    }

    /** Distancia por la red del candidato anterior [p] al nuevo [c]; null si no se puede. */
    private fun routeDistance(p: Cand, c: Cand, net: Map<Int, Double>): Double? {
        if (p.edge == c.edge) {
            val along = (c.offset - p.offset) * p.dir
            return when {
                c.dir == p.dir && along >= -8.0 -> abs(along)   // un poco hacia atrás = ruido del GPS
                else -> abs(c.offset - p.offset) + 40.0          // vuelta en U: posible pero penalizada
            }
        }
        val ce = g.edges[c.edge]
        val toEntry = net[ce.entryNode(c.dir)] ?: return null
        val inside = if (c.dir > 0) c.offset else ce.length - c.offset
        return toEntry + inside
    }
}
