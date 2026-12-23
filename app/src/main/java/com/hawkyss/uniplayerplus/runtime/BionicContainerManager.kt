package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import android.system.Os
import java.io.File

enum class BionicTranslatorMode {
    BOX64_X64,
    FEX_ARM64EC
}

/**
 * Gestor de ejecución nativa Bionic (sin PRoot y sin Vortek IPC).
 * Soporta dos traductores sobre el mismo pipeline libXlorie.so + libvulkan_wrapper.so in-process:
 * - BOX64_X64: Box64 Bionic + Proton/Wine x86_64 Bionic + DXVK 1.10.3 x64 (por defecto para Unity IL2CPP).
 * - FEX_ARM64EC: Proton/Wine ARM64EC Bionic + FEXCore ARM64EC + DXVK 1.10.3 ARM64EC Async.
 */
class BionicContainerManager(private val context: Context) {

    val bionicDir: File
        get() = File(context.filesDir, "bionic")

    val usrLibDir: File
        get() = File(bionicDir, "usr/lib")

    val x64LinuxGnuLibDir: File
        get() = File(usrLibDir, "x86_64-linux-gnu")

    val box64Bin: File
        get() = File(bionicDir, "usr/bin/box64")

    val box64CacheDir: File
        get() = File(bionicDir, "box64_cache").apply { mkdirs() }

    val wineDir: File
        get() = File(bionicDir, "wine")

    val wineBin: File
        get() = File(wineDir, "bin/wine")

    val wineserverBin: File
        get() = File(wineDir, "bin/wineserver")

    val wineX64Dir: File
        get() = File(bionicDir, "wine-x86_64")

    val wineX64Bin: File
        get() {
            val direct64 = File(wineX64Dir, "lib/wine/x86_64-unix/wine64")
            return if (direct64.isFile) direct64 else File(wineX64Dir, "bin/wine")
        }

    val wineserverX64Bin: File
        get() = File(wineX64Dir, "bin/wineserver")

    val fexCoreDir: File
        get() = File(bionicDir, "fexcore")

    val dxvkArm64ecDir: File
        get() = File(bionicDir, "dxvk-arm64ec")

    val dxvkX64Dir: File
        get() = File(bionicDir, "dxvk-x64")

    val wrapperIcdJson: File
        get() = File(bionicDir, "usr/share/vulkan/icd.d/wrapper_icd.aarch64.json")

    val tmpDir: File
        get() = File(bionicDir, "tmp").apply { mkdirs() }

    val homeDir: File
        get() = File(bionicDir, "home").apply { mkdirs() }

    private fun hasCommonBionicLibs(): Boolean {
        return File(usrLibDir, "libX11.so").exists() &&
            File(usrLibDir, "libvulkan_wrapper.so").exists()
    }

    fun isBox64X64Installed(): Boolean {
        return hasCommonBionicLibs() && box64Bin.isFile && wineX64Bin.isFile
    }

    fun isArm64EcInstalled(): Boolean {
        return hasCommonBionicLibs() && wineBin.isFile
    }

    fun isInstalled(): Boolean = isBox64X64Installed() || isArm64EcInstalled()

    fun selectTranslatorMode(spec: LaunchSpec): BionicTranslatorMode {
        val wantBox64 = spec.detection.backend == UnityBackend.IL2CPP || !isArm64EcInstalled()
        return when {
            wantBox64 && isBox64X64Installed() -> BionicTranslatorMode.BOX64_X64
            isArm64EcInstalled() -> BionicTranslatorMode.FEX_ARM64EC
            else -> BionicTranslatorMode.BOX64_X64
        }
    }

