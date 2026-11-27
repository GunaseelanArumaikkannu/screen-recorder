package com.guna.screenrecorder.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Resolution(val label: String, val shortSide: Int?) {
    P480("480p", 480),
    P720("720p", 720),
    P1080("1080p", 1080),
    FULL("Full", null),
}

enum class Quality(val label: String, val bitrate: Int?, val hint: String) {
    AUTO("Auto", null, "Picks a bitrate to suit the resolution and frame rate."),
    LOW("Low", 4_000_000, "4 Mbps: small files, fine for talking over slides."),
    MEDIUM("Medium", 8_000_000, "8 Mbps: sharp for most apps."),
    HIGH("High", 16_000_000, "16 Mbps: best for games and fast motion; big files."),
}

data class RecordingSettings(
    val resolution: Resolution = Resolution.P1080,
    val fps: Int = 30,
    val quality: Quality = Quality.AUTO,
    val mic: Boolean = false,
    val phoneSound: Boolean = true,
    val floatingButton: Boolean = true,
) {
    val wantsSound: Boolean get() = mic || phoneSound

    val summary: String
        get() {
            val sound = when {
                mic && phoneSound -> "mic + phone sound"
                mic -> "microphone"
                phoneSound -> "phone sound"
                else -> "no sound"
            }
            return "${resolution.label} · $fps fps · $sound"
        }
}

/** The recording settings, kept in SharedPreferences and shared by the app and the service. */
object SettingsStore {
    private const val PREFS = "recording_settings"
    private var state: MutableStateFlow<RecordingSettings>? = null

    fun settings(context: Context): StateFlow<RecordingSettings> = flow(context).asStateFlow()

    fun update(context: Context, change: (RecordingSettings) -> RecordingSettings) {
        val flow = flow(context)
        val updated = change(flow.value)
        save(context, updated)
        flow.value = updated
    }

    @Synchronized
    private fun flow(context: Context): MutableStateFlow<RecordingSettings> =
        state ?: MutableStateFlow(load(context)).also { state = it }

    private fun load(context: Context): RecordingSettings {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val defaults = RecordingSettings()
        return RecordingSettings(
            resolution = enumOrDefault(prefs.getString("resolution", null), defaults.resolution),
            fps = prefs.getInt("fps", defaults.fps).takeIf { it == 30 || it == 60 } ?: defaults.fps,
            quality = enumOrDefault(prefs.getString("quality", null), defaults.quality),
            mic = prefs.getBoolean("mic", defaults.mic),
            phoneSound = prefs.getBoolean("phone_sound", defaults.phoneSound),
            floatingButton = prefs.getBoolean("floating_button", defaults.floatingButton),
        )
    }

    private fun save(context: Context, settings: RecordingSettings) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("resolution", settings.resolution.name)
            .putInt("fps", settings.fps)
            .putString("quality", settings.quality.name)
            .putBoolean("mic", settings.mic)
            .putBoolean("phone_sound", settings.phoneSound)
            .putBoolean("floating_button", settings.floatingButton)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}
