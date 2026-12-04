package dev.phonemirror.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A phone the user has successfully connected to before. */
data class SavedDevice(
    val host: String,
    val port: Int,
    val name: String,
    val lastSeen: Long
) {
    val displayName: String
        get() = if (name.isBlank() || name == host) "$host:$port" else "$name · $host:$port"
}

/** Encoded video settings sent to the scrcpy server. */
data class VideoSettings(
    val preset: String,
    val maxSize: Int,
    val maxFps: Int,
    val bitRate: Int
) {
    val title: String
        get() = when (preset) {
            AppPrefs.PRESET_LOW -> "Low"
            AppPrefs.PRESET_MEDIUM -> "Medium"
            AppPrefs.PRESET_HIGH -> "High"
            AppPrefs.PRESET_CUSTOM -> "Custom"
            else -> "Medium"
        }

    val summary: String
        get() {
            val size = if (maxSize > 0) "${maxSize}px" else "native"
            val mbps = String.format(Locale.US, "%.1f", bitRate / 1_000_000.0)
            return "$size · $maxFps fps · $mbps Mbps"
        }
}

object AppPrefs {
    const val PRESET_LOW = "low"
    const val PRESET_MEDIUM = "medium"
    const val PRESET_HIGH = "high"
    const val PRESET_CUSTOM = "custom"

    const val VIEW_AUTO = "auto"
    const val VIEW_LANDSCAPE = "landscape"
    const val VIEW_MATCH = "match"

    private const val FILE = "settings"
    private const val KEY_VIDEO_PRESET = "video_preset"
    private const val KEY_VIDEO_MAX_SIZE = "video_max_size"
    private const val KEY_VIDEO_MAX_FPS = "video_max_fps"
    private const val KEY_VIDEO_BIT_RATE = "video_bit_rate"
    private const val KEY_SAVED_DEVICES = "saved_devices"
    private const val KEY_VIEW_MODE = "view_mode"
    private const val MAX_SAVED_DEVICES = 8

    val low = VideoSettings(PRESET_LOW, 720, 15, 2_000_000)
    val medium = VideoSettings(PRESET_MEDIUM, 1280, 30, 8_000_000)
    val high = VideoSettings(PRESET_HIGH, 1920, 60, 16_000_000)

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun videoSettings(context: Context): VideoSettings {
        val p = prefs(context)
        val preset = p.getString(KEY_VIDEO_PRESET, PRESET_MEDIUM) ?: PRESET_MEDIUM
        if (preset == PRESET_CUSTOM) {
            return VideoSettings(
                PRESET_CUSTOM,
                p.getInt(KEY_VIDEO_MAX_SIZE, medium.maxSize),
                p.getInt(KEY_VIDEO_MAX_FPS, medium.maxFps),
                p.getInt(KEY_VIDEO_BIT_RATE, medium.bitRate)
            )
        }
        return presetFor(preset) ?: medium
    }

    fun setVideoPreset(context: Context, preset: String) {
        val settings = presetFor(preset) ?: medium
        prefs(context).edit()
            .putString(KEY_VIDEO_PRESET, settings.preset)
            .putInt(KEY_VIDEO_MAX_SIZE, settings.maxSize)
            .putInt(KEY_VIDEO_MAX_FPS, settings.maxFps)
            .putInt(KEY_VIDEO_BIT_RATE, settings.bitRate)
            .apply()
    }

    fun setCustomVideo(context: Context, maxSize: Int, maxFps: Int, bitRate: Int) {
        prefs(context).edit()
            .putString(KEY_VIDEO_PRESET, PRESET_CUSTOM)
            .putInt(KEY_VIDEO_MAX_SIZE, maxSize)
            .putInt(KEY_VIDEO_MAX_FPS, maxFps)
            .putInt(KEY_VIDEO_BIT_RATE, bitRate)
            .apply()
    }

    fun presetFor(key: String): VideoSettings? = when (key) {
        PRESET_LOW -> low
        PRESET_MEDIUM -> medium
        PRESET_HIGH -> high
        else -> null
    }

    // ---- Saved devices ----

    fun savedDevices(context: Context): List<SavedDevice> {
        val raw = prefs(context).getString(KEY_SAVED_DEVICES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val host = item.optString("host").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val port = item.optInt("port", -1)
                if (port !in 1..65535) return@mapNotNull null
                SavedDevice(
                    host = host,
                    port = port,
                    name = item.optString("name", host),
                    lastSeen = item.optLong("last_seen", 0L)
                )
            }.sortedByDescending { it.lastSeen }
        }.getOrDefault(emptyList())
    }

    fun rememberDevice(context: Context, host: String, port: Int, name: String) {
        if (host.isBlank() || port !in 1..65535) return
        val updated = listOf(
            SavedDevice(host, port, name.ifBlank { host }, System.currentTimeMillis())
        ) + savedDevices(context).filterNot { it.host == host }
        val array = JSONArray()
        updated.take(MAX_SAVED_DEVICES).forEach { device ->
            array.put(
                JSONObject()
                    .put("host", device.host)
                    .put("port", device.port)
                    .put("name", device.name)
                    .put("last_seen", device.lastSeen)
            )
        }
        prefs(context).edit().putString(KEY_SAVED_DEVICES, array.toString()).apply()
    }

    fun forgetDevice(context: Context, host: String, port: Int) {
        val array = JSONArray()
        savedDevices(context)
            .filterNot { it.host == host && it.port == port }
            .forEach { device ->
                array.put(
                    JSONObject()
                        .put("host", device.host)
                        .put("port", device.port)
                        .put("name", device.name)
                        .put("last_seen", device.lastSeen)
                )
            }
        prefs(context).edit().putString(KEY_SAVED_DEVICES, array.toString()).apply()
    }

    // ---- View mode ----

    fun viewMode(context: Context): String {
        return prefs(context).getString(KEY_VIEW_MODE, VIEW_AUTO) ?: VIEW_AUTO
    }

    fun setViewMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_VIEW_MODE, mode).apply()
    }
}
