package com.hawkyss.uniplayerplus.runtime

import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.GameSettings
import java.io.File

data class LaunchSpec(
    val gameId: String,
    val gameTitle: String,
    val prefixPath: String,
    val executablePath: String,
    val gameFolderPath: String,
    val saveFolderPath: String,
    val saveInGameFolder: Boolean,
    val command: String,
    val environmentVariables: Map<String, String>,
    val missingRuntimes: List<RuntimeType>,
    val warnings: List<String>,
    val detection: UnityDetectionResult
)

class LaunchConfigBuilder(private val filesDir: File) {

    fun build(
        game: GameItem,
        settings: GameSettings,
        runtimes: List<RuntimePackage>,
        detection: UnityDetectionResult = UnityGameDetector.detect(game.executablePath, game.folderPath)
    ): LaunchSpec {
        val prefixPath = File(filesDir, "prefixes/${game.id}").absolutePath
        val resolvedFolder = detection.resolvedFolder ?: game.folderPath
        val resolvedSaveFolder = game.saveFolderPath.ifBlank {
            if (resolvedFolder.isNotBlank()) {
                val lowerSave = File(resolvedFolder, "save")
                val upperSaves = File(resolvedFolder, "Saves")
                if (lowerSave.exists() && !upperSaves.exists()) lowerSave.absolutePath else upperSaves.absolutePath
            } else {
                ""
            }
        }

        val installedTypes = runtimes.filter { it.installed }.map { it.type }.toSet()
        val missingRuntimes = RuntimeType.entries.filter { it !in installedTypes }

        val warnings = mutableListOf<String>()
        missingRuntimes.forEach { type ->
            warnings.add("Falta importar runtime requerido: ${type.displayName}")
        }
        if (!detection.isUnityProject) {
            warnings.add("No se confirmó estructura Unity (UnityPlayer.dll / *_Data).")
        }

        val env = linkedMapOf<String, String>()
        env["WINEPREFIX"] = prefixPath
        env["WINEDEBUG"] = "-all"

        // Box64
        env["BOX64_LOG"] = "0"
        if (settings.dynarecEnabled) {
            env["BOX64_DYNAREC"] = "1"
            when (settings.box64Preset) {
                "Estabilidad" -> {
                    env["BOX64_DYNAREC_SAFEFLAGS"] = "2"
                    env["BOX64_DYNAREC_FASTNAN"] = "0"
                    env["BOX64_DYNAREC_FASTROUND"] = "0"
                    env["BOX64_DYNAREC_STRONGMEM"] = "1"
                }
                "Rendimiento" -> {
                    env["BOX64_DYNAREC_SAFEFLAGS"] = "0"
                    env["BOX64_DYNAREC_FASTNAN"] = "1"
                    env["BOX64_DYNAREC_FASTROUND"] = "1"
                    env["BOX64_DYNAREC_BIGBLOCK"] = "2"
                }
                else -> { // Equilibrado
                    env["BOX64_DYNAREC_SAFEFLAGS"] = "1"
                    env["BOX64_DYNAREC_FASTNAN"] = "1"
                    env["BOX64_DYNAREC_FASTROUND"] = "0"
                }
            }
        } else {
            env["BOX64_DYNAREC"] = "0"
        }

        // DXVK / Gráficos
        if (settings.showFpsCounter) {
            env["DXVK_HUD"] = "fps,frametimes"
        }
        when (settings.resolutionLimit) {
            "720p" -> {
                env["WINE_FULLSCREEN_FSR"] = "1"
                env["WINE_FULLSCREEN_FSR_STRENGTH"] = "2"
                env["UNI_TARGET_RESOLUTION"] = "1280x720"
            }
            "1080p" -> {
                env["WINE_FULLSCREEN_FSR"] = "0"
                env["UNI_TARGET_RESOLUTION"] = "1920x1080"
            }
            else -> {
                env["WINE_FULLSCREEN_FSR"] = "0"
                env["UNI_TARGET_RESOLUTION"] = "native"
            }
        }
        env["UNI_FPS_LIMIT"] = when (settings.fpsLimit) {
            "30 FPS" -> "30"
            "60 FPS" -> "60"
            else -> "0"
        }
        env["WINEDLLOVERRIDES"] = "d3d11=n,b;d3d10core=n,b;dxgi=n,b;d3d9=n,b"

        // Audio
        when (settings.audioEngine) {
            "PulseAudio" -> {
                env["PULSE_SERVER"] = "127.0.0.1"
                env["WINEDRV_AUDIO"] = "pulse"
            }
            "ALSA" -> {
                env["WINEDRV_AUDIO"] = "alsa"
            }
            "AAudio" -> {
                env["WINEDRV_AUDIO"] = "aaudio"
            }
        }

        // Backend Unity / Metadatos
        env["UNI_UNITY_BACKEND"] = when (settings.unityBackend) {
            "Mono" -> "MONO"
            "IL2CPP" -> "IL2CPP"
            else -> detection.backend.label
        }

        val mountExec = if (resolvedFolder.isNotBlank() && File(resolvedFolder).isDirectory) {
            "/mnt/game/${detection.executableName}"
        } else {
            game.executablePath
        }
        val escapedExec = mountExec.replace("\"", "\\\"")
        val command = "wine \"$escapedExec\""

        return LaunchSpec(
            gameId = game.id,
            gameTitle = game.title,
            prefixPath = prefixPath,
            executablePath = game.executablePath,
            gameFolderPath = resolvedFolder,
            saveFolderPath = resolvedSaveFolder,
            saveInGameFolder = settings.saveInGameFolder,
            command = command,
            environmentVariables = env,
            missingRuntimes = missingRuntimes,
            warnings = warnings,
            detection = detection
        )
    }

    fun formatEnvScript(spec: LaunchSpec): String = buildString {
        appendLine("#!/system/bin/sh")
        appendLine("# Generado automáticamente por UniPlayer+ para ${spec.gameTitle}")
        appendLine()
        spec.environmentVariables.forEach { (key, value) ->
            val escaped = value.replace("\"", "\\\"")
            appendLine("export $key=\"$escaped\"")
        }

        if (spec.saveInGameFolder) {
            val saveDirName = spec.saveFolderPath
                .substringAfterLast("/")
                .takeIf { it.equals("save", ignoreCase = true) || it.equals("Saves", ignoreCase = true) }
                ?: "Saves"
            appendLine()
            appendLine("# Enlazar carpeta de guardados de Unity (AppData/LocalLow) hacia /mnt/game/$saveDirName")
            appendLine("GAME_SAVE_DIR=\"/mnt/game/$saveDirName\"")
            appendLine("if [ -d \"/mnt/game/save\" ] && [ ! -d \"/mnt/game/Saves\" ]; then")
            appendLine("    GAME_SAVE_DIR=\"/mnt/game/save\"")
            appendLine("fi")
            appendLine("mkdir -p \"\$GAME_SAVE_DIR\"")
            appendLine("mkdir -p \"\$WINEPREFIX/drive_c/users/steamuser/AppData\"")
            appendLine("ln -sfn \"\$GAME_SAVE_DIR\" \"\$WINEPREFIX/drive_c/users/steamuser/AppData/LocalLow\"")
        }

        appendLine()
        appendLine("# Directorio de trabajo del juego (para cargar *_Data, .assets, audio y texto)")
        appendLine("cd \"/mnt/game\" 2>/dev/null || true")
        appendLine()
        appendLine("# Comando de lanzamiento listo para PRoot / Box64 / Wine")
        appendLine(spec.command)
    }
}
