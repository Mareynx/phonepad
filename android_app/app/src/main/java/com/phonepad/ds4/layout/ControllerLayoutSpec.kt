package com.phonepad.ds4.layout

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Custom YAML/JSON controller layout models matching PROTOCOL_CONTRACT.md Section 5.
 */
data class SyncedControlSpec(
    val id: String,
    val type: String,       // "dpad" | "stick" | "button" | "trigger" | "touchpad"
    val binding: String,    // dpad | left_stick | right_stick | touchpad | cross | circle | square | triangle | l1 | r1 | l2 | r2 | l3 | r3 | share | options | ps | touchpad_click
    val label: String,
    val glyph: String,      // "none" | "cross" | "circle" | "square" | "triangle" | "home"
    val x: Float,           // normalized center X (0.0..1.0 of safe usable width)
    val y: Float,           // normalized center Y (0.0..1.0 of safe usable height)
    val size: Float,        // circle/dpad/stick: fraction of min(W,H); rect/pill/trigger/touchpad: width fraction of W
    val height: Float,      // rect/pill/trigger/touchpad: height fraction of H (ignored for circles)
    val shape: String,      // "cross" | "circle" | "rect" | "pill"
    val accent: String,     // "default" | "vermilion" | "mint" | "emerald" | "coral" | "cobalt" | "orchid"
    val invertAxis: Boolean = false, // triggers: false = pull down (0->top, 100->bottom), true = push up
    val invertFill: Boolean = false, // triggers: false = fill top-down, true = fill bottom-up
)

data class SyncedLayoutSpec(
    val id: String,
    val name: String,
    val orientation: String, // "landscape" | "portrait"
    val imuProfile: String,  // "ds4_landscape" | "wii_portrait"
    val description: String,
    val controls: List<SyncedControlSpec>,
) {
    val isPortrait: Boolean
        get() = orientation.equals(ORIENTATION_PORTRAIT, ignoreCase = true)

    val isWiiImuProfile: Boolean
        get() = imuProfile.equals(IMU_WII_PORTRAIT, ignoreCase = true)

    /**
     * Compact uppercase badge name for the top controller HUD pill.
     */
    val hudBadgeName: String
        get() {
            val base = name.trim().ifEmpty { id.replace('_', ' ').trim() }.ifEmpty { "CUSTOM" }
            val upper = base.uppercase(Locale.US)
            return if (upper.length <= 14) upper else upper.substring(0, 13).trimEnd() + "…"
        }

    companion object {
        const val ORIENTATION_LANDSCAPE = "landscape"
        const val ORIENTATION_PORTRAIT = "portrait"

        const val IMU_DS4_LANDSCAPE = "ds4_landscape"
        const val IMU_WII_PORTRAIT = "wii_portrait"
    }
}

/**
 * Pure JVM-testable parser for `GET /api/layouts/active` JSON payloads.
 * Strictly validates, normalizes, and clamps all fields per Section 5.
 */
object ControllerLayoutParser {
    private val VALID_TYPES = setOf("dpad", "stick", "button", "trigger", "touchpad")
    private val VALID_SHAPES = setOf("cross", "circle", "rect", "pill")
    private val VALID_GLYPHS = setOf("none", "cross", "circle", "square", "triangle", "home")
    private val VALID_ACCENTS = setOf("default", "vermilion", "mint", "emerald", "coral", "cobalt", "orchid")
    private val VALID_BINDINGS = setOf(
        "dpad", "left_stick", "right_stick", "touchpad",
        "cross", "circle", "square", "triangle",
        "l1", "r1", "l2", "r2", "l3", "r3",
        "share", "options", "ps", "touchpad_click",
    )

    /**
     * Parses `{"rev": 1, "layout": {...}}` returned by `GET /api/layouts/active?slot=<n>`.
     * Returns `Pair(rev, SyncedLayoutSpec)` or `null` if invalid.
     */
    fun parseActiveLayoutResponse(jsonText: String): Pair<Int, SyncedLayoutSpec>? {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("{")) return null

