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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Servicio en primer plano para lo que debe seguir aunque cambies de app o apagues
 * la pantalla: avisos de manejo (topes, lluvia, descanso), grabar el viaje y compartirlo
 * en vivo. Se apaga solo cuando ninguno está activo.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collector: Job? = null
    private var started = false
    private var ride = false
    private var fgType = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) {
            started = true
            isRunning = true
            createChannel()
            goForeground()
            LocationHub.start(this, "service")
            LeanMeter.start(this, "service")
            collector = scope.launch {
                LocationHub.location.collect { loc ->
                    if (loc == null) return@collect
                    TripRecorder.onLocation(loc)
                    LiveShare.onLocation(this@RecordingService, loc)
                    refresh()
                }
            }
        }

        if (started && wantedType() != fgType) goForeground() // activaste o quitaste "Oye Moto"
        when (intent?.action) {
            ACTION_START_RIDE -> if (!ride) { ride = true; RideBrain.start(this, "service") }
            ACTION_STOP_RIDE -> if (ride) { ride = false; RideBrain.stop("service") }
            ACTION_START_REC -> TripRecorder.start(this)
            ACTION_STOP_REC -> TripRecorder.stop()
            ACTION_START_SHARE -> Unit // LiveShare.begin() ya creó el canal desde la pantalla
            ACTION_STOP_SHARE -> LiveShare.stop()
        }
        refresh()
        return START_NOT_STICKY
    }

    /** Micrófono incluido si "Oye Moto" está activado: así escucha con la pantalla apagada. */
    private fun wantedType(): Int {
        var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (Prefs.wakeWord(this) && Assistant.hasMicPermission(this)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return t
    }

    private fun goForeground() {
        val want = wantedType()
        val ok = runCatching { ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), want) }.isSuccess
        fgType = if (ok) want else ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (!ok) ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), fgType)
    }

    /** Actualiza la notificación o se apaga si ya no hay nada activo. */
    private fun refresh() {
        if (!ride && !TripRecorder.recording.value && !LiveShare.active.value) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    override fun onDestroy() {
        isRunning = false
        collector?.cancel()
        scope.cancel()
        TripRecorder.stop()
        LiveShare.stop()
        if (ride) { ride = false; RideBrain.stop("service") }
        LocationHub.stop("service")
        LeanMeter.stop("service")
        super.onDestroy()
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "MotoDeck activo (avisos, grabación y viaje en vivo)", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val rec = TripRecorder.recording.value
        val live = LiveShare.active.value
        val s = TripRecorder.current.value
        val title = listOfNotNull(if (rec) "● REC" else null, if (live) "📡 En vivo" else null)
            .joinToString(" · ").ifEmpty { "MotoDeck" }
        val text = if (rec && s != null) String.format(
            Locale.US, "%.2f km · %d min · máx %.0f km/h", s.distanceM / 1000, s.durationS / 60, s.maxKmh,
        ) else if (live) "Compartiendo ubicación (${LiveShare.sentCount.value} envíos)"
        else if (ride) "Avisos de topes, lluvia y descanso activos" else ""

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (rec) b.addAction(android.R.drawable.ic_media_pause, "Detener grabación", action(ACTION_STOP_REC, 1))
        if (live) b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dejar de compartir", action(ACTION_STOP_SHARE, 2))
        if (ride && !rec && !live) b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Apagar avisos", action(ACTION_STOP_RIDE, 3))
        return b.build()
    }

    private fun action(a: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, RecordingService::class.java).setAction(a),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val CHANNEL = "rec"
        private const val NOTIF_ID = 42
        const val ACTION_START_REC = "start_rec"
        const val ACTION_STOP_REC = "stop_rec"
        const val ACTION_START_SHARE = "start_share"
        const val ACTION_STOP_SHARE = "stop_share"
        const val ACTION_START_RIDE = "start_ride"
        const val ACTION_STOP_RIDE = "stop_ride"

        /** Si el servicio está vivo (para no despertarlo solo para apagarlo). */
        @Volatile private var isRunning = false

        private fun send(ctx: Context, action: String) {
            val isStart = action == ACTION_START_REC || action == ACTION_START_SHARE || action == ACTION_START_RIDE
            if (!isStart && !isRunning) return
            val i = Intent(ctx, RecordingService::class.java).setAction(action)
            // Si ya está vivo basta startService (funciona aunque la app esté en segundo plano)
            if (isStart && !isRunning) ContextCompat.startForegroundService(ctx, i)
            else ctx.startService(i)
        }

        fun start(ctx: Context) = send(ctx, ACTION_START_REC)
        fun stop(ctx: Context) = send(ctx, ACTION_STOP_REC)
        fun startShare(ctx: Context) = send(ctx, ACTION_START_SHARE)
        fun stopShare(ctx: Context) = send(ctx, ACTION_STOP_SHARE)
        fun startRide(ctx: Context) = send(ctx, ACTION_START_RIDE)
        fun stopRide(ctx: Context) = send(ctx, ACTION_STOP_RIDE)
        /** Vuelve a revisar si debe usar el micrófono (al cambiar "Oye Moto"). */
        fun refreshType(ctx: Context) { if (isRunning) ctx.startService(Intent(ctx, RecordingService::class.java)) }
    }
}
