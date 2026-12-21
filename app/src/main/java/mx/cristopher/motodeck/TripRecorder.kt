package mx.cristopher.motodeck

import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Resumen de un viaje (en vivo o guardado). */
data class TripSummary(
    val id: String,
    val startMs: Long,
    val durationS: Long = 0,
    val movingS: Long = 0,
    val distanceM: Double = 0.0,
    val maxKmh: Float = 0f,
    val maxLeanL: Float = 0f,
    val maxLeanR: Float = 0f,
    val maxBrakeG: Float = 0f,
    val maxAccelG: Float = 0f,
    val points: Int = 0,
    val minAltM: Double = Double.NaN,
    val maxAltM: Double = Double.NaN,
) {
    val avgMovingKmh: Float get() = if (movingS > 0) (distanceM / movingS * 3.6).toFloat() else 0f

    fun toJson(): String = JSONObject().apply {
        put("id", id); put("startMs", startMs); put("durationS", durationS); put("movingS", movingS)
        put("distanceM", distanceM); put("maxKmh", maxKmh.toDouble())
        put("maxLeanL", maxLeanL.toDouble()); put("maxLeanR", maxLeanR.toDouble())
        put("maxBrakeG", maxBrakeG.toDouble()); put("maxAccelG", maxAccelG.toDouble())
        put("points", points)
        if (!minAltM.isNaN()) put("minAltM", minAltM)
        if (!maxAltM.isNaN()) put("maxAltM", maxAltM)
    }.toString(2)

    companion object {
        fun fromJson(s: String): TripSummary = JSONObject(s).run {
            TripSummary(
                id = getString("id"), startMs = getLong("startMs"),
                durationS = optLong("durationS"), movingS = optLong("movingS"),
                distanceM = optDouble("distanceM", 0.0), maxKmh = optDouble("maxKmh", 0.0).toFloat(),
                maxLeanL = optDouble("maxLeanL", 0.0).toFloat(), maxLeanR = optDouble("maxLeanR", 0.0).toFloat(),
                maxBrakeG = optDouble("maxBrakeG", 0.0).toFloat(), maxAccelG = optDouble("maxAccelG", 0.0).toFloat(),
                points = optInt("points"),
                minAltM = optDouble("minAltM", Double.NaN), maxAltM = optDouble("maxAltM", Double.NaN),
            )
        }
    }
}

/**
 * Graba el viaje segundo a segundo en un CSV (se escribe en vivo, así no se pierde
 * nada si la app se cierra). Al terminar genera el GPX y un resumen en JSON.
 *
 * CSV: time_iso,lat,lon,alt_m,speed_kmh,bearing_deg,accuracy_m,lean_deg,lat_g,long_g
 */
object TripRecorder {
    val recording = MutableStateFlow(false)
    val current = MutableStateFlow<TripSummary?>(null)
    /** Se incrementa cuando cambia la lista de viajes guardados. */
    val tripsVersion = MutableStateFlow(0)

    private var csv: FileWriter? = null
    private var last: Location? = null
    private var lastMovingMs = 0L
    private var dir: File? = null

    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    fun tripsDir(ctx: Context) = File(ctx.filesDir, "trips").apply { mkdirs() }

