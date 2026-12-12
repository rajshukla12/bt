package com.smartswitch.btcontrol

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One controllable load (light / fan / socket). Every command is user-editable. */
data class SwitchItem(
    var name: String,
    var type: String,          // "light" | "fan" | "socket"
    var onCmd: String,
    var offCmd: String,
    var speedCmds: String = "", // fan only: comma separated, e.g. "1,2,3,4,5" -> speed 1..5
    var state: Boolean = false,
    var speed: Int = 0
) {
    fun speedList(): List<String> =
        speedCmds.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("type", type)
        .put("on", onCmd).put("off", offCmd)
        .put("speeds", speedCmds)
        .put("state", state).put("speed", speed)

    companion object {
        fun fromJson(o: JSONObject) = SwitchItem(
            o.optString("name", "Switch"),
            o.optString("type", "light"),
            o.optString("on", ""),
            o.optString("off", ""),
            o.optString("speeds", ""),
            o.optBoolean("state", false),
            o.optInt("speed", 0)
        )
    }
}

object Config {
    private const val PREF = "bt_control"

    fun defaults() = mutableListOf(
        SwitchItem("Light 1", "light", "A", "a"),
        SwitchItem("Light 2", "light", "B", "b"),
        SwitchItem("Light 3", "light", "C", "c"),
        SwitchItem("Fan", "fan", "D", "d", "1,2,3,4,5")
    )

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun loadItems(ctx: Context): MutableList<SwitchItem> {
        val raw = p(ctx).getString("items", null) ?: return defaults()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { SwitchItem.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            defaults()
        }
    }

    fun saveItems(ctx: Context, items: List<SwitchItem>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        p(ctx).edit().putString("items", arr.toString()).apply()
    }

    // ---- global settings ----
    /** "none" | "n" | "rn" */
    fun terminator(ctx: Context) = p(ctx).getString("terminator", "n") ?: "n"
    fun terminatorChars(ctx: Context) = when (terminator(ctx)) {
        "n" -> "\n"; "rn" -> "\r\n"; else -> ""
    }
    fun allOnCmd(ctx: Context) = p(ctx).getString("all_on", "") ?: ""
    fun allOffCmd(ctx: Context) = p(ctx).getString("all_off", "") ?: ""
    fun statusCmd(ctx: Context) = p(ctx).getString("status_cmd", "?") ?: "?"
    fun autoReconnect(ctx: Context) = p(ctx).getBoolean("auto_reconnect", true)
    fun vibrate(ctx: Context) = p(ctx).getBoolean("vibrate", true)
    fun showTerminal(ctx: Context) = p(ctx).getBoolean("terminal", false)
    fun lastAddress(ctx: Context) = p(ctx).getString("last_addr", null)
    fun lastName(ctx: Context) = p(ctx).getString("last_name", null)

    fun saveGlobal(
        ctx: Context, terminator: String, allOn: String, allOff: String, status: String,
        autoReconnect: Boolean, vibrate: Boolean, terminal: Boolean
    ) {
        p(ctx).edit()
            .putString("terminator", terminator)
            .putString("all_on", allOn)
            .putString("all_off", allOff)
            .putString("status_cmd", status)
            .putBoolean("auto_reconnect", autoReconnect)
            .putBoolean("vibrate", vibrate)
            .putBoolean("terminal", terminal)
            .apply()
    }

    fun saveLastDevice(ctx: Context, address: String, name: String) {
        p(ctx).edit().putString("last_addr", address).putString("last_name", name).apply()
    }

    /** Resets switches + settings, keeps the last connected device */
    fun resetAll(ctx: Context) {
        val addr = lastAddress(ctx); val name = lastName(ctx)
        p(ctx).edit().clear().apply()
        if (addr != null) saveLastDevice(ctx, addr, name ?: addr)
    }
}
