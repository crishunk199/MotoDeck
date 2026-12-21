package mx.cristopher.motodeck

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent

/** Acciones de los botones de música. */
object MediaActions {

    /** [forcePlay]: solo reproducir (para el asistente: "pon música" nunca pausa). */
    fun playPause(ctx: Context, forcePlay: Boolean = false) {
        if (Radio.on.value) { if (!forcePlay) Radio.turnOff(ctx); return }
        val c = RideState.controller
        if (c == null) {
            // No hay reproductor activo: mandamos la tecla "play" como unos audífonos.
            // Normalmente esto reanuda Spotify donde se quedó.
            mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
            return
        }
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) { if (!forcePlay) c.transportControls.pause() }
        else c.transportControls.play()
    }

    fun pause(ctx: Context) {
        if (Radio.on.value) { Radio.turnOff(ctx); return }
        RideState.controller?.transportControls?.pause() ?: mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE)
    }

    fun next(ctx: Context) {
        if (Radio.on.value) { Radio.seek(ctx, true); return }
        RideState.controller?.transportControls?.skipToNext() ?: mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
    }

    fun previous(ctx: Context) {
        if (Radio.on.value) { Radio.seek(ctx, false); return }
        RideState.controller?.transportControls?.skipToPrevious() ?: mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    fun volume(ctx: Context, up: Boolean) {
        val audio = ctx.getSystemService(AudioManager::class.java)
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI,
        )
    }

    private fun mediaKey(ctx: Context, code: Int) {
        val audio = ctx.getSystemService(AudioManager::class.java)
        val t = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    /**
     * Pone una playlist. Acepta links tipo
     *   https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=...
     * o spotify:playlist:37i9dQZF1DXcBWIGoYBM5M
     * Devuelve false si no hay link configurado.
     */
    fun playPlaylist(ctx: Context, link: String): Boolean {
        val uri = toSpotifyUri(link) ?: return false
        Radio.turnOff(ctx)
        val c = RideState.controller

        // 1) Si Spotify está activo y acepta "reproducir esta URI", sin salir de la app
        if (c != null && c.packageName == Prefs.SPOTIFY) {
            val actions = c.playbackState?.actions ?: 0L
            if ((actions and PlaybackState.ACTION_PLAY_FROM_URI) != 0L) {
                c.transportControls.playFromUri(Uri.parse(uri), null)
                return true
            }
        }

        // 2) Si no, abrimos la playlist en Spotify (puede que tengas que darle play una vez)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            .setPackage(Prefs.SPOTIFY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            openSpotify(ctx)
        }
        return true
    }

    /** Abre la app que está sonando (o Spotify si no hay ninguna). */
    fun openPlayer(ctx: Context) {
        val pkg = RideState.controller?.packageName
        val launch = pkg?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else openSpotify(ctx)
    }

    fun openSpotify(ctx: Context) {
        val launch = ctx.packageManager.getLaunchIntentForPackage(Prefs.SPOTIFY)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Prefs.SPOTIFY}"))
        ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun toSpotifyUri(link: String): String? {
        val s = link.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("spotify:")) return s
        // https://open.spotify.com/intl-es/playlist/ID?si=xxx  ->  spotify:playlist:ID
        val regex = Regex("open\\.spotify\\.com/(?:intl-[a-zA-Z-]+/)?(playlist|album|artist|track)/([A-Za-z0-9]+)")
        val m = regex.find(s) ?: return null
        return "spotify:${m.groupValues[1]}:${m.groupValues[2]}"
    }
}
