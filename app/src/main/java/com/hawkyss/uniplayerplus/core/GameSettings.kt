package com.hawkyss.uniplayerplus.core

data class GameSettings(
    // Configuración de la Aplicación
    val language: String = "Español",
    val defaultLandscape: Boolean = true,
    val showFpsCounter: Boolean = false,
    val gamesFolder: String = "/storage/emulated/0/UniPlayerPlus/Games",
    // Gamepad / Controles
    val touchControlsEnabled: Boolean = true,
    val controlsOpacity: Float = 0.65f,
    val visualNovelMode: Boolean = false,
    // Motor Unity
    val unityBackend: String = "Automático",
    val wineVersion: String = "Wine 9.20 (WoW64)",
    val fullscreenMode: Boolean = true,
    val saveInGameFolder: Boolean = true,
    // Box64
    val box64Preset: String = "Equilibrado",
    val dynarecEnabled: Boolean = true,
    // Gráficos (DXVK / Turnip)
    val graphicsDriver: String = "Turnip (Adreno)",
    val dxvkVersion: String = "DXVK 2.4.1",
    val resolutionLimit: String = "720p",
    val fpsLimit: String = "60 FPS",
    // Audio
    val audioEngine: String = "PulseAudio",
    val muteInBackground: Boolean = true
)
