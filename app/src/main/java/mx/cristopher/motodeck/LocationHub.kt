package mx.cristopher.motodeck

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow

/** Un satélite visto por el receptor GNSS del teléfono. */
data class Sat(
    val svid: Int,
    val constellation: Int,
    val azimuth: Float,
    val elevation: Float,
    val cn0: Float,
    val used: Boolean,
)

/**
 * Fuente única de GPS para toda la app (mapa, telemetría, grabador).
 * Varios "dueños" pueden pedirla; se apaga cuando ya nadie la usa.
 * Todo se llama desde el hilo principal.
 */
@SuppressLint("MissingPermission")
object LocationHub {
    val location = MutableStateFlow<Location?>(null)
    val gpsEnabled = MutableStateFlow(true)
    val satellites = MutableStateFlow<List<Sat>>(emptyList())

    private val owners = mutableSetOf<String>()
    private var lm: LocationManager? = null
    private var lastGpsTime = 0L
    private val main = Handler(Looper.getMainLooper())

    private val listener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            val isGps = loc.provider == LocationManager.GPS_PROVIDER
            if (isGps) lastGpsTime = SystemClock.elapsedRealtime()
            // Con GPS reciente, ignoramos la ubicación aproximada de la red
            else if (SystemClock.elapsedRealtime() - lastGpsTime < 10_000) return
            location.value = loc
        }
        override fun onProviderEnabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) gpsEnabled.value = true
        }
        override fun onProviderDisabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) gpsEnabled.value = false
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val gnss = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            satellites.value = (0 until status.satelliteCount).map {
                Sat(
                    svid = status.getSvid(it),
                    constellation = status.getConstellationType(it),
                    azimuth = status.getAzimuthDegrees(it),
                    elevation = status.getElevationDegrees(it),
                    cn0 = status.getCn0DbHz(it),
                    used = status.usedInFix(it),
                )
            }
        }
    }

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun start(ctx: Context, owner: String) {
        // Sin permiso no se registra el dueño: si no, al dar el permiso después
        // el GPS ya no arrancaría (habría un "dueño" pero ningún listener)
        if (!hasPermission(ctx)) return
        val wasIdle = owners.isEmpty()
        owners.add(owner)
        if (!wasIdle) return
        val m = ctx.applicationContext.getSystemService(LocationManager::class.java)
        lm = m
        gpsEnabled.value = m.isProviderEnabled(LocationManager.GPS_PROVIDER)
        runCatching {
            if (location.value == null) {
                (m.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: m.getLastKnownLocation(LocationManager.NETWORK_PROVIDER))?.let { location.value = it }
            }
        }
        runCatching { m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper()) }
        runCatching {
            if (m.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 0f, listener, Looper.getMainLooper())
            }
        }
        runCatching { m.registerGnssStatusCallback(gnss, main) }
    }

    fun stop(owner: String) {
        owners.remove(owner)
        if (owners.isNotEmpty()) return
        lm?.let { m ->
            m.removeUpdates(listener)
            runCatching { m.unregisterGnssStatusCallback(gnss) }
        }
        lm = null
    }

    /** Velocidad actual en km/h (0 si no hay dato). */
    fun speedKmh(): Float {
        val l = location.value ?: return 0f
        if (l.provider != LocationManager.GPS_PROVIDER || !l.hasSpeed()) return 0f
        if (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos > 4_000_000_000L) return 0f
        return l.speed * 3.6f
    }
}
