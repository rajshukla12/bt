package com.smartswitch.btcontrol

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One controllable load (light / fan / socket). Every command is user-editable. */
data class SwitchItem(
    var name: String,
    var type: String,           // "light" | "fan" | "socket"
    var onCmd: String,
    var offCmd: String,
    var speedCmds: String = "", // fan only: comma separated, e.g. "1,2,3,4,5" -> speed 1..5
    var state: Boolean = false,
    var speed: Int = 0,
    var dimPrefix: String = "", // light dimmer: sends prefix + 0..100 (e.g. "BR1:70"). Empty = no dimmer
    var brightness: Int = 100,
    var watts: Int = 0          // for usage / electricity estimate
) {
    fun speedList(): List<String> =
        speedCmds.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("type", type)
        .put("on", onCmd).put("off", offCmd)
        .put("speeds", speedCmds)
        .put("state", state).put("speed", speed)
        .put("dim", dimPrefix).put("br", brightness).put("w", watts)

    companion object {
        fun fromJson(o: JSONObject) = SwitchItem(
            o.optString("name", "Switch"),
            o.optString("type", "light"),
            o.optString("on", ""),
            o.optString("off", ""),
            o.optString("speeds", ""),
            o.optBoolean("state", false),
            o.optInt("speed", 0),
            o.optString("dim", ""),
            o.optInt("br", 100),
            o.optInt("w", 0)
        )
    }
}

/** A scene = saved state of every device + optional RGB colour. */
data class Scene(val name: String, val states: List<SceneState>, val rgb: Int?) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        states.forEach {
            arr.put(JSONObject().put("i", it.index).put("on", it.on).put("sp", it.speed).put("br", it.brightness))
        }
        return JSONObject().put("name", name).put("states", arr).put("rgb", rgb ?: -1)
    }

    companion object {
        fun fromJson(o: JSONObject): Scene {
            val arr = o.optJSONArray("states") ?: JSONArray()
            val list = List(arr.length()) {
                val s = arr.getJSONObject(it)
                SceneState(s.optInt("i"), s.optBoolean("on"), s.optInt("sp", 0), s.optInt("br", 100))
            }
            val c = o.optInt("rgb", -1)
            return Scene(o.optString("name", "Scene"), list, if (c == -1) null else c)
        }
    }
}

data class SceneState(val index: Int, val on: Boolean, val speed: Int, val brightness: Int)

/** Daily schedule executed by the ESP32 (works even when phone is away). */
data class Schedule(
    val hour: Int, val minute: Int,
    val daysMask: Int,          // bit0 = Mon ... bit6 = Sun
    val itemIndex: Int,
    val action: String,         // "on" | "off" | "speedN"
    val command: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("h", hour).put("m", minute).put("d", daysMask)
        .put("i", itemIndex).put("a", action).put("c", command)

    companion object {
        fun fromJson(o: JSONObject) = Schedule(
            o.optInt("h"), o.optInt("m"), o.optInt("d", 127),
            o.optInt("i"), o.optString("a", "on"), o.optString("c", "")
        )
    }
}

object Config {
    private const val PREF = "bt_control"

    fun defaults() = mutableListOf(
        SwitchItem("Light 1", "light", "A", "a", dimPrefix = "BR1:", watts = 10),
        SwitchItem("Light 2", "light", "B", "b", dimPrefix = "BR2:", watts = 10),
        SwitchItem("Light 3", "light", "C", "c", dimPrefix = "BR3:", watts = 10),
        SwitchItem("Fan", "fan", "D", "d", "1,2,3,4,5", watts = 60)
    )

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    // ---- devices ----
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

    // ---- scenes ----
    fun defaultScenes(items: List<SwitchItem>): MutableList<Scene> {
        val lights = items.withIndex().filter { it.value.type == "light" }.map { it.index }
        val fan = items.indexOfFirst { it.type == "fan" }
        fun all(on: Boolean) = items.indices.map { SceneState(it, on, 0, 100) }
        val study = items.indices.map { i ->
            when {
                i == fan -> SceneState(i, true, 3, 100)
                lights.indexOf(i) in 0..1 -> SceneState(i, true, 0, 100)
                else -> SceneState(i, false, 0, 100)
            }
        }
        val sleep = items.indices.map { i ->
            if (i == fan) SceneState(i, true, 2, 100) else SceneState(i, false, 0, 100)
        }
        val party = items.indices.map { i -> SceneState(i, i != fan, 0, 100) }
        return mutableListOf(
            Scene("📚 Study", study, null),
            Scene("🌙 Sleep", sleep, 0x000033),
            Scene("🎉 Party", party, 0xFF00FF),
            Scene("⏻ All Off", all(false), 0x000000)
        )
    }

