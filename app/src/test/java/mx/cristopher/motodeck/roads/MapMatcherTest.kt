package mx.cristopher.motodeck.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Escenario tipo centro de Huejutla:
 *
 *   B  ●────●────●────●────●────●────●   y = 30 m   (calle paralela)
 *      │         │         │         │
 *   A  ●────●────●────●────●────●────●   y = 0      (calle por la que vas)
 *      x=0      100       200       300
 *
 * Dos calles paralelas a solo 30 m, conectadas cada 100 m por calles transversales.
 */
class MapMatcherTest {

    private val mk = LocalProj(21.14, -98.42)
    private val nodes = HashMap<Long, Pair<Double, Double>>()

    private fun node(id: Long, x: Double, y: Double) { nodes[id] = Pair(mk.lat(y), mk.lon(x)) }

    private fun graph(): RoadGraph {
        for (i in 0..6) {
            node(1L + i, i * 50.0, 0.0)    // calle A: ids 1..7
            node(11L + i, i * 50.0, 30.0)  // calle B: ids 11..17
        }
        val ways = listOf(
            OsmWay(100, longArrayOf(1, 2, 3, 4, 5, 6, 7), "Calle A", "residential"),
            OsmWay(200, longArrayOf(11, 12, 13, 14, 15, 16, 17), "Calle B", "residential"),
            OsmWay(301, longArrayOf(1, 11), "T0", "residential"),
            OsmWay(302, longArrayOf(3, 13), "T100", "residential"),
            OsmWay(303, longArrayOf(5, 15), "T200", "residential"),
            OsmWay(304, longArrayOf(7, 17), "T300", "residential"),
        )
        return RoadGraph.build(nodes, ways)
    }

    private fun fix(g: RoadGraph, x: Double, y: Double, t: Int, acc: Double = 8.0, bearing: Double? = 90.0) =
        Fix(g.proj.x(mk.lon(x)), g.proj.y(mk.lat(y)), acc, bearing, 10.0, t * 1000L)

    @Test
    fun `parte cada calle en las esquinas`() {
        val g = graph()
        // A y B: 3 tramos cada una (0-100, 100-200, 200-300) + 4 transversales
        assertEquals(10, g.edges.size)
        assertEquals(100.0, g.edges.first { it.wayId == 100L }.length, 0.5)
    }

    @Test
    fun `no se pasa a la calle paralela aunque el GPS este sesgado hacia ella`() {
        val g = graph()
        val mm = MapMatcher(g)
        val rnd = Random(42)
        var onA = 0; var total = 0
        // Vas por A hacia el este; el GPS te pone 12 m hacia B (casi a la mitad) con ruido
        for (t in 0..28) {
            val x = 10.0 + t * 10.0
            val y = 12.0 + rnd.nextDouble(-4.0, 4.0)
            val m = mm.update(fix(g, x, y, t, bearing = 90.0 + rnd.nextDouble(-10.0, 10.0)))
            if (t >= 3 && m != null) {
                total++
                if (g.edges[m.edge].wayId == 100L) onA++
            }
        }
        assertTrue("Debe quedarse en A: $onA de $total", onA >= total * 0.95)
    }

    @Test
    fun `un salto del GPS hacia la paralela no cambia de calle`() {
        val g = graph()
        val mm = MapMatcher(g)
        for (t in 0..9) mm.update(fix(g, 10.0 + t * 10.0, 3.0, t))
        // Multipath: un segundo el GPS te pone justo encima de B
        val m = mm.update(fix(g, 110.0, 29.0, 10))!!
        assertEquals("Calle A", g.edges[m.edge].name)
    }

    @Test
    fun `el tope de la calle paralela no se avisa`() {
        val g = graph()
        val mm = MapMatcher(g)
        for (t in 0..10) mm.update(fix(g, 50.0 + t * 10.0, 2.0, t))
        val m = mm.match!!
        assertEquals("Calle A", g.edges[m.edge].name)

        val bEdge = g.edges.first { it.wayId == 200L && it.length > 0 && g.project(it, g.proj.x(mk.lon(250.0)), g.proj.y(mk.lat(30.0))).dist < 1 }
        val aEdge = g.edges.first { it.wayId == 100L && g.project(it, g.proj.x(mk.lon(250.0)), g.proj.y(mk.lat(0.0))).dist < 1 }
        val topeB = EdgeHazard(1, bEdge.id, g.project(bEdge, g.proj.x(mk.lon(250.0)), g.proj.y(mk.lat(30.0))).offset)
        val topeA = EdgeHazard(2, aEdge.id, g.project(aEdge, g.proj.x(mk.lon(250.0)), g.proj.y(mk.lat(0.0))).offset)

        val ahead = HazardLogic.ahead(g, m, listOf(topeA, topeB), lookahead = 150.0)
        assertEquals("Solo el tope de tu calle", listOf(2L), ahead.map { it.first.id })
        // Estás en x≈150, el tope en x=250: unos 100 m por la red (cruzando la esquina de x=200)
        assertEquals(100.0, ahead[0].second, 3.0)
    }

    @Test
    fun `cuando de verdad doblas, si cambia de calle`() {
        val g = graph()
        val mm = MapMatcher(g)
        val rnd = Random(7)
        var t = 0
        // Por A hacia el este hasta la esquina de x=100
        for (x in 20..100 step 10) mm.update(fix(g, x + rnd.nextDouble(-3.0, 3.0), rnd.nextDouble(-3.0, 3.0), t++, bearing = 90.0))
        // Doblas a la izquierda (norte) por la transversal
        for (y in 10..30 step 10) mm.update(fix(g, 100 + rnd.nextDouble(-3.0, 3.0), y.toDouble(), t++, bearing = 0.0))
        // Y sigues por B hacia el este
        var m: Match? = null
        for (x in 110..180 step 10) m = mm.update(fix(g, x.toDouble(), 30 + rnd.nextDouble(-3.0, 3.0), t++, bearing = 90.0))
        assertEquals("Calle B", g.edges[m!!.edge].name)
        assertTrue(m.confidence > 0.8)
    }

    @Test
    fun `en calle no mapeada se calla`() {
        val g = graph()
        val mm = MapMatcher(g)
        // Calle de terracería a 60 m que no está en OSM, GPS bueno (±5 m)
        for (t in 0..5) mm.update(fix(g, 20.0 + t * 10.0, 60.0, t, acc = 5.0))
        assertTrue(mm.offNetwork)
        assertNull(mm.match)
    }

    @Test
    fun `detecta cuando pasas por encima de un tope`() {
        val prev = Match(edge = 1, offset = 40.0, dir = 1, confidence = 0.95, dist = 2.0)
        val cur = Match(edge = 1, offset = 52.0, dir = 1, confidence = 0.95, dist = 2.0)
        assertTrue(HazardLogic.crossed(prev, cur, edge = 1, offset = 50.0))
        assertFalse(HazardLogic.crossed(prev, cur, edge = 1, offset = 60.0))
        assertFalse(HazardLogic.crossed(prev, cur, edge = 2, offset = 50.0))
    }
}
