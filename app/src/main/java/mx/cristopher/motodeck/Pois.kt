package mx.cristopher.motodeck

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

enum class PoiType(val label: String, val emoji: String, val color: String) {
    TYRES("Vulcanizadora", "🛞", "#FFB300"),
    REPAIR("Taller", "🔧", "#29B6F6"),
    FUEL("Gasolinera", "⛽", "#66BB6A"),
}

data class Poi(
    val id: String,
    val type: PoiType,
    val name: String,
    val lat: Double,
    val lon: Double,
    val mine: Boolean = false, // agregado por ti
)

/**
 * Puntos útiles sin datos: se descargan una vez de OpenStreetMap (API Overpass)
 * para la Huasteca y quedan guardados. También puedes agregar los tuyos.
 */
object Pois {
    val list = MutableStateFlow<List<Poi>>(emptyList())
    val downloading = MutableStateFlow(false)
    val lastResult = MutableStateFlow<String?>(null)

    private var file: File? = null

    // Misma zona que el mapa offline (Huasteca)
    private const val BBOX = "20.90,-98.75,21.45,-98.10"
    private const val OVERPASS = "https://overpass-api.de/api/interpreter"

    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "pois.json")
        file = f
        if (f.exists()) runCatching { list.value = parseStored(JSONArray(f.readText())) }
    }

    /** Descarga de OpenStreetMap. Conserva los puntos que agregaste tú. */
    suspend fun download(): Boolean {
        if (downloading.value) return false
        downloading.value = true
        lastResult.value = null
        val ok = runCatching {
            val query = """
                [out:json][timeout:90];
                (
                  nwr["shop"="tyres"]($BBOX);
                  nwr["shop"~"^(motorcycle|motorcycle_repair|car_repair)$"]($BBOX);
                  nwr["craft"="mechanic"]($BBOX);
                  nwr["amenity"="fuel"]($BBOX);
                  nwr["name"~"[Vv]ulcaniz"]($BBOX);
                );
                out center tags;
            """.trimIndent()
            val body = withContext(Dispatchers.IO) { post(OVERPASS, "data=" + URLEncoder.encode(query, "UTF-8")) }
            val fetched = parseOverpass(JSONObject(body))
            val mine = list.value.filter { it.mine }
            list.value = fetched + mine
            save()
            val counts = PoiType.entries.joinToString(" · ") { t -> "${fetched.count { it.type == t }} ${t.label.lowercase()}s" }
            lastResult.value = "Descargado: $counts"
            true
        }.getOrElse {
            lastResult.value = "No se pudo descargar (${it.message ?: "sin conexión"}). Intenta con WiFi."
            false
        }
        downloading.value = false
        return ok
    }

    fun addMine(type: PoiType, name: String, lat: Double, lon: Double) {
        val p = Poi("mine_${System.currentTimeMillis()}", type, name.ifBlank { type.label }, lat, lon, mine = true)
        list.value = list.value + p
        save()
    }

    fun remove(id: String) {
        list.value = list.value.filterNot { it.id == id }
        save()
    }

    private fun classify(tags: JSONObject): PoiType? {
        val name = tags.optString("name").lowercase()
        val shop = tags.optString("shop")
        return when {
            shop == "tyres" || "vulcaniz" in name || "llantera" in name -> PoiType.TYRES
            tags.optString("amenity") == "fuel" -> PoiType.FUEL
            shop in setOf("motorcycle", "motorcycle_repair", "car_repair") || tags.optString("craft") == "mechanic" -> PoiType.REPAIR
            else -> null
        }
    }

    private fun parseOverpass(root: JSONObject): List<Poi> {
        val els = root.getJSONArray("elements")
        val out = mutableListOf<Poi>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            val type = classify(tags) ?: continue
            val lat: Double
            val lon: Double
            if (e.has("lat")) { lat = e.getDouble("lat"); lon = e.getDouble("lon") }
            else {
                val c = e.optJSONObject("center") ?: continue
                lat = c.getDouble("lat"); lon = c.getDouble("lon")
            }
            val name = tags.optString("name").ifBlank { tags.optString("brand").ifBlank { type.label } }
            out.add(Poi("${e.getString("type")}/${e.getLong("id")}", type, name, lat, lon))
        }
        return out.distinctBy { it.id }
    }

    private fun parseStored(arr: JSONArray): List<Poi> = (0 until arr.length()).mapNotNull {
        val o = arr.getJSONObject(it)
        runCatching {
            Poi(o.getString("id"), PoiType.valueOf(o.getString("type")), o.getString("name"),
                o.getDouble("lat"), o.getDouble("lon"), o.optBoolean("mine"))
        }.getOrNull()
    }

    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        list.value.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("type", it.type.name); put("name", it.name)
                put("lat", it.lat); put("lon", it.lon); put("mine", it.mine)
            })
        }
        runCatching { f.writeText(arr.toString()) }
    }

    private fun post(url: String, form: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20_000
        c.readTimeout = 120_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.setRequestProperty("User-Agent", "MotoDeck/0.5 (github.com/crishunk199/MotoDeck)")
        c.outputStream.use { it.write(form.toByteArray()) }
        if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }
}
