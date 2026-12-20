package mx.cristopher.motodeck

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Coordinador: reparte cada posición del GPS a los módulos de avisos (topes, descanso,
 * lluvia, modo noche).
 *
 * Lo pueden pedir varios "dueños": la pantalla ("ui") mientras está visible y el servicio
 * en primer plano ("service") para que los avisos sigan con la pantalla apagada o en otra
 * app. Se apaga cuando ya nadie lo usa. Todo se llama desde el hilo principal.
 */
object RideBrain {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val owners = mutableSetOf<String>()
    private var job: Job? = null
    private var lastSunMs = 0L

    val running get() = job != null

    fun start(context: Context, owner: String) {
        owners.add(owner)
        if (job != null) return
        val ctx = context.applicationContext
        Speaker.init(ctx)
        Bumps.init(ctx)
        Pois.init(ctx)
        NightMode.enabled.value = Prefs.nightAuto(ctx)
        NightMode.updateSun()
        NightMode.start(ctx)
        LeanMeter.start(ctx, "brain") // sensores para detectar topes
        // GPS propio: así los avisos siguen aunque estés en Ajustes o en "Cerca de mí"
        LocationHub.start(ctx, "brain")

        job = scope.launch {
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
    fun onLocationPermission(ctx: Context) {
        if (job != null) LocationHub.start(ctx, "brain")
    }

    fun stop(owner: String) {
        owners.remove(owner)
        if (owners.isNotEmpty() || job == null) return
        LocationHub.stop("brain")
        job?.cancel()
        job = null
        NightMode.stop()
        LeanMeter.stop("brain")
    }
}
