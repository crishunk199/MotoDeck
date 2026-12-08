package mx.cristopher.motodeck

import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RideState.init(this)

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
                    else -> DeckScreen(
                        onOpenSettings = { screen = "settings" },
                        onOpenTelemetry = { screen = "telemetry" },
                    )
                }
            }
        }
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
