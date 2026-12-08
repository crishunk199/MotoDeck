package mx.cristopher.motodeck

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

// ======================================================================= LLUVIA

data class WeatherNow(
    val tempC: Float?,
    val raining: Boolean,
    /** Minutos para que empiece a llover (null = no se espera en ~2 h). */
    val rainInMin: Int?,
    val rainProb: Int?,
    val updatedMs: Long,
)

/**
 * Pronóstico de Open-Meteo (gratis, sin clave). En México los datos de 15 min
 * son interpolados del pronóstico por hora, así que se combinan ambos.
 */
object Weather {
    val now = MutableStateFlow<WeatherNow?>(null)
    private var lastFetchMs = 0L
    private var lastAlertMs = 0L

    suspend fun refreshIfDue(ctx: Context, loc: Location) {
        val t = System.currentTimeMillis()
        if (t - lastFetchMs < 15 * 60_000) return
        lastFetchMs = t
        val w = runCatching { withContext(Dispatchers.IO) { fetch(loc.latitude, loc.longitude) } }.getOrNull() ?: return
        now.value = w
        // Aviso: va a llover pronto y no hemos avisado en la última hora
        if (Prefs.rainAlerts(ctx) && !w.raining && w.rainInMin != null && w.rainInMin <= 45 &&
            t - lastAlertMs > 60 * 60_000
        ) {
            lastAlertMs = t
            val prob = w.rainProb?.let { ", probabilidad $it por ciento" } ?: ""
            Speaker.alert(ctx, if (w.rainInMin <= 10) "Va a llover en unos minutos$prob" else "Lluvia en unos ${w.rainInMin} minutos$prob")
        }
    }

    private fun fetch(lat: Double, lon: Double): WeatherNow {
        val base = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&timezone=auto" +
                "&current=temperature_2m,precipitation&hourly=precipitation,precipitation_probability&forecast_hours=3",
            lat, lon,
        )
        // Primero con datos cada 15 min; si el servidor no los acepta, solo por hora
        val json = runCatching { get("$base&minutely_15=precipitation&forecast_minutely_15=8") }
            .getOrElse { get(base) }
        val root = JSONObject(json)
        val cur = root.optJSONObject("current")
        val temp = cur?.optDouble("temperature_2m")?.takeIf { !it.isNaN() }?.toFloat()
        val rainingNow = (cur?.optDouble("precipitation", 0.0) ?: 0.0) >= 0.1

        var inMin: Int? = null
        root.optJSONObject("minutely_15")?.optJSONArray("precipitation")?.let { arr ->
            for (i in 0 until arr.length()) if (arr.optDouble(i, 0.0) >= 0.2) { inMin = i * 15; break }
        }
        var prob: Int? = null
        root.optJSONObject("hourly")?.let { h ->
            val p = h.optJSONArray("precipitation")
            val pp = h.optJSONArray("precipitation_probability")
            prob = pp?.optInt(0)
            if (inMin == null && p != null) {
                for (i in 0 until p.length()) {
                    if (p.optDouble(i, 0.0) >= 0.5 && (pp?.optInt(i, 0) ?: 100) >= 50) {
                        inMin = maxOf(i * 60, 5); prob = pp?.optInt(i); break
                    }
                }
            }
        }
        return WeatherNow(temp, rainingNow, inMin, prob, System.currentTimeMillis())
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }
}

// ======================================================================= MODO NOCHE

/**
 * Noche = el sol ya se metió (cálculo astronómico, sin internet) o está muy oscuro
 * según el sensor de luz. En noche: mapa oscuro y pantalla más tenue.
 */
object NightMode : SensorEventListener {
    val enabled = MutableStateFlow(true)
    val isNight = MutableStateFlow(false)
    val sunTimes = MutableStateFlow<Pair<String, String>?>(null) // amanecer, atardecer (HH:mm)

    private var sm: SensorManager? = null
    private var luxF = -1f
    private var dark = false
    private var sunDown = false