    fun missingSummary(): String {
        val missing = mutableListOf<String>()
        if (!File(usrLibDir, "libX11.so").exists()) missing.add("usr/lib/libX11.so")
        if (!File(usrLibDir, "libvulkan_wrapper.so").exists()) missing.add("usr/lib/libvulkan_wrapper.so")
        if (!box64Bin.isFile && !wineBin.isFile) {
            missing.add("usr/bin/box64+wine-x86_64 o wine(ARM64EC)")
        } else {
            if (!box64Bin.isFile) missing.add("usr/bin/box64")
            if (!wineX64Bin.isFile) missing.add("wine-x86_64/bin/wine")
        }
        return missing.joinToString(", ")
    }

    fun resolveBionicPrefixDir(
        gameId: String,
        mode: BionicTranslatorMode = BionicTranslatorMode.FEX_ARM64EC
    ): File {
        val base = when (mode) {
            BionicTranslatorMode.BOX64_X64 -> "prefixes_bionic_x64"
            BionicTranslatorMode.FEX_ARM64EC -> "prefixes_bionic"
        }
        return File(context.filesDir, "$base/$gameId").apply { mkdirs() }
    }

    /**
     * Garantiza permisos ejecutables, reescribe wrapper_icd.aarch64.json con ruta absoluta real,
     * crea enlaces dosdevices/ (C:, D:, Z:) e inyecta DXVK (x64 o ARM64EC Async) y FEXCore si aplica.
     */
    fun prepareEnvironment(
        prefixDir: File,
        gameFolder: String,
        mode: BionicTranslatorMode = BionicTranslatorMode.FEX_ARM64EC,
        onLog: (String) -> Unit
    ): Boolean {
        val ready = when (mode) {
            BionicTranslatorMode.BOX64_X64 -> isBox64X64Installed()
            BionicTranslatorMode.FEX_ARM64EC -> isArm64EcInstalled()
        }
        if (!ready) {
            onLog("WARN Bionic ($mode): faltan componentes (${missingSummary()}).")
            return false
        }

        when (mode) {
            BionicTranslatorMode.BOX64_X64 -> {
                runCatching { box64Bin.setExecutable(true, false) }
                File(wineX64Dir, "bin").listFiles()?.forEach { f ->
                    if (f.isFile) runCatching { f.setExecutable(true, false) }
                }
                File(wineX64Dir, "lib/wine/x86_64-unix").listFiles()?.forEach { f ->
                    if (f.isFile && f.name.startsWith("wine") && !f.name.endsWith(".so")) {
                        runCatching { f.setExecutable(true, false) }
                    }
                }
                runCatching { wineX64Bin.setExecutable(true, false) }
                runCatching { wineserverX64Bin.setExecutable(true, false) }
                box64CacheDir.mkdirs()
            }
            BionicTranslatorMode.FEX_ARM64EC -> {
                File(wineDir, "bin").listFiles()?.forEach { f ->
                    if (f.isFile) runCatching { f.setExecutable(true, false) }
                }
                runCatching { wineBin.setExecutable(true, false) }
                runCatching { wineserverBin.setExecutable(true, false) }
            }
        }

        // Reescribir wrapper_icd.aarch64.json con la ruta absoluta real a libvulkan_wrapper.so
        // (wrapper provee WSI/DRI3 para libXlorie sobre el driver Vulkan del sistema)
        val wrapperSo = File(usrLibDir, "libvulkan_wrapper.so")
        wrapperIcdJson.parentFile?.mkdirs()
        wrapperIcdJson.writeText(
            """
            {
              "file_format_version": "1.0.0",
              "ICD": {
                "library_path": "${wrapperSo.absolutePath}",
                "api_version": "1.3.128"
              }
            }
            """.trimIndent() + "\n"
        )

        // Preparar estructura básica del prefijo Bionic + dosdevices (C:, D:, Z:)
        val driveC = File(prefixDir, "drive_c").apply { mkdirs() }
        val system32 = File(driveC, "windows/system32").apply { mkdirs() }
        val syswow64 = File(driveC, "windows/syswow64").apply { mkdirs() }
        File(prefixDir, "dxvk_cache").mkdirs()

        val dosdevices = File(prefixDir, "dosdevices").apply { mkdirs() }
        ensureSymlink(File(dosdevices, "c:"), "../drive_c")
        ensureSymlink(File(dosdevices, "z:"), "/")
        if (gameFolder.isNotBlank() && File(gameFolder).isDirectory) {
            ensureSymlink(File(dosdevices, "d:"), gameFolder)
        }

        when (mode) {
            BionicTranslatorMode.BOX64_X64 -> {
                // Inyectar DXVK 1.10.3 x64 estándar (sin FEXCore)
                injectDxvkDlls(dxvkX64Dir, system32, syswow64, "DXVK 1.10.3 x64", onLog)
            }
            BionicTranslatorMode.FEX_ARM64EC -> {
                // Inyectar FEXCore ARM64EC (libarm64ecfex.dll + libwow64fex.dll) en system32/
                val fexSys32 = File(fexCoreDir, "system32")
                if (fexSys32.isDirectory) {
                    var copied = 0
                    listOf("libarm64ecfex.dll", "libwow64fex.dll").forEach { name ->
                        val src = File(fexSys32, name)
                        val dst = File(system32, name)
                        if (src.isFile && (!dst.isFile || dst.length() != src.length())) {
                            src.copyTo(dst, overwrite = true)
                            copied++
                        }
                    }
                    if (copied > 0) onLog("Bionic FEXCore ARM64EC inyectado en system32 ($copied DLLs).")
                }
                // Inyectar DXVK 1.10.3 ARM64EC Async (si existe en dxvk-arm64ec/)
                injectDxvkDlls(dxvkArm64ecDir, system32, syswow64, "DXVK 1.10.3 ARM64EC Async", onLog)
            }
        }
        return true
    }