    fun loadScenes(ctx: Context, items: List<SwitchItem>): MutableList<Scene> {
        val raw = p(ctx).getString("scenes", null) ?: return defaultScenes(items)
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { Scene.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            defaultScenes(items)
        }
    }

    fun saveScenes(ctx: Context, scenes: List<Scene>) {
        val arr = JSONArray()
        scenes.forEach { arr.put(it.toJson()) }
        p(ctx).edit().putString("scenes", arr.toString()).apply()
    }

    // ---- schedules ----
    fun loadSchedules(ctx: Context): MutableList<Schedule> {
        val raw = p(ctx).getString("schedules", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { Schedule.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveSchedules(ctx: Context, list: List<Schedule>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        p(ctx).edit().putString("schedules", arr.toString()).apply()
    }

    // ---- RGB ----
    fun rgbEnabled(ctx: Context) = p(ctx).getBoolean("rgb_enabled", true)
    fun rgbOn(ctx: Context) = p(ctx).getBoolean("rgb_on", false)
    fun rgbColor(ctx: Context) = p(ctx).getInt("rgb_color", 0x00AAFF)
    fun rgbBrightness(ctx: Context) = p(ctx).getInt("rgb_br", 100)
    fun saveRgb(ctx: Context, on: Boolean, color: Int, br: Int) {
        p(ctx).edit().putBoolean("rgb_on", on).putInt("rgb_color", color).putInt("rgb_br", br).apply()
    }

    // ---- music ----
    fun musicSensitivity(ctx: Context) = p(ctx).getInt("music_sens", 60)
    fun saveMusicSensitivity(ctx: Context, v: Int) = p(ctx).edit().putInt("music_sens", v).apply()

    // ---- electricity ----
    fun unitRate(ctx: Context) = p(ctx).getFloat("unit_rate", 8f)
    fun saveUnitRate(ctx: Context, v: Float) = p(ctx).edit().putFloat("unit_rate", v).apply()

    // ---- security ----
    fun pinEnabled(ctx: Context) = p(ctx).getBoolean("pin_on", false)
    fun pin(ctx: Context) = p(ctx).getString("pin", "") ?: ""
    fun biometric(ctx: Context) = p(ctx).getBoolean("bio", true)
    fun saveSecurity(ctx: Context, enabled: Boolean, pin: String, bio: Boolean) {
        p(ctx).edit().putBoolean("pin_on", enabled).putString("pin", pin).putBoolean("bio", bio).apply()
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
        autoReconnect: Boolean, vibrate: Boolean, terminal: Boolean, rgbEnabled: Boolean
    ) {
        p(ctx).edit()
            .putString("terminator", terminator)
            .putString("all_on", allOn)
            .putString("all_off", allOff)
            .putString("status_cmd", status)
            .putBoolean("auto_reconnect", autoReconnect)
            .putBoolean("vibrate", vibrate)
            .putBoolean("terminal", terminal)
            .putBoolean("rgb_enabled", rgbEnabled)
            .apply()
    }

    fun saveLastDevice(ctx: Context, address: String, name: String) {
        p(ctx).edit().putString("last_addr", address).putString("last_name", name).apply()
    }

    /** Resets switches + settings, keeps the last connected device and the PIN */
    fun resetAll(ctx: Context) {
        val addr = lastAddress(ctx); val name = lastName(ctx)
        val pinOn = pinEnabled(ctx); val pin = pin(ctx); val bio = biometric(ctx)
        p(ctx).edit().clear().apply()
        if (addr != null) saveLastDevice(ctx, addr, name ?: addr)
        saveSecurity(ctx, pinOn, pin, bio)
    }
}

/** App-wide session state (PIN lock). */
object Session {
    var unlocked = false
    var backgroundAt = 0L
}
