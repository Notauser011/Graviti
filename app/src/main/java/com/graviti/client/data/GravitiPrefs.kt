package com.graviti.client.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class GravitiPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Module enabled states
    fun isModuleEnabled(id: String): Boolean {
        val default = id == ModuleRegistry.ID_FPS_COUNTER
        return prefs.getBoolean("mod_enabled_$id", default)
    }

    fun setModuleEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean("mod_enabled_$id", enabled).apply()
    }

    // Favorites
    fun isFavorite(id: String): Boolean = prefs.getBoolean("mod_fav_$id", false)

    fun setFavorite(id: String, fav: Boolean) {
        prefs.edit().putBoolean("mod_fav_$id", fav).apply()
    }

    // Per-module HUD Style
    fun getHudStyle(id: String): HudStyle = HudStyle(
        scale = prefs.getFloat("hud_scale_$id", 1.0f).coerceIn(0.6f, 2.0f),
        opacity = prefs.getFloat("hud_opacity_$id", 0.82f).coerceIn(0.2f, 1.0f),
        cornerRadiusDp = prefs.getFloat("hud_radius_$id", 12f).coerceIn(0f, 28f),
        borderEnabled = prefs.getBoolean("hud_border_$id", true),
        showLabel = prefs.getBoolean("hud_label_$id", true)
    )

    fun saveHudStyle(id: String, style: HudStyle) {
        prefs.edit()
            .putFloat("hud_scale_$id", style.scale)
            .putFloat("hud_opacity_$id", style.opacity)
            .putFloat("hud_radius_$id", style.cornerRadiusDp)
            .putBoolean("hud_border_$id", style.borderEnabled)
            .putBoolean("hud_label_$id", style.showLabel)
            .apply()
    }

    fun resetHudStyle(id: String) {
        saveHudStyle(id, HudStyle())
    }

    // Widget positions
    fun getPosX(key: String, defaultX: Int): Int = prefs.getInt("pos_x_$key", defaultX)
    fun getPosY(key: String, defaultY: Int): Int = prefs.getInt("pos_y_$key", defaultY)

    fun savePos(key: String, x: Int, y: Int) {
        prefs.edit()
            .putInt("pos_x_$key", x)
            .putInt("pos_y_$key", y)
            .apply()
    }

    // Fullbright options.txt gamma boost toggle
    var fullbrightGammaTweak: Boolean
        get() = prefs.getBoolean("fullbright_gamma_tweak", true)
        set(value) = prefs.edit().putBoolean("fullbright_gamma_tweak", value).apply()

    // Optional External-storage auto-sync toggle (alongside always-available 1-tap .mcpack import)
    var externalAutoSyncEnabled: Boolean
        get() = prefs.getBoolean("external_auto_sync", true)
        set(value) = prefs.edit().putBoolean("external_auto_sync", value).apply()

    // Welcome toast
    var welcomeToastEnabled: Boolean
        get() = prefs.getBoolean("welcome_toast", true)
        set(value) = prefs.edit().putBoolean("welcome_toast", value).apply()

    // Phase 2 LAN Proxy Preview
    var proxyIp: String
        get() = prefs.getString("proxy_ip", "") ?: ""
        set(value) = prefs.edit().putString("proxy_ip", value.trim()).apply()

    var proxyPort: String
        get() = prefs.getString("proxy_port", "19132") ?: "19132"
        set(value) = prefs.edit().putString("proxy_port", value.trim()).apply()

    // Waypoints CRUD (stored as JSON array in SharedPreferences)
    fun getWaypoints(): MutableList<Waypoint> {
        val raw = prefs.getString("waypoints_json", null) ?: return defaultWaypoints()
        val list = mutableListOf<Waypoint>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    Waypoint(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        name = obj.optString("name", "Waypoint"),
                        x = obj.optInt("x", 0),
                        y = obj.optInt("y", 64),
                        z = obj.optInt("z", 0),
                        dimension = obj.optString("dimension", "Overworld")
                    )
                )
            }
        } catch (_: Exception) {
            return defaultWaypoints()
        }
        return list
    }

    fun saveWaypoints(list: List<Waypoint>) {
        val arr = JSONArray()
        for (wp in list) {
            arr.put(
                JSONObject().apply {
                    put("id", wp.id)
                    put("name", wp.name)
                    put("x", wp.x)
                    put("y", wp.y)
                    put("z", wp.z)
                    put("dimension", wp.dimension)
                }
            )
        }
        prefs.edit().putString("waypoints_json", arr.toString()).apply()
    }

    fun upsertWaypoint(wp: Waypoint) {
        val list = getWaypoints()
        val idx = list.indexOfFirst { it.id == wp.id }
        if (idx >= 0) {
            list[idx] = wp
        } else {
            list.add(wp)
        }
        saveWaypoints(list)
    }

    fun deleteWaypoint(id: String) {
        val list = getWaypoints()
        list.removeAll { it.id == id }
        saveWaypoints(list)
    }

    private fun defaultWaypoints(): MutableList<Waypoint> = mutableListOf(
        Waypoint(
            id = "wp_spawn_default",
            name = "Spawn",
            x = 0,
            y = 64,
            z = 0,
            dimension = "Overworld"
        )
    )

    companion object {
        private const val PREFS_NAME = "graviti_prefs_v1"
    }
}
