package mx.cristopher.motodeck

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Servicio en primer plano mientras se graba un viaje: sigue grabando aunque
 * cambies de app o se apague la pantalla. Muestra una notificación fija.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            TripRecorder.stop()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        createChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification("Grabando viaje…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )

        LocationHub.start(this, "rec")
        LeanMeter.start(this, "rec")
        TripRecorder.start(this)

        scope.launch {
            LocationHub.location.collect { loc -> loc?.let { TripRecorder.onLocation(it) } }
        }
        // Actualiza la notificación con distancia y velocidad
        scope.launch {
            TripRecorder.current.combine(LocationHub.location) { s, _ -> s }.collect { s ->
                if (s == null) return@collect
                val txt = String.format(
                    Locale.US, "%.2f km · %d min · máx %.0f km/h",
                    s.distanceM / 1000, s.durationS / 60, s.maxKmh,
                )
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(txt))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        TripRecorder.stop()
        LocationHub.stop("rec")
        LeanMeter.stop("rec")
        super.onDestroy()
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Grabación de viajes", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("● REC MotoDeck")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "Detener", stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "rec"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "stop"

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, RecordingService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, RecordingService::class.java).setAction(ACTION_STOP))
        }
    }
}
