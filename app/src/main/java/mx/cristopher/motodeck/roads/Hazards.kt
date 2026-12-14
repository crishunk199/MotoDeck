package mx.cristopher.motodeck.roads

import kotlin.math.abs

/** Un tope ubicado en un tramo: [offset] metros desde el inicio del tramo. */
data class EdgeHazard(val id: Long, val edge: Int, val offset: Double)

object HazardLogic {

    /**
     * Topes adelante por la red, en tu tramo y siguiendo la calle mientras la continuación sea
     * obvia: si en una esquina hay varias opciones, se detiene (no sabe a dónde vas, mejor callar).
     * Devuelve (tope, distancia por la red en metros), del más cercano al más lejano.
     */
    fun ahead(
        g: RoadGraph,
        m: Match,
        hazards: List<EdgeHazard>,
        lookahead: Double,
        minAhead: Double = 20.0,
    ): List<Pair<EdgeHazard, Double>> {
        val byEdge = hazards.groupBy { it.edge }
        val out = ArrayList<Pair<EdgeHazard, Double>>()
        var edge = g.edges[m.edge]
        var dir = m.dir
        var startOff = m.offset
        var acc = 0.0
        var hops = 0
        val seen = HashSet<Int>()

        while (true) {
            seen.add(edge.id)
            byEdge[edge.id]?.forEach { h ->
                val along = (h.offset - startOff) * dir
                if (along > 0) {
                    val d = acc + along
                    if (d in minAhead..lookahead) out.add(h to d)
                }
            }
            acc += edge.remaining(startOff, dir)
            if (acc >= lookahead || hops >= 5) break

            val next = continuation(g, edge, dir) ?: break
            if (next.first.id in seen) break
            edge = next.first
            dir = next.second
            startOff = if (dir > 0) 0.0 else edge.length
            hops++
        }
        return out.sortedBy { it.second }
    }

    /**
     * Siguiente tramo sin ambigüedad al salir de [e] en sentido [dir]:
     *  - si la esquina solo tiene una salida (la calle sigue), esa;
     *  - si hay varias, solo la que sigue "derecho" (menos de 30° de giro) y es única.
     */
    fun continuation(g: RoadGraph, e: Edge, dir: Int): Pair<Edge, Int>? {
        val node = e.exitNode(dir)
        val heading = g.bearingAt(e, if (dir > 0) e.length else 0.0, dir)
        val options = g.adj[node].filter { it != e.id }.mapNotNull { id ->
            val o = g.edges[id]
            val d = when {
                o.from == node && o.to != node -> 1
                o.to == node && o.from != node -> -1
                else -> return@mapNotNull null // vuelta cerrada (glorieta pequeña)
            }
            Triple(o, d, abs(RoadGraph.angleDiff(g.bearingAt(o, if (d > 0) 0.0 else o.length, d), heading)))
        }
        if (options.size == 1) return options[0].first to options[0].second
        val straight = options.filter { it.third < 30.0 }
        return if (straight.size == 1) straight[0].first to straight[0].second else null
    }

    /** ¿Pasaste por encima del punto [offset] entre la lectura anterior y la actual? */
    fun crossed(prev: Match, cur: Match, edge: Int, offset: Double): Boolean {
        if (prev.edge != edge || cur.edge != edge || prev.dir != cur.dir) return false
        val before = (offset - prev.offset) * cur.dir
        val after = (offset - cur.offset) * cur.dir
        return before > 0 && after <= 0
    }
}
