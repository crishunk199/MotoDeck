package mx.cristopher.motodeck

import android.content.Context
import android.location.Location
import android.location.LocationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import mx.cristopher.motodeck.roads.LocalProj
import mx.cristopher.motodeck.roads.MapMatcher
import mx.cristopher.motodeck.roads.Match
import mx.cristopher.motodeck.roads.OsmWay
import mx.cristopher.motodeck.roads.RoadGraph
import mx.cristopher.motodeck.roads.Fix
import mx.cristopher.motodeck.roads.Edge
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Un tope que ya viene marcado en OpenStreetMap (traffic_calming). */
data class OsmCalming(val wayId: Long, val lat: Double, val lon: Double, val kind: String)

/** Lo que la pantalla necesita saber del map matching. */
data class RoadState(
    val match: Match?,
    val prev: Match?,
    val street: String,
    val offNetwork: Boolean,
    /** Geometría del tramo donde estás (lat, lon) para dibujarlo en el mapa. */
    val line: List<Pair<Double, Double>>,
)

/**
 * Calles de Huejutla descargadas de OpenStreetMap + map matching en tiempo real.
 * Con esto cada tope queda amarrado a su tramo de calle, no a un punto suelto.
 */
object Roads {
    // Huejutla y alrededores (~10 km): incluye Chililico y las salidas principales
    private const val BBOX = "21.05,-98.53,21.24,-98.33"
    private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    private const val FILE_VERSION = 2

    val graphFlow = MutableStateFlow<RoadGraph?>(null)
    val state = MutableStateFlow<RoadState?>(null)
    val status = MutableStateFlow("Sin calles descargadas")
    val downloading = MutableStateFlow(false)
    var calming: List<OsmCalming> = emptyList()
        private set

    val graph get() = graphFlow.value
    private var matcher: MapMatcher? = null
    private var file: File? = null
    private var loading = false

    suspend fun init(ctx: Context) {
        if (file != null || loading) return
        loading = true
        val f = File(ctx.filesDir, "roads.bin")
        file = f
        if (f.exists()) {
            runCatching { withContext(Dispatchers.IO) { load(f) } }
                .onSuccess { (g, c) -> setGraph(g, c) }
                .onFailure { status.value = "Las calles guardadas están dañadas: descárgalas otra vez" }
        }
        loading = false
    }

    private fun setGraph(g: RoadGraph, c: List<OsmCalming>) {
        calming = c
        matcher = MapMatcher(g)
        graphFlow.value = g
        status.value = String.format(
            Locale.US, "%,d tramos de calle · %d topes marcados en OpenStreetMap", g.edges.size, c.size,
        )
        Bumps.onGraphReady(g, c)
    }

    /** Descarga las calles (y los topes ya mapeados) de OpenStreetMap. Una vez, con WiFi. */
    suspend fun download(ctx: Context): Boolean {
        if (downloading.value) return false
        downloading.value = true
        status.value = "Descargando calles de Huejutla…"
        val ok = runCatching {
            val (g, c) = withContext(Dispatchers.Default) {
                val query = """
                    [out:json][timeout:180];
                    way["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|track|road|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$"]($BBOX)->.w;
                    .w out body;
                    node(w.w);
                    out skel qt;
                    node["traffic_calming"]($BBOX);
                    out body;
                """.trimIndent()
                val body = withContext(Dispatchers.IO) { post("data=" + URLEncoder.encode(query, "UTF-8")) }
                status.value = "Armando el mapa de calles…"
                parse(body)
            }
            withContext(Dispatchers.IO) { file?.let { save(it, g, c) } }
            setGraph(g, c)
            true
        }.getOrElse {
            status.value = "No se pudo descargar (${it.message ?: "sin conexión"}). Intenta con WiFi."
            false
        }
        downloading.value = false
        return ok
    }

