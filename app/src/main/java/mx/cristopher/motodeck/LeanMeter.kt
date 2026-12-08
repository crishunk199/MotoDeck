package mx.cristopher.motodeck

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sqrt

/**
 * Ángulo de inclinación de la moto y fuerzas G.
 *
 * El acelerómetro solo no sirve en curva: gravedad + centrífuga quedan alineadas con
 * la moto y "parece" que vas derecho. Por eso usamos física de curva:
 *
 *     sin(θ) = v · ω' / g
 *
 *  v  = velocidad del GPS (m/s)
 *  ω' = giro medido por el giroscopio sobre el eje "arriba" de la moto
 *       (ese eje se calibra solo cuando estás parado: es la dirección de la gravedad)
 *
 * Así no importa en qué ángulo vaya el celular en el porta cel.
 * G lateral = v·ω'/g. G longitudinal (freno/acelerón) = cambio de velocidad del GPS.
 */
object LeanMeter : SensorEventListener {
    private const val G = 9.81f

    /** Grados. Positivo = derecha, negativo = izquierda. */
    val lean = MutableStateFlow(0f)
    val maxLeft = MutableStateFlow(0f)
    val maxRight = MutableStateFlow(0f)
    val lateralG = MutableStateFlow(0f)
    /** Positivo = acelerando, negativo = frenando. */
    val longG = MutableStateFlow(0f)
    val maxBrakeG = MutableStateFlow(0f)
    val maxAccelG = MutableStateFlow(0f)
    val calibrated = MutableStateFlow(false)
    val available = MutableStateFlow(true)

    private val owners = mutableSetOf<String>()
    private var sm: SensorManager? = null

    // Eje "arriba" de la moto en coordenadas del teléfono (unitario)
    private val up = floatArrayOf(0f, 1f, 0f)
    private val gravAvg = FloatArray(3)
    private var stillSince = 0L
    private var smoothLean = 0f
    private var lastSpeed = -1f
    private var lastSpeedTime = 0L
    private var smoothLong = 0f

    fun start(ctx: Context, owner: String) {
        val wasIdle = owners.isEmpty()
        owners.add(owner)
        if (!wasIdle) return
        val m = ctx.applicationContext.getSystemService(SensorManager::class.java)
        sm = m
        val gyro = m.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val acc = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        available.value = gyro != null && acc != null
        gyro?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        acc?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop(owner: String) {
        owners.remove(owner)
        if (owners.isNotEmpty()) return
        sm?.unregisterListener(this)
        sm = null
    }

    fun resetMax() {
        maxLeft.value = 0f; maxRight.value = 0f
        maxBrakeG.value = 0f; maxAccelG.value = 0f
    }

    /** Forzar calibración: la moto derecha y parada. */
    fun calibrateNow() {
        val n = norm(gravAvg)
        if (n < 5f) return
        for (i in 0..2) up[i] = gravAvg[i] / n
        calibrated.value = true
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = System.currentTimeMillis()
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                // Promedio lento de la gravedad
                for (i in 0..2) gravAvg[i] = gravAvg[i] * 0.95f + e.values[i] * 0.05f
                // Autocalibración: parado (<2 km/h) durante 3 s
                val speed = LocationHub.speedKmh()
                if (speed < 2f) {
                    if (stillSince == 0L) stillSince = now
                    if (now - stillSince > 3000) calibrateNow()
                } else stillSince = 0L
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!calibrated.value) return
                // Giro alrededor del eje vertical de la moto (rad/s)
                val omega = e.values[0] * up[0] + e.values[1] * up[1] + e.values[2] * up[2]
                val v = LocationHub.speedKmh() / 3.6f
                val lat = if (v < 1.5f) 0f else v * omega / G
                val angle = Math.toDegrees(asin(lat.coerceIn(-0.95f, 0.95f)).toDouble()).toFloat()
                // El signo depende de cómo va montado el cel; giro a la izquierda = ω positiva
                smoothLean = smoothLean * 0.85f - angle * 0.15f
                lean.value = smoothLean
                lateralG.value = abs(lat)
                if (smoothLean > maxRight.value) maxRight.value = smoothLean
                if (-smoothLean > maxLeft.value) maxLeft.value = -smoothLean
                updateLongitudinal(now)
            }
        }
    }

    private fun updateLongitudinal(now: Long) {
        val loc = LocationHub.location.value ?: return
        val speed = LocationHub.speedKmh() / 3.6f
        val t = loc.time
        if (t == lastSpeedTime) return
        if (lastSpeed >= 0f && lastSpeedTime > 0) {
            val dt = (t - lastSpeedTime) / 1000f
            if (dt in 0.3f..3f) {
                val a = (speed - lastSpeed) / dt / G
                smoothLong = smoothLong * 0.6f + a * 0.4f
                longG.value = smoothLong
                if (smoothLong > maxAccelG.value) maxAccelG.value = smoothLong
                if (-smoothLong > maxBrakeG.value) maxBrakeG.value = -smoothLong
            }
        }
        lastSpeed = speed
        lastSpeedTime = t
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun norm(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
}