    private fun injectDxvkDlls(
        dxvkRoot: File,
        system32: File,
        syswow64: File,
        label: String,
        onLog: (String) -> Unit
    ) {
        if (!dxvkRoot.isDirectory) return
        val targets = listOf("d3d11.dll", "dxgi.dll", "d3d10core.dll", "d3d9.dll")
        val dir64 = listOf(
            File(dxvkRoot, "system32"),
            File(dxvkRoot, "x64"),
            File(dxvkRoot, "arm64ec")
        ).firstOrNull { it.isDirectory && File(it, "d3d11.dll").isFile }
        val dir32 = listOf(
            File(dxvkRoot, "syswow64"),
            File(dxvkRoot, "x32")
        ).firstOrNull { it.isDirectory && File(it, "d3d11.dll").isFile }

        var copied = 0
        if (dir64 != null) {
            targets.forEach { dll ->
                val src = File(dir64, dll)
                val dst = File(system32, dll)
                if (src.isFile && (!dst.isFile || dst.length() != src.length())) {
                    src.copyTo(dst, overwrite = true)
                    copied++
                }
            }
        }
        if (dir32 != null) {
            targets.forEach { dll ->
                val src = File(dir32, dll)
                val dst = File(syswow64, dll)
                if (src.isFile && (!dst.isFile || dst.length() != src.length())) {
                    src.copyTo(dst, overwrite = true)
                    copied++
                }
            }
        }
        if (copied > 0) {
            onLog("Bionic $label inyectado ($copied DLLs).")
        }
    }

