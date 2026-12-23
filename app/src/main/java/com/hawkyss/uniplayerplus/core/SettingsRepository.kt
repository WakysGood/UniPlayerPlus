package com.hawkyss.uniplayerplus.core

import android.content.Context
import org.json.JSONObject

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadGlobalSettings(): GameSettings {
        val raw = prefs.getString(KEY_GLOBAL, null) ?: return GameSettings()
        return parseSettings(raw)
    }

    fun saveGlobalSettings(settings: GameSettings) {
        prefs.edit().putString(KEY_GLOBAL, serializeSettings(settings)).apply()
    }

    fun loadGameSettings(gameId: String): GameSettings {
        val raw = prefs.getString(gameKey(gameId), null)
        return if (raw != null) {
            parseSettings(raw)
        } else {
            loadGlobalSettings()
        }
    }

    fun saveGameSettings(gameId: String, settings: GameSettings) {
        prefs.edit().putString(gameKey(gameId), serializeSettings(settings)).apply()
    }

    fun hasCustomSettings(gameId: String): Boolean {
        return prefs.contains(gameKey(gameId))
    }

    /**
     * Restablece únicamente el alcance seleccionado:
     * - Si gameId es null o "global", restablece la configuración global a sus valores por defecto.
     * - Si gameId corresponde a un juego, elimina su configuración personalizada para que herede la global.
     */
    fun resetSettings(gameId: String? = null): GameSettings {
        return if (gameId == null || gameId == KEY_GLOBAL) {
            val defaults = GameSettings()
            prefs.edit().remove(KEY_GLOBAL).apply()
            defaults
        } else {
            prefs.edit().remove(gameKey(gameId)).apply()
            loadGlobalSettings()
        }
    }

    private fun gameKey(gameId: String): String = "$GAME_KEY_PREFIX$gameId"

    private fun serializeSettings(s: GameSettings): String {
        return JSONObject().apply {
            put("language", s.language)
            put("defaultLandscape", s.defaultLandscape)
            put("showFpsCounter", s.showFpsCounter)
            put("gamesFolder", s.gamesFolder)
            put("runtimeBackend", s.runtimeBackend)
            put("touchControlsEnabled", s.touchControlsEnabled)
            put("controlsOpacity", s.controlsOpacity.toDouble())
            put("visualNovelMode", s.visualNovelMode)
            put("unityBackend", s.unityBackend)
            put("wineVersion", s.wineVersion)
            put("fullscreenMode", s.fullscreenMode)
            put("saveInGameFolder", s.saveInGameFolder)
            put("box64Preset", s.box64Preset)
            put("dynarecEnabled", s.dynarecEnabled)
            put("graphicsDriver", s.graphicsDriver)
            put("dxvkVersion", s.dxvkVersion)
            put("resolutionLimit", s.resolutionLimit)
            put("fpsLimit", s.fpsLimit)
            put("audioEngine", s.audioEngine)
            put("muteInBackground", s.muteInBackground)
        }.toString()
    }

    private fun parseSettings(raw: String): GameSettings {
        val d = GameSettings()
        return try {
            val o = JSONObject(raw)
            GameSettings(
                language = o.optString("language", d.language),
                defaultLandscape = o.optBoolean("defaultLandscape", d.defaultLandscape),
                showFpsCounter = o.optBoolean("showFpsCounter", d.showFpsCounter),
                gamesFolder = o.optString("gamesFolder", d.gamesFolder),
                runtimeBackend = o.optString("runtimeBackend", d.runtimeBackend),
                touchControlsEnabled = o.optBoolean("touchControlsEnabled", d.touchControlsEnabled),
                controlsOpacity = o.optDouble("controlsOpacity", d.controlsOpacity.toDouble()).toFloat(),
                visualNovelMode = o.optBoolean("visualNovelMode", d.visualNovelMode),
                unityBackend = o.optString("unityBackend", d.unityBackend),
                wineVersion = o.optString("wineVersion", d.wineVersion),
                fullscreenMode = o.optBoolean("fullscreenMode", d.fullscreenMode),
                saveInGameFolder = o.optBoolean("saveInGameFolder", d.saveInGameFolder),
                box64Preset = o.optString("box64Preset", d.box64Preset),
                dynarecEnabled = o.optBoolean("dynarecEnabled", d.dynarecEnabled),
                graphicsDriver = o.optString("graphicsDriver", d.graphicsDriver),
                dxvkVersion = o.optString("dxvkVersion", d.dxvkVersion),
                resolutionLimit = o.optString("resolutionLimit", d.resolutionLimit),
                fpsLimit = o.optString("fpsLimit", d.fpsLimit),
                audioEngine = o.optString("audioEngine", d.audioEngine),
                muteInBackground = o.optBoolean("muteInBackground", d.muteInBackground)
            )
        } catch (_: Exception) {
            d
        }
    }

    companion object {
        const val KEY_GLOBAL = "global"
        private const val PREFS_NAME = "uniplayerplus_settings_prefs"
        private const val GAME_KEY_PREFIX = "game_"
    }
}
