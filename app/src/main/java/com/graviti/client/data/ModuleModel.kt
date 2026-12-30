package com.graviti.client.data

import androidx.annotation.DrawableRes
import com.graviti.client.R

enum class ModuleCategory(val label: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    HUD("HUD"),
    VISUAL("Visual"),
    PROXY("Proxy")
}

data class HudStyle(
    val scale: Float = 1.0f,
    val opacity: Float = 0.85f,
    val cornerRadiusDp: Float = 12f,
    val borderEnabled: Boolean = true,
    val showLabel: Boolean = true
)

data class Waypoint(
    val id: String,
    val name: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val dimension: String = "Overworld"
)

data class GravitiModule(
    val id: String,
    val name: String,
    val description: String,
    val category: ModuleCategory,
    @DrawableRes val iconRes: Int,
    val hasHudWidget: Boolean = false
)

object ModuleRegistry {
    const val ID_FPS_COUNTER = "fps_counter"
    const val ID_LOW_FIRE = "low_fire"
    const val ID_FULLBRIGHT = "fullbright"
    const val ID_WAYPOINTS = "waypoints"
    const val ID_ZOOM = "zoom"

    val ALL_MODULES: List<GravitiModule> = listOf(
        GravitiModule(
            id = ID_FPS_COUNTER,
            name = "FPS Counter",
            description = "Live frame rate pill via Choreographer (500ms update, low CPU).",
            category = ModuleCategory.HUD,
            iconRes = R.drawable.ic_speed,
            hasHudWidget = true
        ),
        GravitiModule(
            id = ID_LOW_FIRE,
            name = "Low-Fire",
            description = "Persistent resource pack that lowers first-person fire height.",
            category = ModuleCategory.VISUAL,
            iconRes = R.drawable.ic_fire,
            hasHudWidget = false
        ),
        GravitiModule(
            id = ID_FULLBRIGHT,
            name = "Fullbright",
            description = "Persistent Simple-graphics brightness pack + optional gamma tweak.",
            category = ModuleCategory.VISUAL,
            iconRes = R.drawable.ic_sun,
            hasHudWidget = false
        ),
        GravitiModule(
            id = ID_WAYPOINTS,
            name = "Waypoints",
            description = "Floating coordinates overlay with add/edit/delete saved points.",
            category = ModuleCategory.HUD,
            iconRes = R.drawable.ic_waypoint,
            hasHudWidget = true
        ),
        GravitiModule(
            id = ID_ZOOM,
            name = "Zoom",
            description = "Floating Zoom button ready for Phase 2 LAN Proxy FOV zoom.",
            category = ModuleCategory.PROXY,
            iconRes = R.drawable.ic_zoom,
            hasHudWidget = true
        )
    )
}