    /**
     * Construye el comando nativo directo (SIN libproot.so) con afinidad opcional a núcleos grandes.
     */
    fun buildDirectCommand(
        spec: LaunchSpec,
        gameFolder: String,
        screenW: Int,
        screenH: Int,
        overrideExe: String?,
        bigCoreMaskHex: String?,
        mode: BionicTranslatorMode = BionicTranslatorMode.FEX_ARM64EC
    ): List<String> {
        val hasGameDir = gameFolder.isNotBlank() && File(gameFolder).isDirectory
        val targetExe = when {
            !overrideExe.isNullOrBlank() -> overrideExe
            hasGameDir -> "D:\\${spec.detection.executableName}"
            else -> spec.executablePath
        }
        val unityArgs = if (overrideExe.isNullOrBlank() && spec.detection.isUnityProject) {
            listOf(
                "-logFile", "-",
                "-popupwindow",
                "-screen-fullscreen", "0",
                "-screen-quality", "Fastest",
                "-screen-width", screenW.toString(),
                "-screen-height", screenH.toString(),
                "-force-d3d11"
            )
        } else {
            emptyList()
        }
        val runnerPrefix = when (mode) {
            BionicTranslatorMode.BOX64_X64 -> listOf(box64Bin.absolutePath, wineX64Bin.absolutePath)
            BionicTranslatorMode.FEX_ARM64EC -> listOf(wineBin.absolutePath)
        }
        val baseCmd = if (!overrideExe.isNullOrBlank()) {
            runnerPrefix + listOf("explorer", "/desktop=shell,${screenW}x${screenH}", targetExe)
        } else {
            runnerPrefix + listOf(targetExe) + unityArgs
        }
        val tasksetBin = File("/system/bin/taskset")
        return if (bigCoreMaskHex != null && tasksetBin.exists() && tasksetBin.canExecute()) {
            listOf(tasksetBin.absolutePath, bigCoreMaskHex) + baseCmd
        } else {
            baseCmd
        }
    }

