package com.penbridge.tablet

import org.json.JSONArray
import org.json.JSONObject

/**
 * A button of the shortcut panel ("ExpressKeys").
 * [keys] is a combo like "ctrl+z", or a special action starting with "@":
 *   @eraser  – toggle pen/eraser on the tablet
 *   @monitor – switch to the next PC monitor
 *   @mode    – toggle pen (pressure) / mouse output
 * [mode]: "tap" (press+release), "hold" (held while the finger is down),
 *         "toggle" (tap to press, tap again to release).
 */
data class Shortcut(val label: String, val keys: String, val mode: String = "tap") {
    fun toJson(): JSONObject = JSONObject().put("label", label).put("keys", keys).put("mode", mode)

    companion object {
        fun fromJson(o: JSONObject) = Shortcut(o.getString("label"), o.getString("keys"), o.optString("mode", "tap"))

        fun listFromJson(s: String): MutableList<Shortcut> {
            val a = JSONArray(s)
            return (0 until a.length()).map { fromJson(a.getJSONObject(it)) }.toMutableList()
        }

        fun listToJson(l: List<Shortcut>): String {
            val a = JSONArray()
            l.forEach { a.put(it.toJson()) }
            return a.toString()
        }
    }
}

object Presets {
    const val DEFAULT = "Universale"

    val names = listOf("Universale", "Photoshop", "Krita", "Clip Studio Paint", "Medibang / FireAlpaca", "Minimo")

    fun get(name: String): List<Shortcut> = when (name) {
        "Photoshop" -> listOf(
            Shortcut("Annulla", "ctrl+z"),
            Shortcut("Ripeti", "ctrl+shift+z"),
            Shortcut("Gomma\npenna", "@eraser", "toggle"),
            Shortcut("Pennello", "b"),
            Shortcut("Gomma", "e"),
            Shortcut("Mano", "space", "hold"),
            Shortcut("Conta-\ngocce", "alt", "hold"),
            Shortcut("Ruota\nvista", "r", "hold"),
            Shortcut("Dim −", "["),
            Shortcut("Dim +", "]"),
            Shortcut("Zoom +", "ctrl+plus"),
            Shortcut("Zoom −", "ctrl+-"),
            Shortcut("Adatta", "ctrl+0"),
            Shortcut("Ctrl", "ctrl", "hold"),
            Shortcut("Shift", "shift", "hold"),
            Shortcut("Salva", "ctrl+s"),
        )
        "Krita" -> listOf(
            Shortcut("Annulla", "ctrl+z"),
            Shortcut("Ripeti", "ctrl+shift+z"),
            Shortcut("Gomma\npenna", "@eraser", "toggle"),
            Shortcut("Pennello", "b"),
            Shortcut("Gomma\n(modo)", "e"),
            Shortcut("Mano", "space", "hold"),
            Shortcut("Conta-\ngocce", "ctrl", "hold"),
            Shortcut("Ruota\nvista", "shift+space", "hold"),
            Shortcut("Dim −", "["),
            Shortcut("Dim +", "]"),
            Shortcut("Zoom +", "plus"),
            Shortcut("Zoom −", "-"),
            Shortcut("Specchia", "m"),
            Shortcut("Shift", "shift", "hold"),
            Shortcut("Salva", "ctrl+s"),
        )
        "Clip Studio Paint" -> listOf(
            Shortcut("Annulla", "ctrl+z"),
            Shortcut("Ripeti", "ctrl+y"),
            Shortcut("Gomma\npenna", "@eraser", "toggle"),
            Shortcut("Penna", "p"),
            Shortcut("Gomma", "e"),
            Shortcut("Mano", "space", "hold"),
            Shortcut("Conta-\ngocce", "alt", "hold"),
            Shortcut("Ruota\nvista", "shift+space", "hold"),
            Shortcut("Dim −", "["),
            Shortcut("Dim +", "]"),
            Shortcut("Zoom +", "ctrl+plus"),
            Shortcut("Zoom −", "ctrl+-"),
            Shortcut("Ctrl", "ctrl", "hold"),
            Shortcut("Shift", "shift", "hold"),
            Shortcut("Salva", "ctrl+s"),
        )
        "Medibang / FireAlpaca" -> listOf(
            Shortcut("Annulla", "ctrl+z"),
            Shortcut("Ripeti", "ctrl+y"),
            Shortcut("Gomma\npenna", "@eraser", "toggle"),
            Shortcut("Pennello", "b"),
            Shortcut("Gomma", "e"),
            Shortcut("Mano", "space", "hold"),
            Shortcut("Conta-\ngocce", "alt", "hold"),
            Shortcut("Zoom +", "ctrl+plus"),
            Shortcut("Zoom −", "ctrl+-"),
            Shortcut("Ctrl", "ctrl", "hold"),
            Shortcut("Salva", "ctrl+s"),
        )
        "Minimo" -> listOf(
            Shortcut("Annulla", "ctrl+z"),
            Shortcut("Ripeti", "ctrl+shift+z"),
            Shortcut("Gomma\npenna", "@eraser", "toggle"),
            Shortcut("Mano", "space", "hold"),
        )
        else -> listOf(
            Shortcut("Annulla", "ctrl+z"),
            Shortcut("Ripeti", "ctrl+shift+z"),
            Shortcut("Gomma\npenna", "@eraser", "toggle"),
            Shortcut("Pennello", "b"),
            Shortcut("Gomma", "e"),
            Shortcut("Mano", "space", "hold"),
            Shortcut("Ctrl", "ctrl", "hold"),
            Shortcut("Alt", "alt", "hold"),
            Shortcut("Shift", "shift", "hold"),
            Shortcut("Dim −", "["),
            Shortcut("Dim +", "]"),
            Shortcut("Zoom +", "ctrl+plus"),
            Shortcut("Zoom −", "ctrl+-"),
            Shortcut("Schermo", "@monitor"),
            Shortcut("Salva", "ctrl+s"),
        )
    }
}
