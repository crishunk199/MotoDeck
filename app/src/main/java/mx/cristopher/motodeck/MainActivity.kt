package mx.cristopher.motodeck

import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RideState.init(this)
        RideState.sessionActive.value = true
        Speaker.init(this)

        // Pantalla siempre prendida y visible aunque el cel esté bloqueado
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) setShowWhenLocked(true)

        setContent {
            MotoDeckTheme {
                var screen by remember { mutableStateOf("deck") }
                BackHandler(enabled = screen != "deck") { screen = "deck" }
                when (screen) {
                    "settings" -> SettingsScreen(onBack = { screen = "deck" })
                    "telemetry" -> TelemetryScreen(onBack = { screen = "deck" })
                    "nearby" -> NearbyScreen(onBack = { screen = "deck" })
                    "radio" -> RadioScreen(onBack = { screen = "deck" })
                    else -> DeckScreen(
                        onOpenSettings = { screen = "settings" },
                        onOpenTelemetry = { screen = "telemetry" },
                        onOpenNearby = { screen = "nearby" },
                        onOpenRadio = { screen = "radio" },
                        onExit = { exitApp() },
                    )
                }

                // Modo noche: pantalla más tenue dentro de la app
                val night by NightMode.isNight.collectAsState()
                LaunchedEffect(night) {
                    window.attributes = window.attributes.apply {
                        screenBrightness = if (night) 0.25f
                        else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                }
            }
        }
    }

    /** Cierra todo: guarda la grabación, deja de compartir, deja de hablar y sale. */
    private fun exitApp() {
        RideState.sessionActive.value = false
        Assistant.cancel()
        if (TripRecorder.recording.value) RecordingService.stop(this)
        if (LiveShare.active.value) RecordingService.stopShare(this)
        RecordingService.stopRide(this)
        Radio.turnOff(this)
        RideState.controller?.transportControls?.pause()
        finishAndRemoveTask()
    }

    override fun onStart() {
        super.onStart()
        RideBrain.start(this, "ui")
        // Avisos con la pantalla apagada o en otra app: servicio en primer plano
        if (Prefs.backgroundAlerts(this) && LocationHub.hasPermission(this)) {
            runCatching { RecordingService.startRide(this) }
        }
    }

    override fun onStop() {
        RideBrain.stop("ui")
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val granted = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        RideState.hasNotificationAccess.value = granted
        // Si hay permiso pero ColorOS mató el servicio, lo reconectamos
        if (granted && !RideState.listenerConnected.value) {
            NotificationListenerService.requestRebind(
                ComponentName(this, RideNotificationService::class.java)
            )
        }
    }
}