    fun buildEnvironment(
        prefixDir: File,
        displayString: String,
        nativeLibDir: File,
        pulseSocketFile: File?,
        disableAudio: Boolean,
        mode: BionicTranslatorMode = BionicTranslatorMode.FEX_ARM64EC
    ): Map<String, String> {
        val env = linkedMapOf<String, String>()
        when (mode) {
            BionicTranslatorMode.BOX64_X64 -> {
                val wineUnixDir = File(wineX64Dir, "lib/wine/x86_64-unix")
                val ldPaths = listOf(
                    usrLibDir.absolutePath,
                    nativeLibDir.absolutePath,
                    "/system/lib64",
                    "/vendor/lib64"
                ).joinToString(":")
                val box64LdPaths = listOf(
                    wineUnixDir.absolutePath,
                    File(wineX64Dir, "lib").absolutePath,
                    x64LinuxGnuLibDir.absolutePath
                ).joinToString(":")

                env["LD_LIBRARY_PATH"] = ldPaths
                env["BOX64_PATH"] = File(wineX64Dir, "bin").absolutePath
                env["BOX64_LD_LIBRARY_PATH"] = box64LdPaths
                env["WINEDLLPATH"] = File(wineX64Dir, "lib/wine").absolutePath
                env["WINEPREFIX"] = prefixDir.absolutePath
                env["WINESERVER"] = wineserverX64Bin.absolutePath
                env["WINELOADER"] = wineX64Bin.absolutePath
                env["WINEDEBUG"] = "-all"
                env["WINEESYNC"] = "1"
                env["WINEFSYNC"] = "0"
                env["BOX64_DYNAREC"] = "1"
                env["BOX64_UNITYPLAYER"] = "1"
                env["BOX64_DYNAREC_STRONGMEM"] = "1"
                env["BOX64_DYNAREC_WEAKBARRIER"] = "2"
                env["BOX64_DYNAREC_BIGBLOCK"] = "3"
                env["BOX64_DYNAREC_SAFEFLAGS"] = "1"
                env["BOX64_DYNAREC_FASTNAN"] = "1"
                env["BOX64_DYNAREC_FASTROUND"] = "1"
                env["BOX64_DYNAREC_CALLRET"] = "1"
                env["BOX64_DYNAREC_WAIT"] = "0"
                env["BOX64_DYNACACHE"] = "1"
                env["BOX64_DYNACACHE_FOLDER"] = box64CacheDir.absolutePath
                env["BOX64_LOG"] = "0"
                env["BOX64_NOBANNER"] = "1"
                env["BOX64_NORCFILES"] = "1"
                env["DXVK_HUD"] = "fps"
                env["DXVK_LOG_LEVEL"] = "none"
            }
            BionicTranslatorMode.FEX_ARM64EC -> {
                val wineUnixDir = File(wineDir, "lib/wine/aarch64-unix")
                val ldPaths = listOf(
                    usrLibDir.absolutePath,
                    wineUnixDir.absolutePath,
                    nativeLibDir.absolutePath,
                    "/system/lib64",
                    "/vendor/lib64"
                ).joinToString(":")

                env["LD_LIBRARY_PATH"] = ldPaths
                env["WINEDLLPATH"] = File(wineDir, "lib/wine").absolutePath
                env["WINEPREFIX"] = prefixDir.absolutePath
                env["WINESERVER"] = wineserverBin.absolutePath
                env["WINELOADER"] = wineBin.absolutePath
                env["WINEESYNC"] = "1"
                env["WINEFSYNC"] = "0"
                env["WINEDEBUG"] = "err+all,fixme-all"
                env["HODLL"] = "libarm64ecfex.dll"
                env["FEX_TSOENABLED"] = "1"
                env["FEX_X87REDUCEDPRECISION"] = "0"
                env["FEX_MULTIBLOCK"] = "0"
                env["WRAPPER_LOG_LEVEL"] = "info"
                env["DXVK_ASYNC"] = "1"
                env["DXVK_HUD"] = "fps,frametimes,drawcalls,submissions"
                env["DXVK_LOG_LEVEL"] = "info"
                env["DXVK_LOG_PATH"] = tmpDir.absolutePath
            }
        }

        env["DISPLAY"] = displayString
        env["TMPDIR"] = tmpDir.absolutePath
        env["XDG_RUNTIME_DIR"] = tmpDir.absolutePath
        env["HOME"] = homeDir.absolutePath
        env["LANG"] = "en_US.UTF-8"
        env["TERM"] = "xterm-256color"
        env["FONTCONFIG_PATH"] = File(bionicDir, "etc/fonts").absolutePath
        env["VK_ICD_FILENAMES"] = wrapperIcdJson.absolutePath
        env["VK_DRIVER_FILES"] = wrapperIcdJson.absolutePath
        env["DISABLE_EXTERNAL_FD"] = "1"
        env["WINEDLLOVERRIDES"] =
            "d3d11,dxgi,d3d10core,d3d9=n,b;winegstreamer=d;winemenubuilder.exe=d;mscoree=d;mshtml=d;winedbg.exe=d"
        env["DXVK_STATE_CACHE"] = "1"
        env["DXVK_STATE_CACHE_PATH"] = File(prefixDir, "dxvk_cache").absolutePath
        env["DXVK_CONFIG"] =
            "dxvk.maxChunkSize = 32; dxvk.maxMemoryBudget = 2048; d3d11.maxFeatureLevel = 11_0; dxgi.maxDeviceMemory = 2048; dxgi.maxSharedMemory = 2048; " +
                "dxgi.maxFrameLatency = 3; dxgi.syncInterval = 0; dxvk.numCompilerThreads = 4; " +
                "d3d11.allowMapFlagNoWait = True; d3d11.cachedDynamicResources = a; d3d11.maxImplicitDiscardSize = 1024; " +
                "d3d11.samplerAnisotropy = 0;"
        if (!disableAudio && pulseSocketFile != null) {
            env["PULSE_SERVER"] = "unix:${pulseSocketFile.absolutePath}"
            env["PULSE_LATENCY_MSEC"] = "150"
        }
        return env
    }

    private fun ensureSymlink(link: File, target: String) {
        runCatching {
            if (link.exists() || runCatching { Os.lstat(link.absolutePath); true }.getOrDefault(false)) {
                link.delete()
            }
            Os.symlink(target, link.absolutePath)
        }
    }
}