    /** Cada lectura de GPS: actualiza en qué calle vas. */
    fun onLocation(loc: Location) {
        val g = graph ?: return
        val mm = matcher ?: return
        if (loc.provider != LocationManager.GPS_PROVIDER) return
        val before = mm.match
        val fix = Fix(
            x = g.proj.x(loc.longitude),
            y = g.proj.y(loc.latitude),
            accuracy = loc.accuracy.toDouble(),
            bearing = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 2f) loc.bearing.toDouble() else null,
            speed = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0,
            timeMs = loc.time,
        )
        val m = mm.update(fix)
        val edge = m?.let { g.edges[it.edge] }
        state.value = RoadState(
            match = m,
            prev = before,
            street = when {
                mm.offNetwork -> "Calle no mapeada"
                edge == null -> "Buscando calle…"
                else -> edge.name.ifBlank { streetType(edge.highway) }
            },
            offNetwork = mm.offNetwork,
            line = edge?.let { e -> e.nodes.map { Pair(g.proj.lat(g.ny[it]), g.proj.lon(g.nx[it])) } } ?: emptyList(),
        )
    }

    fun edgeOf(id: Int): Edge? = graph?.edges?.getOrNull(id)

    private fun streetType(h: String) = when (h) {
        "residential", "living_street" -> "Calle sin nombre"
        "service" -> "Acceso / privada"
        "track" -> "Terracería"
        "primary", "trunk" -> "Carretera"
        else -> "Camino"
    }

    // ------------------------------------------------------------------ descarga / guardado

    private fun parse(body: String): Pair<RoadGraph, List<OsmCalming>> {
        val els = JSONObject(body).getJSONArray("elements")
        val nodes = HashMap<Long, Pair<Double, Double>>()
        val ways = ArrayList<OsmWay>()
        val calmingNodes = ArrayList<Triple<Long, Pair<Double, Double>, String>>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            when (e.getString("type")) {
                "node" -> {
                    val id = e.getLong("id")
                    val ll = Pair(e.getDouble("lat"), e.getDouble("lon"))
                    nodes[id] = ll
                    e.optJSONObject("tags")?.optString("traffic_calming")?.takeIf { it.isNotBlank() }?.let {
                        calmingNodes.add(Triple(id, ll, it))
                    }
                }
                "way" -> {
                    val tags = e.optJSONObject("tags")
                    val arr = e.getJSONArray("nodes")
                    ways.add(
                        OsmWay(
                            e.getLong("id"),
                            LongArray(arr.length()) { arr.getLong(it) },
                            tags?.optString("name").orEmpty(),
                            tags?.optString("highway").orEmpty(),
                        )
                    )
                }
            }
        }
        val g = RoadGraph.build(nodes, ways)
        // Cada tope de OSM es un nodo de una calle: se guarda con el id de esa calle
        val wayOfNode = HashMap<Long, Long>()
        ways.forEach { w -> w.nodeIds.forEach { wayOfNode.putIfAbsent(it, w.id) } }
        val calm = calmingNodes
            .filter { it.third in setOf("bump", "hump", "table", "mini_bumps", "yes", "cushion", "dip", "rumble_strip") }
            .mapNotNull { (id, ll, kind) -> wayOfNode[id]?.let { OsmCalming(it, ll.first, ll.second, kind) } }
        return g to calm
    }

    private fun save(f: File, g: RoadGraph, c: List<OsmCalming>) {
        DataOutputStream(f.outputStream().buffered()).use { o ->
            o.writeInt(FILE_VERSION)
            o.writeDouble(g.proj.lat0); o.writeDouble(g.proj.lon0)
            o.writeInt(g.nx.size)
            for (i in g.nx.indices) { o.writeFloat(g.nx[i].toFloat()); o.writeFloat(g.ny[i].toFloat()) }
            o.writeInt(g.edges.size)
            for (e in g.edges) {
                o.writeLong(e.wayId); o.writeUTF(e.name); o.writeUTF(e.highway)
                o.writeInt(e.nodes.size); e.nodes.forEach { o.writeInt(it) }
            }
            o.writeInt(c.size)
            c.forEach { o.writeLong(it.wayId); o.writeDouble(it.lat); o.writeDouble(it.lon); o.writeUTF(it.kind) }
        }
    }

    private fun load(f: File): Pair<RoadGraph, List<OsmCalming>> {
        DataInputStream(f.inputStream().buffered()).use { i ->
            require(i.readInt() == FILE_VERSION)
            val proj = LocalProj(i.readDouble(), i.readDouble())
            val n = i.readInt()
            val nx = DoubleArray(n); val ny = DoubleArray(n)
            for (k in 0 until n) { nx[k] = i.readFloat().toDouble(); ny[k] = i.readFloat().toDouble() }
            val ne = i.readInt()
            val edges = ArrayList<Edge>(ne)
            for (k in 0 until ne) {
                val way = i.readLong(); val name = i.readUTF(); val hw = i.readUTF()
                val cnt = i.readInt()
                val nodes = IntArray(cnt) { i.readInt() }
                val cum = DoubleArray(cnt)
                for (j in 1 until cnt) cum[j] = cum[j - 1] + Math.hypot(nx[nodes[j]] - nx[nodes[j - 1]], ny[nodes[j]] - ny[nodes[j - 1]])
                edges.add(Edge(k, way, name, hw, nodes, cum))
            }
            val nc = i.readInt()
            val calm = List(nc) { OsmCalming(i.readLong(), i.readDouble(), i.readDouble(), i.readUTF()) }
            return RoadGraph(proj, nx, ny, edges) to calm
        }
    }

    private fun post(form: String): String {
        val c = URL(OVERPASS).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20_000
        c.readTimeout = 240_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.setRequestProperty("User-Agent", "MotoDeck/0.8 (github.com/crishunk199/MotoDeck)")
        c.outputStream.use { it.write(form.toByteArray()) }
        if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }
}