    fun start(ctx: Context) {
        if (recording.value) return
        val d = tripsDir(ctx)
        dir = d
        val now = System.currentTimeMillis()
        val id = "viaje_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        csv = FileWriter(File(d, "$id.csv")).apply {
            write("time_iso,lat,lon,alt_m,speed_kmh,bearing_deg,accuracy_m,lean_deg,lat_g,long_g\n")
        }
        last = null
        lastMovingMs = 0L
        LeanMeter.resetMax()
        current.value = TripSummary(id = id, startMs = now)
        recording.value = true
    }

    /** Llamado con cada posición nueva mientras se graba. */
    fun onLocation(loc: Location) {
        if (!recording.value) return
        if (loc.provider != LocationManager.GPS_PROVIDER) return
        if (loc.accuracy > 25f) return // posiciones malas, fuera
        val s = current.value ?: return
        val now = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f

        var dist = s.distanceM
        var moving = s.movingS
        val prev = last
        if (prev != null) {
            val d = prev.distanceTo(loc)
            // Evita sumar el "temblor" del GPS estando parado
            if (kmh > 3f && d < 200f) dist += d
            if (kmh > 3f) {
                if (lastMovingMs > 0) moving += ((now - lastMovingMs) / 1000).coerceAtMost(5)
                lastMovingMs = now
            } else lastMovingMs = 0L
        }
        last = loc

        val alt = if (loc.hasAltitude()) loc.altitude else Double.NaN
        current.value = s.copy(
            durationS = (now - s.startMs) / 1000,
            movingS = moving,
            distanceM = dist,
            maxKmh = maxOf(s.maxKmh, kmh),
            maxLeanL = LeanMeter.maxLeft.value,
            maxLeanR = LeanMeter.maxRight.value,
            maxBrakeG = LeanMeter.maxBrakeG.value,
            maxAccelG = LeanMeter.maxAccelG.value,
            points = s.points + 1,
            minAltM = if (alt.isNaN()) s.minAltM else if (s.minAltM.isNaN()) alt else minOf(s.minAltM, alt),
            maxAltM = if (alt.isNaN()) s.maxAltM else if (s.maxAltM.isNaN()) alt else maxOf(s.maxAltM, alt),
        )

        csv?.apply {
            write(
                String.format(
                    Locale.US, "%s,%.7f,%.7f,%s,%.1f,%.0f,%.0f,%.1f,%.3f,%.3f\n",
                    iso.format(Date(loc.time)), loc.latitude, loc.longitude,
                    if (alt.isNaN()) "" else String.format(Locale.US, "%.1f", alt),
                    kmh, if (loc.hasBearing()) loc.bearing else 0f, loc.accuracy,
                    LeanMeter.lean.value, LeanMeter.lateralG.value, LeanMeter.longG.value,
                )
            )
            flush()
        }
    }

    fun stop() {
        if (!recording.value) return
        recording.value = false
        runCatching { csv?.close() }
        csv = null
        val s = current.value ?: return
        val d = dir ?: return
        if (s.points < 2) {
            // Viaje vacío: no vale la pena guardarlo
            File(d, "${s.id}.csv").delete()
        } else {
            File(d, "${s.id}.json").writeText(s.toJson())
            writeGpx(File(d, "${s.id}.csv"), File(d, "${s.id}.gpx"), s.id)
        }
        tripsVersion.value++
    }

    fun listTrips(ctx: Context): List<TripSummary> {
        recoverOrphans(tripsDir(ctx))
        return tripsDir(ctx).listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { runCatching { TripSummary.fromJson(it.readText()) }.getOrNull() }
            .sortedByDescending { it.startMs }
    }

    /**
     * Si Android cerró la app a media grabación, el CSV quedó sin resumen (JSON) ni GPX
     * y el viaje no aparecía en la lista. Aquí se rearma desde el CSV.
     */
    private fun recoverOrphans(d: File) {
        val currentId = if (recording.value) current.value?.id else null
        d.listFiles { f -> f.name.endsWith(".csv") }.orEmpty().forEach { csvFile ->
            val id = csvFile.nameWithoutExtension
            if (id == currentId || File(d, "$id.json").exists()) return@forEach
            val s = runCatching { summaryFromCsv(id, csvFile) }.getOrNull()
            if (s == null || s.points < 2) { csvFile.delete(); return@forEach }
            runCatching {
                File(d, "$id.json").writeText(s.toJson())
                writeGpx(csvFile, File(d, "$id.gpx"), id)
            }
        }
    }

    private fun summaryFromCsv(id: String, f: File): TripSummary? {
        var first = 0L; var lastT = 0L; var points = 0
        var dist = 0.0; var moving = 0L; var maxKmh = 0f
        var minAlt = Double.NaN; var maxAlt = Double.NaN
        var leanL = 0f; var leanR = 0f
        var pLat = Double.NaN; var pLon = Double.NaN; var pT = 0L
        f.bufferedReader().useLines { lines ->
            lines.drop(1).forEach { line ->
                val c = line.split(",")
                if (c.size < 10) return@forEach
                val t = runCatching { iso.parse(c[0])?.time }.getOrNull() ?: return@forEach
                val lat = c[1].toDoubleOrNull() ?: return@forEach
                val lon = c[2].toDoubleOrNull() ?: return@forEach
                val kmh = c[4].toFloatOrNull() ?: 0f
                if (first == 0L) first = t
                lastT = t
                points++
                maxKmh = maxOf(maxKmh, kmh)
                c[3].toDoubleOrNull()?.let { a ->
                    minAlt = if (minAlt.isNaN()) a else minOf(minAlt, a)
                    maxAlt = if (maxAlt.isNaN()) a else maxOf(maxAlt, a)
                }
                c[7].toFloatOrNull()?.let { l -> if (l > leanR) leanR = l; if (-l > leanL) leanL = -l }
                if (!pLat.isNaN() && kmh > 3f) {
                    val dd = Geo.distance(pLat, pLon, lat, lon)
                    if (dd < 200f) dist += dd
                    moving += ((t - pT) / 1000).coerceIn(0, 5)
                }
                pLat = lat; pLon = lon; pT = t
            }
        }
        if (points == 0) return null
        return TripSummary(
            id = id, startMs = first, durationS = (lastT - first) / 1000, movingS = moving,
            distanceM = dist, maxKmh = maxKmh, maxLeanL = leanL, maxLeanR = leanR,
            points = points, minAltM = minAlt, maxAltM = maxAlt,
        )
    }

    fun delete(ctx: Context, id: String) {
        listOf("csv", "gpx", "json").forEach { File(tripsDir(ctx), "$id.$it").delete() }
        tripsVersion.value++
    }

    /** Comparte el archivo (WhatsApp, Drive, correo…) para analizarlo en la compu. */
    fun share(ctx: Context, id: String, ext: String) {
        val f = File(tripsDir(ctx), "$id.$ext")
        if (!f.exists()) return
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val mime = if (ext == "gpx") "application/gpx+xml" else "text/csv"
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "MotoDeck $id.$ext")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(
            Intent.createChooser(send, "Exportar $ext").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** GPX 1.1 estándar (lo abren QGIS, Google Earth, Strava, gpxpy…). Lean y G van en <extensions>. */
    private fun writeGpx(csvFile: File, gpxFile: File, name: String) {
        gpxFile.bufferedWriter().use { w ->
            w.write("""<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="MotoDeck" xmlns="http://www.topografix.com/GPX/1/1"
     xmlns:md="https://github.com/crishunk199/MotoDeck">
  <trk><name>$name</name><trkseg>
""")
            csvFile.bufferedReader().useLines { lines ->
                lines.drop(1).forEach { line ->
                    val c = line.split(",")
                    if (c.size < 10) return@forEach
                    w.write("""    <trkpt lat="${c[1]}" lon="${c[2]}">""")
                    if (c[3].isNotEmpty()) w.write("<ele>${c[3]}</ele>")
                    w.write("<time>${c[0]}</time>")
                    w.write("<extensions><md:speed_kmh>${c[4]}</md:speed_kmh><md:lean_deg>${c[7]}</md:lean_deg>")
                    w.write("<md:lat_g>${c[8]}</md:lat_g><md:long_g>${c[9]}</md:long_g></extensions></trkpt>\n")
                }
            }
            w.write("  </trkseg></trk>\n</gpx>\n")
        }
    }
}
