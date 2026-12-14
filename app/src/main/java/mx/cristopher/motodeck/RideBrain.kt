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

    fun stop() {
        job?.cancel()
        job = null
        NightMode.stop()
        LeanMeter.stop("brain")
    }
}