    fun start(ctx: Context) {
        if (sm != null) return
        val m = ctx.applicationContext.getSystemService(SensorManager::class.java)
        sm = m
        m.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stop() {
        sm?.unregisterListener(this)
        sm = null
    }

    /** Recalcula con la ubicación actual (o Huejutla si no hay). */
    fun updateSun(lat: Double = 21.1406, lon: Double = -98.4194) {
        val cal = Calendar.getInstance()
        val tzH = TimeZone.getDefault().getOffset(cal.timeInMillis) / 3_600_000.0
        val rise = sunEvent(cal, lat, lon, tzH, true)
        val set = sunEvent(cal, lat, lon, tzH, false)
        if (rise == null || set == null) return
        sunTimes.value = fmt(rise) to fmt(set)
        val h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
        // 20 min de margen: crepúsculo
        sunDown = h < rise - 0.33 || h > set + 0.33
        recompute()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val lux = e.values[0]
        luxF = if (luxF < 0) lux else luxF * 0.9f + lux * 0.1f
        // Histéresis para que no esté cambiando a cada rato
        if (!dark && luxF < 5f) dark = true
        if (dark && luxF > 40f) dark = false
        recompute()
    }

    private fun recompute() {
        isNight.value = enabled.value && (sunDown || dark)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun fmt(h: Double): String {
        val m = ((h % 24 + 24) % 24 * 60).roundToInt()
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
    }

    /** Algoritmo de la NOAA simplificado. Devuelve hora local decimal. */
    private fun sunEvent(cal: Calendar, lat: Double, lon: Double, tz: Double, rise: Boolean): Double? {
        val n = cal.get(Calendar.DAY_OF_YEAR)
        val lngHour = lon / 15
        val t = n + ((if (rise) 6.0 else 18.0) - lngHour) / 24
        val m = 0.9856 * t - 3.289
        var l = m + 1.916 * sin(Math.toRadians(m)) + 0.020 * sin(Math.toRadians(2 * m)) + 282.634
        l = (l + 360) % 360
        var ra = Math.toDegrees(kotlin.math.atan(0.91764 * tan(Math.toRadians(l))))
        ra = (ra + 360) % 360
        ra += (Math.floor(l / 90) * 90 - Math.floor(ra / 90) * 90)
        ra /= 15
        val sinDec = 0.39782 * sin(Math.toRadians(l))
        val cosDec = cos(asin(sinDec))
        val cosH = (cos(Math.toRadians(90.833)) - sinDec * sin(Math.toRadians(lat))) / (cosDec * cos(Math.toRadians(lat)))
        if (cosH > 1 || cosH < -1) return null
        var h = if (rise) 360 - Math.toDegrees(acos(cosH)) else Math.toDegrees(acos(cosH))
        h /= 15
        val localT = h + ra - 0.06571 * t - 6.622
        return ((localT - lngHour + tz) % 24 + 24) % 24
    }
}

// ======================================================================= DESCANSO

/** Avisa cuando llevas mucho tiempo manejando sin parar. Una parada de 5 min reinicia la cuenta. */
object RestReminder {
    val ridingMin = MutableStateFlow(0)
    private var ridingMs = 0L
    private var lastMs = 0L
    private var stoppedSince = 0L
    private var nextAlertMin = 0

    fun onLocation(ctx: Context, loc: Location) {
        val now = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        val dt = if (lastMs == 0L) 0L else (now - lastMs).coerceAtMost(10_000)
        lastMs = now
        if (kmh > 8f) {
            ridingMs += dt
            stoppedSince = 0L
        } else {
            if (stoppedSince == 0L) stoppedSince = now
            if (now - stoppedSince > 5 * 60_000) { ridingMs = 0L; nextAlertMin = 0 }
        }
        val min = (ridingMs / 60_000).toInt()
        ridingMin.value = min
        if (!Prefs.restAlerts(ctx)) return
        val limit = Prefs.restMinutes(ctx)
        if (nextAlertMin == 0) nextAlertMin = limit
        if (min >= nextAlertMin) {
            val h = min / 60; val m = min % 60
            val txt = when {
                h == 0 -> "$m minutos"
                m < 10 -> if (h == 1) "una hora" else "$h horas"
                else -> if (h == 1) "una hora y $m minutos" else "$h horas y $m minutos"
            }
            Speaker.alert(ctx, "Llevas $txt manejando. Tómate un descanso")
            nextAlertMin += 30 // repetir cada 30 min si sigues
        }
    }
}
