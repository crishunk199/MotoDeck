package mx.cristopher.motodeck

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Coordinador: mientras la app está abierta, reparte cada posición del GPS a los
 * módulos de avisos (topes, descanso, lluvia, modo noche).
 */
object RideBrain {
    private var job: Job? = null
    private var lastSunMs = 0L

    fun start(activity: ComponentActivity) {
        if (job != null) return
        val ctx = activity.applicationContext
        Speaker.init(ctx)
        Bumps.init(ctx)
        Pois.init(ctx)
        NightMode.enabled.value = Prefs.nightAuto(ctx)
        NightMode.updateSun()
        NightMode.start(ctx)
        LeanMeter.start(ctx, "brain") // sensores para detectar topes
        // GPS propio: así los avisos siguen aunque estés en Ajustes o en "Cerca de mí"
        LocationHub.start(ctx, "brain")

        job = activity.lifecycleScope.launch {
            launch { Roads.init(ctx) }
            LocationHub.location.collect { loc ->
                if (loc == null) return@collect
                Roads.onLocation(loc)        // primero: ¿en qué calle voy?
                Bumps.onLocation(ctx, loc)   // luego: topes de ESA calle
                RestReminder.onLocation(ctx, loc)
                val now = System.currentTimeMillis()
                if (now - lastSunMs > 10 * 60_000) {
                    lastSunMs = now
                    NightMode.updateSun(loc.latitude, loc.longitude)
                }
                launch { Weather.refreshIfDue(ctx, loc) }
            }
        }
    }

    /** Llamar cuando el usuario acaba de dar el permiso de ubicación. */
    fun onLocationPermission(ctx: android.content.Context) {
        if (job != null) LocationHub.start(ctx, "brain")
    }

    fun stop() {
        LocationHub.stop("brain")
        job?.cancel()
        job = null
        NightMode.stop()
        LeanMeter.stop("brain")
    }
}
