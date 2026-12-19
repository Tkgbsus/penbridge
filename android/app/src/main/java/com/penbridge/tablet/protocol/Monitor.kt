package com.penbridge.tablet.protocol

import org.json.JSONObject

data class Monitor(val name: String, val x: Int, val y: Int, val w: Int, val h: Int, val primary: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("x", x).put("y", y)
        .put("w", w).put("h", h).put("primary", primary)

    companion object {
        fun fromJson(o: JSONObject) = Monitor(
            o.optString("name"), o.optInt("x"), o.optInt("y"),
            o.optInt("w", 1920), o.optInt("h", 1080), o.optBoolean("primary")
        )
    }
}
