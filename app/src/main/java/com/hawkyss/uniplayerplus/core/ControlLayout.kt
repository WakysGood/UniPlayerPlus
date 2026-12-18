package com.hawkyss.uniplayerplus.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class ControlShape {
    DPAD,
    CIRCLE
}

data class VirtualControlConfig(
    val id: String,
    val keyLabel: String,
    val keyCode: String,
    val xPercent: Float,
    val yPercent: Float,
    val scale: Float = 1.0f,
    val alpha: Float = 0.75f,
    val shape: ControlShape = ControlShape.CIRCLE
)

data class ControlLayout(
    val dpadXPercent: Float = 0.13f,
    val dpadYPercent: Float = 0.73f,
    val dpadScale: Float = 1.0f,
    val dpadAlpha: Float = 0.72f,
    val buttons: List<VirtualControlConfig> = defaultButtons()
) {
    fun updateButton(id: String, transform: (VirtualControlConfig) -> VirtualControlConfig): ControlLayout {
        return copy(
            buttons = buttons.map { btn -> if (btn.id == id) transform(btn) else btn }
        )
    }

    companion object {
        const val DPAD_ID = "dpad"

        fun defaultButtons(): List<VirtualControlConfig> = listOf(
            VirtualControlConfig(
                id = "btn_enter",
                keyLabel = "ENTER",
                keyCode = "ENTER",
                xPercent = 0.85f,
                yPercent = 0.62f,
                scale = 1.0f,
                alpha = 0.75f,
                shape = ControlShape.CIRCLE
            ),
            VirtualControlConfig(
                id = "btn_esc",
                keyLabel = "ESC",
                keyCode = "ESC",
                xPercent = 0.77f,
                yPercent = 0.74f,
                scale = 1.0f,
                alpha = 0.75f,
                shape = ControlShape.CIRCLE
            ),
            VirtualControlConfig(
                id = "btn_z",
                keyLabel = "Z",
                keyCode = "Z",
                xPercent = 0.85f,
                yPercent = 0.86f,
                scale = 1.0f,
                alpha = 0.75f,
                shape = ControlShape.CIRCLE
            ),
            VirtualControlConfig(
                id = "btn_b",
                keyLabel = "B",
                keyCode = "RIGHT_CLICK",
                xPercent = 0.93f,
                yPercent = 0.74f,
                scale = 1.0f,
                alpha = 0.75f,
                shape = ControlShape.CIRCLE
            )
        )

        fun default(baseAlpha: Float = 0.75f): ControlLayout {
            val safeAlpha = baseAlpha.coerceIn(0.25f, 1.0f)
            return ControlLayout(
                dpadAlpha = safeAlpha,
                buttons = defaultButtons().map { it.copy(alpha = safeAlpha) }
            )
        }
    }
}

class ControlLayoutRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadLayout(gameId: String?, defaultAlpha: Float = 0.75f): ControlLayout {
        val rawGame = gameId?.let { prefs.getString(gameKey(it), null) }
        val raw = rawGame ?: prefs.getString(KEY_GLOBAL, null)
        return if (raw != null) {
            parseLayout(raw, defaultAlpha)
        } else {
            ControlLayout.default(defaultAlpha)
        }
    }

    fun saveLayout(gameId: String?, layout: ControlLayout) {
        val json = serializeLayout(layout)
        val key = if (gameId.isNullOrBlank()) KEY_GLOBAL else gameKey(gameId)
        prefs.edit().putString(key, json).apply()
    }

    fun resetLayout(gameId: String?, defaultAlpha: Float = 0.75f): ControlLayout {
        val key = if (gameId.isNullOrBlank()) KEY_GLOBAL else gameKey(gameId)
        prefs.edit().remove(key).apply()
        return ControlLayout.default(defaultAlpha)
    }

    private fun gameKey(gameId: String): String = "$GAME_KEY_PREFIX$gameId"

    private fun serializeLayout(layout: ControlLayout): String {
        val buttonsArray = JSONArray()
        layout.buttons.forEach { btn ->
            buttonsArray.put(
                JSONObject().apply {
                    put("id", btn.id)
                    put("keyLabel", btn.keyLabel)
                    put("keyCode", btn.keyCode)
                    put("xPercent", btn.xPercent.toDouble())
                    put("yPercent", btn.yPercent.toDouble())
                    put("scale", btn.scale.toDouble())
                    put("alpha", btn.alpha.toDouble())
                    put("shape", btn.shape.name)
                }
            )
        }
        return JSONObject().apply {
            put("dpadXPercent", layout.dpadXPercent.toDouble())
            put("dpadYPercent", layout.dpadYPercent.toDouble())
            put("dpadScale", layout.dpadScale.toDouble())
            put("dpadAlpha", layout.dpadAlpha.toDouble())
            put("buttons", buttonsArray)
        }.toString()
    }

    private fun parseLayout(raw: String, fallbackAlpha: Float): ControlLayout {
        val defaults = ControlLayout.default(fallbackAlpha)
        return try {
            val obj = JSONObject(raw)
            val buttonsArray = obj.optJSONArray("buttons")
            val buttons = if (buttonsArray != null && buttonsArray.length() > 0) {
                buildList(buttonsArray.length()) {
                    for (i in 0 until buttonsArray.length()) {
                        val b = buttonsArray.optJSONObject(i) ?: continue
                        val shape = runCatching {
                            ControlShape.valueOf(b.optString("shape", ControlShape.CIRCLE.name))
                        }.getOrDefault(ControlShape.CIRCLE)
                        add(
                            VirtualControlConfig(
                                id = b.optString("id", "btn_$i"),
                                keyLabel = b.optString("keyLabel", "BTN"),
                                keyCode = b.optString("keyCode", "ENTER"),
                                xPercent = b.optDouble("xPercent", 0.8).toFloat().coerceIn(0.05f, 0.95f),
                                yPercent = b.optDouble("yPercent", 0.7).toFloat().coerceIn(0.08f, 0.92f),
                                scale = b.optDouble("scale", 1.0).toFloat().coerceIn(0.6f, 1.8f),
                                alpha = b.optDouble("alpha", fallbackAlpha.toDouble()).toFloat().coerceIn(0.2f, 1.0f),
                                shape = shape
                            )
                        )
                    }
                }
            } else {
                defaults.buttons
            }
            ControlLayout(
                dpadXPercent = obj.optDouble("dpadXPercent", defaults.dpadXPercent.toDouble()).toFloat().coerceIn(0.08f, 0.92f),
                dpadYPercent = obj.optDouble("dpadYPercent", defaults.dpadYPercent.toDouble()).toFloat().coerceIn(0.12f, 0.88f),
                dpadScale = obj.optDouble("dpadScale", defaults.dpadScale.toDouble()).toFloat().coerceIn(0.6f, 1.8f),
                dpadAlpha = obj.optDouble("dpadAlpha", defaults.dpadAlpha.toDouble()).toFloat().coerceIn(0.2f, 1.0f),
                buttons = buttons
            )
        } catch (_: Exception) {
            defaults
        }
    }

    companion object {
        private const val PREFS_NAME = "uniplayerplus_control_layouts"
        private const val KEY_GLOBAL = "global_layout"
        private const val GAME_KEY_PREFIX = "layout_"
    }
}
