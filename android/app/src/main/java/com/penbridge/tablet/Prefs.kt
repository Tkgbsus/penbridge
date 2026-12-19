package com.penbridge.tablet

import com.penbridge.tablet.input.PressureCurve
import com.penbridge.tablet.protocol.Monitor
import com.penbridge.tablet.protocol.Proto
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.util.UUID

/** All user settings, stored in SharedPreferences. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("penbridge", Context.MODE_PRIVATE)

    private fun str(key: String, def: String) = sp.getString(key, def) ?: def
    private fun putStr(key: String, v: String) = sp.edit().putString(key, v).apply()
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun putBool(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()
    private fun float(key: String, def: Float) = sp.getFloat(key, def)
    private fun putFloat(key: String, v: Float) = sp.edit().putFloat(key, v).apply()
    private fun int(key: String, def: Int) = sp.getInt(key, def)
    private fun putInt(key: String, v: Int) = sp.edit().putInt(key, v).apply()

    /** Stable random id identifying this tablet to the PC (for pairing). */
    val deviceId: String
        get() {
            var id = sp.getString("deviceId", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                putStr("deviceId", id)
            }
            return id
        }

    private companion object {
        const val PAIRING_PREFIX = "pairing_"
        val connectionKeys = setOf("deviceId", "lastHost", "lastName", "lastPort", "lastMonitors", "firstRunDone")
    }

    fun resetSettings() {
        val editor = sp.edit()
        for (key in sp.all.keys) {
            if (key !in connectionKeys && !key.startsWith(PAIRING_PREFIX)) editor.remove(key)
        }
        editor.apply()
    }

    // Discovery names are supplied by the peer. Never look up credentials by
    // display name, including the legacy token_* entries used by older builds.
    fun tokenFor(ip: String, port: Int): String? = sp.getString("$PAIRING_PREFIX[$ip]:$port", null)
    fun setToken(ip: String, port: Int, token: String) = putStr("$PAIRING_PREFIX[$ip]:$port", token)

    // ---- Last connection ----
    var lastHost: String
        get() = str("lastHost", "")
        set(v) = putStr("lastHost", v)
    var lastName: String
        get() = str("lastName", "")
        set(v) = putStr("lastName", v)
    var lastPort: Int
        get() = int("lastPort", Proto.PORT)
        set(v) = putInt("lastPort", v)

    /** Monitors reported by the last PC, as JSON (for the settings screen). */
    var lastMonitorsJson: String
        get() = str("lastMonitors", "[]")
        set(v) = putStr("lastMonitors", v)

    fun lastMonitors(): List<Monitor> = try {
        val a = JSONArray(lastMonitorsJson)
        (0 until a.length()).map { Monitor.fromJson(a.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    // ---- Connection ----
    /** "auto" (UDP on Wi-Fi, TCP over USB/adb), "udp" or "tcp". */
    var transport: String
        get() = str("transport", "auto")
        set(v) = putStr("transport", v)
    /** "pen" = pressure-sensitive pen (Windows Ink / tablet), "mouse" = plain mouse. */
    var outputMode: String
        get() = str("outputMode", "pen")
        set(v) = putStr("outputMode", v)

    // ---- Area ----
    /** Index into the PC monitor list, -1 = whole desktop. */
    var monitor: Int
        get() = int("monitor", 0)
        set(v) = putInt("monitor", v)
    var keepAspect: Boolean
        get() = bool("keepAspect", true)
        set(v) = putBool("keepAspect", v)
    var customArea: Boolean
        get() = bool("customArea", false)
        set(v) = putBool("customArea", v)
    var areaX: Float
        get() = float("areaX", 0f)
        set(v) = putFloat("areaX", v)
    var areaY: Float
        get() = float("areaY", 0f)
        set(v) = putFloat("areaY", v)
    var areaW: Float
        get() = float("areaW", 1f)
        set(v) = putFloat("areaW", v)
    var areaH: Float
        get() = float("areaH", 1f)
        set(v) = putFloat("areaH", v)

    /** Normalized area inside the monitor: x, y, w, h. */
    fun area(): FloatArray {
        if (!customArea) return floatArrayOf(0f, 0f, 1f, 1f)
        val x = areaX.coerceIn(0f, 0.95f)
        val y = areaY.coerceIn(0f, 0.95f)
        val w = areaW.coerceIn(0.05f, 1f - x)
        val h = areaH.coerceIn(0.05f, 1f - y)
        return floatArrayOf(x, y, w, h)
    }

    // ---- Pen ----
    /** -100 (firm) .. +100 (soft). */
    var pressureSoftness: Int
        get() = int("pressureSoftness", 0)
        set(v) = putInt("pressureSoftness", v)
    /** Raw pressure treated as zero (dead zone), 0..0.5. */
    var pressureInMin: Float
        get() = float("pressureInMin", 0f)
        set(v) = putFloat("pressureInMin", v)
    /** Raw pressure that already gives full output, 0.3..1. */
    var pressureInMax: Float
        get() = float("pressureInMax", 1f)
        set(v) = putFloat("pressureInMax", v)
    /** Minimum output pressure while touching, 0..0.5. */
    var pressureOutMin: Float
        get() = float("pressureOutMin", 0f)
        set(v) = putFloat("pressureOutMin", v)
    /** Position smoothing 0 (off, lowest latency) .. 100. */
    var smoothing: Int
        get() = int("smoothing", 0)
        set(v) = putInt("smoothing", v)
    var hover: Boolean
        get() = bool("hover", true)
        set(v) = putBool("hover", v)
    /** S Pen side button: "barrel" (right click), "eraser", "none" or "key:<combo>". */
    var sideButton: String
        get() = str("sideButton", "barrel")
        set(v) = putStr("sideButton", v)

    fun pressureCurve() = PressureCurve.fromSettings(pressureSoftness, pressureInMin, pressureInMax, pressureOutMin)

    // ---- Fingers ----
    /** "gestures", "off" (pen only) or "touch" (forward as PC touch). */
    var fingerMode: String
        get() = str("fingerMode", "gestures")
        set(v) = putStr("fingerMode", v)
    var twoFingerTap: String
        get() = str("twoFingerTap", "ctrl+z")
        set(v) = putStr("twoFingerTap", v)
    var threeFingerTap: String
        get() = str("threeFingerTap", "ctrl+shift+z")
        set(v) = putStr("threeFingerTap", v)
    /** Modifier held while pinching: "ctrl", "alt" or "none". */
    var zoomModifier: String
        get() = str("zoomModifier", "ctrl")
        set(v) = putStr("zoomModifier", v)
    /** Scroll speed percentage, 25..300. */
    var scrollSpeed: Int
        get() = int("scrollSpeed", 100)
        set(v) = putInt("scrollSpeed", v)

    // ---- UI ----
    /** "left", "right" or "off". */
    var panelSide: String
        get() = str("panelSide", "left")
        set(v) = putStr("panelSide", v)
    /** "landscape", "reverseLandscape", "portrait", "reversePortrait", "auto". */
    var orientation: String
        get() = str("orientation", "landscape")
        set(v) = putStr("orientation", v)
    var ghostInk: Boolean
        get() = bool("ghostInk", true)
        set(v) = putBool("ghostInk", v)
    var showCursor: Boolean
        get() = bool("showCursor", true)
        set(v) = putBool("showCursor", v)
    var showStats: Boolean
        get() = bool("showStats", true)
        set(v) = putBool("showStats", v)

    var shortcutsJson: String
        get() = str("shortcuts", "")
        set(v) = putStr("shortcuts", v)

    fun shortcuts(): MutableList<Shortcut> {
        val j = shortcutsJson
        if (j.isNotEmpty()) {
            try {
                return Shortcut.listFromJson(j)
            } catch (_: Exception) {
            }
        }
        return Presets.get(Presets.DEFAULT).toMutableList()
    }

    fun saveShortcuts(list: List<Shortcut>) {
        shortcutsJson = Shortcut.listToJson(list)
    }

    var firstRunDone: Boolean
        get() = bool("firstRunDone", false)
        set(v) = putBool("firstRunDone", v)
}
