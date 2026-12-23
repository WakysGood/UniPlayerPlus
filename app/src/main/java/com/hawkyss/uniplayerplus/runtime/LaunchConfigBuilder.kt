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
    val detection: UnityDetectionResult,
    val selectedRuntimes: Map<RuntimeType, RuntimePackage> = emptyMap()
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

        val installedRuntimes = runtimes.filter { it.installed }
        val selectedRuntimes = selectBestRuntimes(installedRuntimes, settings, detection)
        val installedTypes = installedRuntimes.map { it.type }.toSet()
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
        // Activar Esync (eventfd) para reducir syscalls a wineserver; mantener Fsync desactivado en kernel Android
        env["WINEESYNC"] = "1"
        env["WINEFSYNC"] = "0"
        if (settings.wineVersion == "Wine 9.20 (WoW64)" || settings.wineVersion.contains("Integrado", ignoreCase = true)) {
            env["UNI_WINE_PREFER_BUILTIN"] = "1"
        }

        // Box64 (modo rendimiento sin overhead de logs por defecto)
        env["BOX64_LOG"] = "0"
        env["BOX64_NOBANNER"] = "1"
        env["BOX64_NORCFILES"] = "0"
        env["BOX64_RCFILE"] = "/opt/box64/default.box64rc"
        if (settings.dynarecEnabled) {
            env["BOX64_DYNAREC"] = "1"
            when (settings.box64Preset) {
                "Estabilidad" -> {
                    env["BOX64_DYNAREC_SAFEFLAGS"] = "2"
                    env["BOX64_DYNAREC_FASTNAN"] = "0"
                    env["BOX64_DYNAREC_FASTROUND"] = "0"
                    env["BOX64_DYNAREC_STRONGMEM"] = "1"
                    env["BOX64_DYNAREC_CALLRET"] = "1"
                    env["BOX64_DYNAREC_WAIT"] = "0"
                    env["BOX64_DYNAREC_BIGBLOCK"] = "0"
                }
                else -> { // Estable + rápido para Unity IL2CPP en ARM64 (MediaTek/Mali)
                    if (detection.isUnityProject) {
                        env["BOX64_UNITYPLAYER"] = "1"
                    }
                    env["BOX64_DYNAREC_STRONGMEM"] = "1"
                    env["BOX64_DYNAREC_WEAKBARRIER"] = "2"
                    env["BOX64_DYNAREC_SAFEFLAGS"] = "1"
                    env["BOX64_DYNAREC_FASTNAN"] = "1"
                    env["BOX64_DYNAREC_FASTROUND"] = "1"
                    env["BOX64_DYNAREC_BIGBLOCK"] = "3"
                    env["BOX64_DYNAREC_FORWARD"] = "512"
                    env["BOX64_DYNAREC_CALLRET"] = "1"
                    env["BOX64_DYNAREC_WAIT"] = "0"
                    env["BOX64_DYNACACHE"] = "1"
                    env["BOX64_DYNACACHE_FOLDER"] = "/mnt/prefix/box64_dynacache"
                }
            }
        } else {
            env["BOX64_DYNAREC"] = "0"
        }

        // DXVK / Gráficos (HUD de perfilado para diagnóstico, caché persistente de shaders)
        env["DXVK_HUD"] = "fps,frametimes,drawcalls,submissions,compiler"
        env["DXVK_LOG_LEVEL"] = "none"
        env["DXVK_STATE_CACHE"] = "1"
        env["DXVK_STATE_CACHE_PATH"] = "/mnt/prefix/dxvk_cache"
        env["DXVK_CONFIG"] =
            "dxvk.maxChunkSize = 32; dxvk.maxMemoryBudget = 2048; d3d11.maxFeatureLevel = 11_0; dxgi.maxDeviceMemory = 2048; dxgi.maxSharedMemory = 2048; " +
                "d3d11.relaxedBarriers = True; d3d11.ignoreGraphicsBarriers = True; dxgi.maxFrameLatency = 3; dxgi.syncInterval = 0; " +
                "dxvk.numCompilerThreads = 4; d3d11.allowMapFlagNoWait = True; d3d11.cachedDynamicResources = a; d3d11.maxImplicitDiscardSize = 1024; " +
                "d3d11.samplerAnisotropy = 0;"
        val isPortraitGame = detection.isPortrait || !settings.defaultLandscape
        when (settings.resolutionLimit) {
            "720p" -> {
                env["WINE_FULLSCREEN_FSR"] = "1"
                env["WINE_FULLSCREEN_FSR_STRENGTH"] = "2"
                env["UNI_TARGET_RESOLUTION"] = if (isPortraitGame) "480x854" else "854x480"
            }
            "1080p" -> {
                env["WINE_FULLSCREEN_FSR"] = "0"
                env["UNI_TARGET_RESOLUTION"] = if (isPortraitGame) "720x1280" else "1280x720"
            }
            else -> {
                env["WINE_FULLSCREEN_FSR"] = "0"
                env["UNI_TARGET_RESOLUTION"] = if (isPortraitGame) "480x854" else "854x480"
            }
        }
        env["UNI_FPS_LIMIT"] = when (settings.fpsLimit) {
            "30 FPS" -> "30"
            "60 FPS" -> "60"
            else -> "0"
        }
        // Usar WineD3D sobre OpenGL (Mesa Xlib-GLX: VirGL o Zink) con csmt=0 y XPutImage sin DRI3/SHM
        env["WINE_D3D_CONFIG"] = "renderer=gl;csmt=0"
        env["XLIB_NO_SHM"] = "1"
        env["WINEDLLOVERRIDES"] = "d3d11=b;d3d10core=b;dxgi=b;d3d9=b;winegstreamer=d;winemenubuilder.exe=d;mscoree=d;mshtml=d;winedbg.exe=d"

        // Audio: el servidor PulseAudio embebido expone AAudio nativo en unix:/tmp/.pulse_socket
        env["PULSE_SERVER"] = EmbeddedPulseAudioServer.CONTAINER_SOCKET_URI
        env["PULSE_CLIENTCONFIG"] = EmbeddedPulseAudioServer.CONTAINER_CLIENT_CONF
        env["PULSE_LATENCY_MSEC"] = "150"
        when (settings.audioEngine) {
            "PulseAudio" -> {
                env["WINEDRV_AUDIO"] = "pulse"
            }
            "ALSA" -> {
                env["WINEDRV_AUDIO"] = "pulse"
            }
            "AAudio" -> {
                env["WINEDRV_AUDIO"] = "pulse"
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
            detection = detection,
            selectedRuntimes = selectedRuntimes
        )
    }

    /**
     * Cuando hay múltiples runtimes instalados del mismo tipo, elige automáticamente el más adecuado
     * según la configuración del juego, arquitectura (x86_64/x86) y backend Unity (IL2CPP/Mono).
     */
    fun selectBestRuntimes(
        installed: List<RuntimePackage>,
        settings: GameSettings,
        detection: UnityDetectionResult
    ): Map<RuntimeType, RuntimePackage> {
        val result = linkedMapOf<RuntimeType, RuntimePackage>()

        // 1) Wine: coincidencia con ajuste o WoW64 / versión más reciente
        val wines = installed.filter { it.type == RuntimeType.WINE }
        if (wines.isNotEmpty()) {
            val preferred = wines.firstOrNull {
                it.name.contains(settings.wineVersion, ignoreCase = true) ||
                    settings.wineVersion.contains(it.version, ignoreCase = true)
            } ?: wines.maxByOrNull { pkg ->
                var score = versionScore(pkg.version)
                if (pkg.name.contains("wow64", ignoreCase = true)) score += 100_000
                if (pkg.name.contains("proton", ignoreCase = true)) score += 50_000
                score
            }
            if (preferred != null) result[RuntimeType.WINE] = preferred
        }

        // 2) Box64: preferir incluido o versión más reciente
        val box64s = installed.filter { it.type == RuntimeType.BOX64 }
        if (box64s.isNotEmpty()) {
            val preferred = box64s.maxByOrNull { pkg ->
                var score = versionScore(pkg.version)
                if (!pkg.bundledAssetPath.isNullOrBlank()) score += 100_000
                score
            }
            if (preferred != null) result[RuntimeType.BOX64] = preferred
        }

        // 3) DXVK / DXWrapper: según ajuste, arquitectura x86_64/IL2CPP (DXVK 2.x) o 32-bit/Mono (DXVK 1.10.x)
        val dxvks = installed.filter { it.type == RuntimeType.DXVK }
        if (dxvks.isNotEmpty()) {
            val preferred = dxvks.firstOrNull {
                it.name.contains(settings.dxvkVersion, ignoreCase = true) ||
                    settings.dxvkVersion.contains(it.version, ignoreCase = true)
            } ?: dxvks.maxByOrNull { pkg ->
                val lower = pkg.name.lowercase()
                var score = versionScore(pkg.version)
                val is64OrIl2cpp = detection.architecture == "x86_64" || detection.backend == UnityBackend.IL2CPP
                if (lower.contains("dxvk-2.") || lower.contains("dxvk 2.")) {
                    score += if (is64OrIl2cpp) 200_000 else 50_000
                } else if (lower.contains("dxvk-1.10")) {
                    score += if (!is64OrIl2cpp) 200_000 else 80_000
                } else if (lower.contains("vkd3d") || lower.contains("d7vk") || lower.contains("d8vk") || lower.contains("ddraw")) {
                    score -= 100_000 // wrappers especializados solo si se eligen explícitamente
                }
                score
            }
            if (preferred != null) result[RuntimeType.DXVK] = preferred
        }

        // 4) Driver gráfico: según ajuste o prioridad Turnip -> Vortek -> Zink -> VirGL
        val drivers = installed.filter { it.type == RuntimeType.TURNIP }
        if (drivers.isNotEmpty()) {
            val keyword = settings.graphicsDriver.substringBefore(" ").trim()
            val preferred = drivers.firstOrNull {
                keyword.isNotBlank() && it.name.contains(keyword, ignoreCase = true)
            } ?: drivers.maxByOrNull { pkg ->
                val lower = pkg.name.lowercase()
                var score = versionScore(pkg.version)
                when {
                    lower.contains("turnip") -> score += 400_000
                    lower.contains("vortek") -> score += 300_000
                    lower.contains("zink") -> score += 200_000
                    lower.contains("virgl") -> score += 100_000
                }
                score
            }
            if (preferred != null) result[RuntimeType.TURNIP] = preferred
        }

        return result
    }

    private fun versionScore(version: String): Int {
        val parts = Regex("""\d+""").findAll(version).mapNotNull { it.value.toIntOrNull() }.take(3).toList()
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        val patch = parts.getOrElse(2) { 0 }
        return major * 10_000 + minor * 100 + patch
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
