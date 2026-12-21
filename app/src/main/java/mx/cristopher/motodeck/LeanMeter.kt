package mx.cristopher.motodeck

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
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
    /** Vibración medida (m/s² RMS). <1 baja, 1–3 media, >3 alta. */
    val vibration = MutableStateFlow(0f)
    val available = MutableStateFlow(true)

    private val owners = mutableSetOf<String>()
    private var sm: SensorManager? = null

    /**
     * Hilo propio para los sensores: ~400 lecturas por segundo (giroscopio + acelerómetro)
     * en el hilo principal le quitaban tiempo al mapa y a los botones.
     */
    private val sensorHandler by lazy {
        Handler(HandlerThread("motodeck-sensores").apply { start() }.looper)
    }

    // Eje "arriba" de la moto en coordenadas del teléfono (unitario)
    private val up = floatArrayOf(0f, 1f, 0f)
    private val gravAvg = FloatArray(3)
    private var stillSince = 0L
    private var smoothLean = 0f
    private var omegaF = 0f        // giro filtrado
    private var slowLean = 0f      // inclinación muy suavizada, solo para récords
    private var accMagF = 9.81f    // magnitud promedio del acelerómetro
    private var vibVar = 0f        // varianza de la vibración
    private var vertF = 0f         // aceleración vertical filtrada (para topes)
    private var lastAccNs = 0L
    private var lastGyroNs = 0L

    /** Filtro de primer orden por tiempo: igual de suave a cualquier frecuencia de muestreo. */
    private fun alpha(dtS: Float, tauS: Float) = 1f - kotlin.math.exp(-dtS / tauS)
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
        // Muestreo rápido (~200 Hz): la vibración del motor se promedia en vez de "colarse"
        gyro?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, sensorHandler) }
        acc?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, sensorHandler) }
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
                val dt = if (lastAccNs == 0L) 0.005f else ((e.timestamp - lastAccNs) / 1e9f).coerceIn(0.0005f, 0.1f)
                lastAccNs = e.timestamp
                // Gravedad: promedio de 1.5 s (la vibración promedia cero)
                val ag = alpha(dt, 1.5f)
                for (i in 0..2) gravAvg[i] += (e.values[i] - gravAvg[i]) * ag
                // Nivel de vibración: qué tanto se aleja la magnitud de su promedio
                val mag = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                accMagF += (mag - accMagF) * alpha(dt, 0.5f)
                val dev = mag - accMagF
                // Topes: aceleración vertical (sobre el eje "arriba" de la moto si ya está calibrado),
                // con paso bajo ~10 Hz para quitar la vibración del motor y dejar los golpes de suspensión
                val vertRaw = if (calibrated.value) {
                    e.values[0] * up[0] + e.values[1] * up[1] + e.values[2] * up[2] - norm(gravAvg)
                } else dev
                vertF += (vertRaw - vertF) * alpha(dt, 0.016f)
                Bumps.onVertical(vertF, dt, e.timestamp)
                vibVar += (dev * dev - vibVar) * alpha(dt, 1.0f)
                vibration.value = sqrt(vibVar)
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
                val dt = if (lastGyroNs == 0L) 0.005f else ((e.timestamp - lastGyroNs) / 1e9f).coerceIn(0.0005f, 0.1f)
                lastGyroNs = e.timestamp
                val omegaRaw = e.values[0] * up[0] + e.values[1] * up[1] + e.values[2] * up[2]
                // Más vibración = filtro más fuerte (0.25 s con moto suave, hasta 0.8 s con mucha vibración)
                val vibFactor = (vibration.value / 3f).coerceIn(0f, 1f)
                omegaF += (omegaRaw - omegaF) * alpha(dt, 0.25f + 0.55f * vibFactor)
                val omega = omegaF
                val v = LocationHub.speedKmh() / 3.6f
                val lat = if (v < 1.5f) 0f else v * omega / G
                val angle = Math.toDegrees(asin(lat.coerceIn(-0.95f, 0.95f)).toDouble()).toFloat()
                // El signo depende de cómo va montado el cel; giro a la izquierda = ω positiva
                smoothLean += (-angle - smoothLean) * alpha(dt, 0.2f)
                // Zona muerta: abajo de 2° es ruido, se muestra 0
                lean.value = if (abs(smoothLean) < 2f) 0f else smoothLean
                // Récords: solo con una señal más lenta y a más de 10 km/h,
                // para que un brinco de vibración no cuente como récord
                slowLean += (smoothLean - slowLean) * alpha(dt, 0.6f)
                lateralG.value = abs(lat)
                if (v > 10f / 3.6f) {
                    if (slowLean > maxRight.value) maxRight.value = slowLean
                    if (-slowLean > maxLeft.value) maxLeft.value = -slowLean
                }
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
