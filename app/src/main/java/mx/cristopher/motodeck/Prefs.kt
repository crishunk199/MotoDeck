package mx.cristopher.motodeck

import android.content.Context
import android.content.SharedPreferences

/** Ajustes guardados en el teléfono. */
object Prefs {
    const val SPOTIFY = "com.spotify.music"

    /** Apps de mensajería comunes: paquete -> nombre bonito. */
    val KNOWN_APPS = linkedMapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "com.google.android.apps.messaging" to "Mensajes de Google",
        "com.android.mms" to "Mensajes (Oppo)",
        "com.facebook.orca" to "Messenger",
        "com.instagram.android" to "Instagram",
        "com.google.android.gm" to "Gmail",
    )

    private val DEFAULT_ENABLED = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.google.android.apps.messaging",
        "com.android.mms",
    )

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("motodeck", Context.MODE_PRIVATE)

    // --- Voz ---
    fun voiceMode(ctx: Context): VoiceMode =
        runCatching { VoiceMode.valueOf(sp(ctx).getString("voice", null) ?: "ANNOUNCE") }
            .getOrDefault(VoiceMode.ANNOUNCE)

    fun setVoiceMode(ctx: Context, mode: VoiceMode) {
        sp(ctx).edit().putString("voice", mode.name).apply()
        RideState.voiceMode.value = mode
    }

    // --- Filtro de apps ---
    fun allowAll(ctx: Context) = sp(ctx).getBoolean("allow_all", false)
    fun setAllowAll(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("allow_all", v).apply()

    fun enabledApps(ctx: Context): Set<String> =
        sp(ctx).getStringSet("apps", null)?.toSet() ?: DEFAULT_ENABLED

    fun setAppEnabled(ctx: Context, pkg: String, enabled: Boolean) {
        val current = enabledApps(ctx).toMutableSet()
        if (enabled) current.add(pkg) else current.remove(pkg)
        sp(ctx).edit().putStringSet("apps", current).apply()
    }

    fun isAllowed(ctx: Context, pkg: String): Boolean =
        allowAll(ctx) || pkg in enabledApps(ctx)

    // --- Mapa ---
    fun mapLight(ctx: Context) = sp(ctx).getBoolean("map_light", false)
    fun setMapLight(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean("map_light", v).apply()
        OfflineMap.lightStyle.value = v
    }

    // --- Estilo ---
    fun retro(ctx: Context) = sp(ctx).getBoolean("retro", false)
    fun setRetro(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean("retro", v).apply()
        Deck.retro = v
    }

    // --- Avisos de manejo ---
    private fun flag(ctx: Context, key: String, def: Boolean = true) = sp(ctx).getBoolean(key, def)
    private fun setFlag(ctx: Context, key: String, v: Boolean) = sp(ctx).edit().putBoolean(key, v).apply()

    fun voiceAlerts(ctx: Context) = flag(ctx, "alerts_voice")
    fun setVoiceAlerts(ctx: Context, v: Boolean) = setFlag(ctx, "alerts_voice", v)
    fun bumpAlerts(ctx: Context) = flag(ctx, "alerts_bump")
    fun setBumpAlerts(ctx: Context, v: Boolean) = setFlag(ctx, "alerts_bump", v)
    fun rainAlerts(ctx: Context) = flag(ctx, "alerts_rain")
    fun setRainAlerts(ctx: Context, v: Boolean) = setFlag(ctx, "alerts_rain", v)
    fun restAlerts(ctx: Context) = flag(ctx, "alerts_rest")
    fun setRestAlerts(ctx: Context, v: Boolean) = setFlag(ctx, "alerts_rest", v)
    /** Seguir avisando (topes, lluvia, descanso) con la pantalla apagada o en otra app. */
    fun backgroundAlerts(ctx: Context) = flag(ctx, "alerts_background")
    fun setBackgroundAlerts(ctx: Context, v: Boolean) = setFlag(ctx, "alerts_background", v)
    fun restMinutes(ctx: Context) = sp(ctx).getInt("rest_min", 90)
    fun setRestMinutes(ctx: Context, v: Int) = sp(ctx).edit().putInt("rest_min", v).apply()
    fun nightAuto(ctx: Context) = flag(ctx, "night_auto")
    fun setNightAuto(ctx: Context, v: Boolean) {
        setFlag(ctx, "night_auto", v)
        NightMode.enabled.value = v
        NightMode.recompute() // que se note al instante, sin esperar al sensor de luz
    }

    // --- Radio ---
    fun radioFreq(ctx: Context) = sp(ctx).getFloat("radio_freq", 96.5f)
    fun setRadioFreq(ctx: Context, v: Float) = sp(ctx).edit().putFloat("radio_freq", v).apply()
    fun radioHost(ctx: Context) = flag(ctx, "radio_host")
    fun setRadioHost(ctx: Context, v: Boolean) = setFlag(ctx, "radio_host", v)

    // --- Playlists (2 botones) ---
    fun playlistName(ctx: Context, slot: Int): String =
        sp(ctx).getString("pl_name_$slot", null) ?: "Playlist ${slot + 1}"

    fun playlistLink(ctx: Context, slot: Int): String =
        sp(ctx).getString("pl_link_$slot", "") ?: ""

    fun setPlaylist(ctx: Context, slot: Int, name: String, link: String) {
        sp(ctx).edit()
            .putString("pl_name_$slot", name)
            .putString("pl_link_$slot", link)
            .apply()
    }
}