        return runCatching {
            val root = JSONObject(trimmed)
            val layoutObj = root.optJSONObject("layout") ?: return null
            val rev = root.optInt("rev", 0).coerceIn(0, 255)
            val layout = parseLayoutObject(layoutObj) ?: return null
            rev to layout
        }.getOrNull()
    }

    fun parseLayoutObject(obj: JSONObject): SyncedLayoutSpec? {
        val controlsArray: JSONArray = obj.optJSONArray("controls") ?: return null
        val id = safeString(obj, "id", "").trim().ifEmpty { "custom" }
        val name = safeString(obj, "name", "").trim().ifEmpty { id }
        val rawOrientation = safeString(obj, "orientation", SyncedLayoutSpec.ORIENTATION_LANDSCAPE)
            .trim()
            .lowercase(Locale.US)
        val orientation = if (rawOrientation == SyncedLayoutSpec.ORIENTATION_PORTRAIT) {
            SyncedLayoutSpec.ORIENTATION_PORTRAIT
        } else {
            SyncedLayoutSpec.ORIENTATION_LANDSCAPE
        }

        val rawImu = safeString(obj, "imu_profile", "").trim().lowercase(Locale.US)
        val imuProfile = when (rawImu) {
            SyncedLayoutSpec.IMU_WII_PORTRAIT -> SyncedLayoutSpec.IMU_WII_PORTRAIT
            SyncedLayoutSpec.IMU_DS4_LANDSCAPE -> SyncedLayoutSpec.IMU_DS4_LANDSCAPE
            else -> if (orientation == SyncedLayoutSpec.ORIENTATION_PORTRAIT) {
                SyncedLayoutSpec.IMU_WII_PORTRAIT
            } else {
                SyncedLayoutSpec.IMU_DS4_LANDSCAPE
            }
        }
        val description = safeString(obj, "description", "").trim()

        val controls = ArrayList<SyncedControlSpec>(controlsArray.length())
        for (i in 0 until controlsArray.length()) {
            val ctrlObj = controlsArray.optJSONObject(i) ?: continue
            controls.add(parseControl(ctrlObj, i))
        }

        return SyncedLayoutSpec(
            id = id,
            name = name,
            orientation = orientation,
            imuProfile = imuProfile,
            description = description,
            controls = controls,
        )
    }

    private fun parseControl(obj: JSONObject, index: Int): SyncedControlSpec {
        val id = safeString(obj, "id", "").trim().ifEmpty { "ctrl_$index" }

        val rawType = safeString(obj, "type", "button").trim().lowercase(Locale.US)
        val type = if (rawType in VALID_TYPES) rawType else "button"

        val defaultBinding = when (type) {
            "dpad" -> "dpad"
            "stick" -> "left_stick"
            "touchpad" -> "touchpad"
            "trigger" -> "r2"
            else -> "cross"
        }
        val rawBinding = safeString(obj, "binding", defaultBinding).trim().lowercase(Locale.US)
        val binding = if (rawBinding in VALID_BINDINGS) rawBinding else defaultBinding

        val label = safeString(obj, "label", "").trim()

        val rawGlyph = safeString(obj, "glyph", "none").trim().lowercase(Locale.US)
        val glyph = if (rawGlyph in VALID_GLYPHS) rawGlyph else "none"

        val x = safeFloat(obj, "x", 0.5f).coerceIn(0f, 1f)
        val y = safeFloat(obj, "y", 0.5f).coerceIn(0f, 1f)

        val defaultSize = when (type) {
            "dpad", "stick" -> 0.24f
            "touchpad" -> 0.28f
            "trigger" -> 0.12f
            else -> 0.12f
        }
        val size = safeFloat(obj, "size", defaultSize).coerceIn(0.04f, 1.0f)

        val defaultHeight = when (type) {
            "touchpad" -> 0.22f
            "trigger" -> 0.20f
            "button" -> size
            else -> size
        }
        val height = safeFloat(obj, "height", defaultHeight).coerceIn(0.04f, 1.0f)

        val defaultShape = when (type) {
            "dpad" -> "cross"
            "stick" -> "circle"
            "touchpad", "trigger" -> "rect"
            else -> "circle"
        }
        val rawShape = safeString(obj, "shape", defaultShape).trim().lowercase(Locale.US)
        val shape = if (rawShape in VALID_SHAPES) rawShape else defaultShape

        val rawAccent = safeString(obj, "accent", "default").trim().lowercase(Locale.US)
        val accent = if (rawAccent in VALID_ACCENTS) rawAccent else "default"

        val invertAxis = obj.optBoolean("invert_axis", false)
        val invertFill = obj.optBoolean("invert_fill", false)

        return SyncedControlSpec(
            id = id,
            type = type,
            binding = binding,
            label = label,
            glyph = glyph,
            x = x,
            y = y,
            size = size,
            height = height,
            shape = shape,
            accent = accent,
            invertAxis = invertAxis,
            invertFill = invertFill,
        )
    }

    private fun safeString(obj: JSONObject, key: String, fallback: String): String {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        return obj.optString(key, fallback)
    }

    private fun safeFloat(obj: JSONObject, key: String, fallback: Float): Float {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        val v = obj.optDouble(key, Double.NaN)
        if (v.isNaN() || v.isInfinite()) return fallback
        return v.toFloat()
    }
}

/**
 * Top-level convenience entry point matching Section 5 contract.
 */
fun parseActiveLayoutResponse(jsonText: String): Pair<Int, SyncedLayoutSpec>? =
    ControllerLayoutParser.parseActiveLayoutResponse(jsonText)
