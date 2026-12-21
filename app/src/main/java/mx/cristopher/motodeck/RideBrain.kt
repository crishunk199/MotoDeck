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
        WakeWord.start(ctx) // "Oye Moto" (si está activado)

        job = scope.launch {
            launch { Roads.init(ctx) }
            LocationHub.location.collect { loc ->
                if (loc == null) return@collect
                Roads.onLocation(loc)        // primero: ¿en qué calle voy?
                Bumps.onLocation(ctx, loc)   // luego: topes de ESA calle
                RestReminder.onLocation(ctx, loc)
                autoRecord(ctx, loc)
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
        WakeWord.stop()
    }

    // ------------------------------------------------------------------ grabar solo

    private var fastSinceMs = 0L
    private var stoppedSinceMs = 0L
    private var autoStarted = false

    /** Arranca a grabar tras ~1 min a más de 20 km/h; guarda tras 10 min parado. */
    private fun autoRecord(ctx: Context, loc: android.location.Location) {
        val now = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        val rec = TripRecorder.recording.value
        if (!rec) {
            autoStarted = false
            stoppedSinceMs = 0
            if (!Prefs.autoRecord(ctx) || kmh < 20) { fastSinceMs = 0; return }
            if (fastSinceMs == 0L) fastSinceMs = now
            if (now - fastSinceMs >= 60_000) {
                fastSinceMs = 0
                autoStarted = true
                runCatching { RecordingService.start(ctx) }
                    .onSuccess { if (Prefs.voiceAlerts(ctx)) Speaker.say("Empecé a grabar el viaje") }
                    .onFailure { autoStarted = false }
            }
            return
        }
        if (!autoStarted) return // lo empezaste tú: lo paras tú
        if (kmh > 5) { stoppedSinceMs = 0; return }
        if (stoppedSinceMs == 0L) stoppedSinceMs = now
        if (now - stoppedSinceMs >= 10 * 60_000) {
            stoppedSinceMs = 0
            autoStarted = false
            val km = (TripRecorder.current.value?.distanceM ?: 0.0) / 1000
            RecordingService.stop(ctx)
            if (Prefs.voiceAlerts(ctx)) Speaker.say(String.format(java.util.Locale.US, "Viaje guardado: %.1f kilómetros", km))
        }
    }
}
