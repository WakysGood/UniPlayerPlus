package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import android.system.Os
import java.io.File

data class ContainerStatus(
    val prootPath: String?,
    val hasProot: Boolean,
    val hasLibTalloc: Boolean,
    val hasLibAndroidShmem: Boolean,
    val hasLibXlorie: Boolean,
    val hasRootfs: Boolean,
    val missingRuntimes: List<RuntimeType>,
    val missingContainerComponents: List<String>
) {
    val isContainerReady: Boolean
        get() = hasProot && hasRootfs && hasLibTalloc && hasLibAndroidShmem

    val isFullyReady: Boolean
        get() = isContainerReady && missingRuntimes.isEmpty()
}

data class ProotCommandResult(
    val args: List<String>,
    val mode: String,
    val wineDir: File? = null,
    val box64Dir: File? = null,
    val wineBin: String? = null,
    val box64Bin: String? = null,
    val wineExecutable: Boolean = false,
    val box64Executable: Boolean = false
)

class EmbeddedContainerManager(private val context: Context) {

    private val runtimeManager = RuntimeManager(context)

    val containerDir: File
        get() = File(context.filesDir, "container").apply { mkdirs() }

    val rootfsDir: File
        get() = File(containerDir, "rootfs").apply { mkdirs() }

    val tmpDir: File
        get() = File(containerDir, "tmp").apply { mkdirs() }

    val binDir: File
        get() = File(containerDir, "bin").apply { mkdirs() }

    val nativeLibDir: File
        get() = File(context.applicationInfo.nativeLibraryDir)

    fun resolveProotBinary(): File? {
        val nativeProot = File(nativeLibDir, "libproot.so")
        if (nativeProot.exists() && nativeProot.canExecute()) return nativeProot

        val localProot = File(binDir, "proot")
        if (localProot.exists() && localProot.canExecute()) return localProot

        return null
    }

    fun hasBundledBaseContainer(): Boolean = runtimeManager.hasBundledBaseContainer()

    suspend fun ensureBundledContainerInstalled(
        onStatus: (String) -> Unit = {}
    ): Result<Float> {
        val currentRootfs = rootfsDir
        if (currentRootfs.exists() && currentRootfs.listFiles()?.isNotEmpty() == true) {
            return Result.success(runtimeManager.getRootfsSizeMb())
        }
        return runtimeManager.installBundledBaseContainer(onStatus)
    }

    fun resolveEffectiveRootfsDir(): File {
        val base = rootfsDir
        if (hasRootfsMarkers(base)) return base
        val children = base.listFiles()?.filter { it.isDirectory } ?: return base
        if (children.size == 1 && hasRootfsMarkers(children[0])) {
            return children[0]
        }
        return base
    }

    private fun hasRootfsMarkers(dir: File): Boolean {
        return File(dir, "bin").exists() ||
            File(dir, "usr/bin").exists() ||
            File(dir, "etc").exists()
    }

    fun findContainerShell(root: File = resolveEffectiveRootfsDir()): String? {
        return runtimeManager.findContainerShell(root)
    }

    fun isValidRootfsStructure(root: File = resolveEffectiveRootfsDir()): Boolean {
        return runtimeManager.isValidRootfsStructure(root)
    }

    fun resolveShellBinary(root: File = resolveEffectiveRootfsDir()): String? = findContainerShell(root)

    fun describeMissingShellDiagnostics(root: File = resolveEffectiveRootfsDir()): String {
        val binEntries = File(root, "bin").listFiles()?.map { it.name }?.sorted()?.take(20)
        val usrBinEntries = File(root, "usr/bin").listFiles()?.map { it.name }?.sorted()?.take(20)
        val binSummary = binEntries?.joinToString(", ")?.ifBlank { "(vacío)" } ?: "(no existe)"
        val usrBinSummary = usrBinEntries?.joinToString(", ")?.ifBlank { "(vacío)" } ?: "(no existe)"
        return "rootfs=${root.absolutePath} | /bin=[$binSummary] | /usr/bin=[$usrBinSummary]"
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val st = Os.lstat(file.absolutePath)
            (st.st_mode and 0xF000) == 0xA000
        } catch (_: Exception) {
            false
        }
    }

    fun checkEnvironment(): ContainerStatus {
        val prootFile = resolveProotBinary()
        val hasProot = prootFile != null
        val hasLibTalloc = File(nativeLibDir, "libtalloc.so").exists()
        val hasLibAndroidShmem = File(nativeLibDir, "libandroid-shmem.so").exists()
        val hasLibXlorie = File(nativeLibDir, "libXlorie.so").exists()
        val effectiveRootfs = resolveEffectiveRootfsDir()
        val hasRootfs = isValidRootfsStructure(effectiveRootfs)

        val missingContainer = mutableListOf<String>()
        if (!hasProot) missingContainer.add("libproot.so (PRoot embebido)")
        if (!hasLibTalloc) missingContainer.add("libtalloc.so")
        if (!hasLibAndroidShmem) missingContainer.add("libandroid-shmem.so")
        if (!hasLibXlorie) missingContainer.add("libXlorie.so (servidor X11 embebido)")
        if (!hasRootfs) {
            missingContainer.add("rootfs (filesDir/container/rootfs vacío o incompleto)")
        }

        val hasBuiltinWine = File(effectiveRootfs, "opt/wine/bin/wine").exists() ||
            File(effectiveRootfs, "opt/wine/bin/wine64").exists()
        val installedTypes = runtimeManager.listRuntimes()
            .filter { it.installed }
            .map { it.type }
            .toMutableSet()
        if (hasBuiltinWine) {
            installedTypes.add(RuntimeType.WINE)
        }
        val missingRuntimes = RuntimeType.entries.filter { it !in installedTypes }

        return ContainerStatus(
            prootPath = prootFile?.absolutePath,
            hasProot = hasProot,
            hasLibTalloc = hasLibTalloc,
            hasLibAndroidShmem = hasLibAndroidShmem,
            hasLibXlorie = hasLibXlorie,
            hasRootfs = hasRootfs,
            missingRuntimes = missingRuntimes,
            missingContainerComponents = missingContainer
        )
    }

    /**
     * Construye el comando autónomo de PRoot sin depender de Termux ni Termux:X11 externos.
     */
    fun buildStandaloneProotCommand(spec: LaunchSpec, gameFolder: String): List<String> {
        return buildStandaloneProotCommandDetailed(
            spec = spec,
            gameFolder = gameFolder,
            runtimes = runtimeManager.listRuntimes()
        ).args
    }

    /**
     * Construye el comando PRoot compatible tanto con rootfs Linux estándar (con /bin/sh)
     * como con rootfs mínimos de Winlator 11.3 (sin /bin/sh), montando Wine/Box64 en /opt/.
     */
    fun buildStandaloneProotCommandDetailed(
        spec: LaunchSpec,
        gameFolder: String,
        runtimes: List<RuntimePackage>,
        forceGlCore: Boolean = false,
        overrideExe: String? = null
    ): ProotCommandResult {
        val prootBinary = resolveProotBinary()?.absolutePath
            ?: File(nativeLibDir, "libproot.so").absolutePath
        val effectiveRootfs = resolveEffectiveRootfsDir()
        val rootfsShell = findContainerShell(effectiveRootfs)
        val androidShell = File("/system/bin/sh").takeIf { it.exists() && it.canExecute() }

        val args = mutableListOf(
            prootBinary,
            "--kill-on-exit",
            "--link2symlink",
            "-0",
            "-r", effectiveRootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${tmpDir.absolutePath}:/tmp",
            "-b", "${spec.prefixPath}:/mnt/prefix"
        )

        if (gameFolder.isNotBlank() && File(gameFolder).isDirectory) {
            args.add("-b")
            args.add("$gameFolder:/mnt/game")
        }

        val rawWineDir = (spec.selectedRuntimes[RuntimeType.WINE]
            ?: runtimes.firstOrNull { it.type == RuntimeType.WINE && it.installed && !it.extractedPath.isNullOrBlank() })
            ?.extractedPath?.let { File(it) }?.takeIf { it.isDirectory }
        val hasBuiltinWine = File(effectiveRootfs, "opt/wine/bin/wine").exists() ||
            File(effectiveRootfs, "opt/wine/bin/wine64").exists()
        val preferBuiltinWine = hasBuiltinWine && (
            spec.environmentVariables["UNI_WINE_PREFER_BUILTIN"] == "1" ||
                rawWineDir == null
            )
        val wineDir = if (preferBuiltinWine) null else resolveNestedWineDir(rawWineDir)
        val box64Dir = (spec.selectedRuntimes[RuntimeType.BOX64]
            ?: runtimes.firstOrNull { it.type == RuntimeType.BOX64 && it.installed && !it.extractedPath.isNullOrBlank() })
            ?.extractedPath?.let { File(it) }?.takeIf { it.isDirectory }
        val dxvkDir = (spec.selectedRuntimes[RuntimeType.DXVK]
            ?: runtimes.firstOrNull { it.type == RuntimeType.DXVK && it.installed && !it.extractedPath.isNullOrBlank() })
            ?.extractedPath?.let { File(it) }?.takeIf { it.isDirectory }
        val driverDir = (spec.selectedRuntimes[RuntimeType.TURNIP]
            ?: runtimes.firstOrNull { it.type == RuntimeType.TURNIP && it.installed && !it.extractedPath.isNullOrBlank() })
            ?.extractedPath?.let { File(it) }?.takeIf { it.isDirectory }

        val rootfsPrefix = effectiveRootfs.absolutePath + File.separator
        val usrLibHost = File(effectiveRootfs, "usr/lib")
        val etcHost = File(effectiveRootfs, "etc")
        val optHost = File(effectiveRootfs, "opt")
        val usrHost = File(effectiveRootfs, "usr")
        if (usrLibHost.isDirectory) {
            // Winlator glibc/wine tienen --prefix=/data/data/com.winlator/files/rootfs
            args.add("-b")
            args.add("${usrLibHost.absolutePath}:/data/data/com.winlator/files/rootfs/lib")
        }
        if (etcHost.isDirectory) {
            args.add("-b")
            args.add("${etcHost.absolutePath}:/data/data/com.winlator/files/rootfs/etc")
        }
        if (optHost.isDirectory) {
            args.add("-b")
            args.add("${optHost.absolutePath}:/data/data/com.winlator/files/rootfs/opt")
        }
        if (usrHost.isDirectory) {
            args.add("-b")
            args.add("${usrHost.absolutePath}:/data/data/com.winlator/files/rootfs/usr")
        }
        val shmDir = File(tmpDir, "shm").apply { mkdirs() }
        args.add("-b")
        args.add("${shmDir.absolutePath}:/dev/shm")
        args.add("-b")
        args.add("${tmpDir.absolutePath}:/data/data/com.winlator/files/rootfs/tmp")
        args.add("-b")
        args.add("${spec.prefixPath}:/data/data/com.winlator/files/rootfs/home/xuser/.wine")

        // Solo montar wineDir sobre /opt/wine si realmente contiene bin/wine (evita ocultar el Wine integrado del rootfs)
        if (wineDir != null && !wineDir.absolutePath.startsWith(rootfsPrefix)) {
            args.add("-b")
            args.add("${wineDir.absolutePath}:/opt/wine")
        }
        if (box64Dir != null && !box64Dir.absolutePath.startsWith(rootfsPrefix)) {
            args.add("-b")
            args.add("${box64Dir.absolutePath}:/opt/box64")
        }
        if (dxvkDir != null && !dxvkDir.absolutePath.startsWith(rootfsPrefix)) {
            args.add("-b")
            args.add("${dxvkDir.absolutePath}:/opt/dxvk")
        }
        if (driverDir != null && !driverDir.absolutePath.startsWith(rootfsPrefix)) {
            args.add("-b")
            args.add("${driverDir.absolutePath}:/opt/driver")
            val turnipLib = File(driverDir, "usr/lib/libvulkan_freedreno.so")
            if (turnipLib.isFile) {
                args.add("-b")
                args.add("${turnipLib.absolutePath}:/data/data/com.winlator/files/rootfs/lib/libvulkan_freedreno.so")
            }
        }
        val forceWineD3dBuiltin = spec.environmentVariables["WINEDLLOVERRIDES"]
            ?.contains("d3d11=b", ignoreCase = true) == true
        if (dxvkDir != null && !forceWineD3dBuiltin) {
            installDxvkDllsIntoPrefix(dxvkDir, File(spec.prefixPath))
        }

        val wineBin = findBinaryInside(wineDir, listOf("bin/wine", "bin/wine64", "usr/bin/wine", "wine", "wine64"), "/opt/wine")
            ?: findBinaryInside(effectiveRootfs, listOf("opt/wine/bin/wine", "opt/wine/bin/wine64", "usr/bin/wine", "bin/wine"), "")
        val box64Bin = findBinaryInside(box64Dir, listOf("usr/local/bin/box64", "usr/bin/box64", "bin/box64", "box64"), "/opt/box64")
            ?: findBinaryInside(effectiveRootfs, listOf("usr/local/bin/box64", "usr/bin/box64", "bin/box64"), "")

        // Asegurar permisos de ejecución (0755) en binarios críticos antes de ejecutar PRoot
        // (ej. Winlator almacena box64 con modo 0644 dentro de box64-0.4.4.tzst)
        ensureExecutable(File(effectiveRootfs, "usr/lib/ld-linux-aarch64.so.1"))
        ensureExecutable(File(effectiveRootfs, "lib/ld-linux-aarch64.so.1"))
        ensureExecutable(File(effectiveRootfs, "usr/lib/libGL.so.1.7.0"))
        ensureExecutablesInDir(File(effectiveRootfs, "opt/wine/bin"))
        ensureExecutablesInDir(File(effectiveRootfs, "opt/wine/lib/wine/x86_64-unix"))
        wineDir?.let {
            ensureExecutablesInDir(File(it, "bin"))
            ensureExecutablesInDir(File(it, "lib/wine/x86_64-unix"))
            ensureExecutablesInDir(File(it, "lib64/wine/x86_64-unix"))
        }
        box64Dir?.let { ensureExecutablesInDir(File(it, "usr/local/bin")) }
        box64Dir?.let { ensureExecutablesInDir(File(it, "usr/bin")) }
        box64Dir?.let { ensureExecutablesInDir(File(it, "bin")) }

        val hostWineFile = resolveHostBinary(wineBin, wineDir, effectiveRootfs, "/opt/wine")
        val hostBox64File = resolveHostBinary(box64Bin, box64Dir, effectiveRootfs, "/opt/box64")
        val wineExecOk = ensureExecutable(hostWineFile)
        val box64ExecOk = ensureExecutable(hostBox64File)

        val defaultPath = buildString {
            append("/opt/wine/bin:/opt/box64/usr/local/bin:/opt/box64/bin:/opt/box64:")
            append(DEFAULT_PROOT_PATH)
        }
        val envExports = buildList {
            add("export PATH=\"$defaultPath\"")
            add("export HOME=\"/root\"")
            add("export TMPDIR=\"/tmp\"")
            add("export LANG=\"en_US.UTF-8\"")
            add("export TERM=\"xterm-256color\"")
            spec.environmentVariables.entries.forEach { (k, v) ->
                val value = if (k == "WINEPREFIX") "/mnt/prefix" else v
                add("export $k=\"${value.replace("\"", "\\\"")}\"")
            }
        }.joinToString("; ")
        val saveLinkCmd = if (spec.saveInGameFolder) {
            "; GAME_SAVE_DIR=\"/mnt/game/Saves\"; " +
                "if [ -d \"/mnt/game/save\" ] && [ ! -d \"/mnt/game/Saves\" ]; then GAME_SAVE_DIR=\"/mnt/game/save\"; fi; " +
                "mkdir -p \"\$GAME_SAVE_DIR\" \"\$WINEPREFIX/drive_c/users/steamuser/AppData\"; " +
                "ln -sfn \"\$GAME_SAVE_DIR\" \"\$WINEPREFIX/drive_c/users/steamuser/AppData/LocalLow\""
        } else {
            ""
        }
        val shellCommand = "$envExports$saveLinkCmd; ${spec.command}"

        val mode: String
        when {
            rootfsShell != null -> {
                mode = "shell=rootfs ($rootfsShell)"
                val envBinary = listOf("/usr/bin/env", "/bin/env").firstOrNull { rel ->
                    val file = File(effectiveRootfs, rel.removePrefix("/"))
                    file.exists() || isSymlink(file)
                }
                args.addAll(
                    if (envBinary != null) {
                        listOf("-w", "/mnt/game", envBinary, "PATH=$defaultPath", rootfsShell, "-c", shellCommand)
                    } else {
                        listOf("-w", "/mnt/game", rootfsShell, "-c", shellCommand)
                    }
                )
            }
            box64Bin != null || wineBin != null -> {
                val hasGlibcLoader = File(effectiveRootfs, "usr/lib/ld-linux-aarch64.so.1").exists() ||
                    File(effectiveRootfs, "lib/ld-linux-aarch64.so.1").exists()
                val loaderPath = if (File(effectiveRootfs, "usr/lib/ld-linux-aarch64.so.1").exists()) {
                    "/usr/lib/ld-linux-aarch64.so.1"
                } else {
                    "/lib/ld-linux-aarch64.so.1"
                }
                mode = if (hasGlibcLoader && box64Bin != null) {
                    "shell=direct-exec (ld-linux)"
                } else {
                    "shell=direct-exec"
                }
                val hasMountedGameFolder = gameFolder.isNotBlank() && File(gameFolder).isDirectory
                val gameExe = when {
                    !overrideExe.isNullOrBlank() -> overrideExe
                    hasMountedGameFolder && wineBin != null -> "D:\\${spec.detection.executableName}"
                    else -> "/mnt/game/${spec.detection.executableName}"
                }
                val unityExtraArgs = if (overrideExe.isNullOrBlank() && spec.detection.isUnityProject) {
                    val forceResFile = File(tmpDir, ".uni_force_res")
                    val forced = if (forceResFile.isFile) runCatching { forceResFile.readText().trim() }.getOrNull() else null
                    val res = forced?.takeIf { it.contains("x") } ?: spec.environmentVariables["UNI_TARGET_RESOLUTION"]
                    val (wStr, hStr) = when {
                        res != null && res.contains("x") -> {
                            val parts = res.split("x")
                            if (parts.size == 2 && parts[0].toIntOrNull() != null && parts[1].toIntOrNull() != null) {
                                parts[0] to parts[1]
                            } else if (spec.detection.isPortrait) "480" to "854" else "854" to "480"
                        }
                        spec.detection.isPortrait -> "480" to "854"
                        else -> "854" to "480"
                    }
                    val base = listOf(
                        "-logFile", "-",
                        "-popupwindow",
                        "-screen-fullscreen", "0",
                        "-screen-quality", "Fastest",
                        "-screen-width", wStr,
                        "-screen-height", hStr
                    )
                    if (forceGlCore) base + "-force-glcore" else base + "-force-d3d11"
                } else {
                    emptyList()
                }
                val directCmd = when {
                    hasGlibcLoader && box64Bin != null && wineBin != null -> listOf(
                        "-w", "/mnt/game",
                        loaderPath,
                        "--library-path", "/data/data/com.winlator/files/rootfs/lib:/data/data/com.winlator/files/rootfs/lib/pulseaudio:/usr/lib:/usr/lib/pulseaudio:/lib",
                        box64Bin, wineBin, gameExe
                    ) + unityExtraArgs
                    hasGlibcLoader && box64Bin != null -> listOf(
                        "-w", "/mnt/game",
                        loaderPath,
                        "--library-path", "/data/data/com.winlator/files/rootfs/lib:/data/data/com.winlator/files/rootfs/lib/pulseaudio:/usr/lib:/usr/lib/pulseaudio:/lib",
                        box64Bin, gameExe
                    ) + unityExtraArgs
                    box64Bin != null && wineBin != null -> listOf("-w", "/mnt/game", box64Bin, wineBin, gameExe) + unityExtraArgs
                    wineBin != null -> listOf("-w", "/mnt/game", wineBin, gameExe) + unityExtraArgs
                    else -> listOf("-w", "/mnt/game", box64Bin!!, gameExe) + unityExtraArgs
                }
                args.addAll(directCmd)
            }
            androidShell != null -> {
                mode = "shell=/system/bin/sh"
                args.add("-b")
                args.add("/system/bin/sh:/usr/bin/sh")
                args.addAll(listOf("-w", "/mnt/game", "/usr/bin/sh", "-c", shellCommand))
            }
            else -> {
                mode = "shell=direct-exec"
                val hasMountedGameFolder = gameFolder.isNotBlank() && File(gameFolder).isDirectory
                val gameExe = if (hasMountedGameFolder && wineBin != null) {
                    "D:\\${spec.detection.executableName}"
                } else {
                    "/mnt/game/${spec.detection.executableName}"
                }
                args.addAll(listOf("-w", "/mnt/game", gameExe))
            }
        }

        return ProotCommandResult(
            args = args,
            mode = mode,
            wineDir = wineDir,
            box64Dir = box64Dir,
            wineBin = wineBin,
            box64Bin = box64Bin,
            wineExecutable = wineExecOk,
            box64Executable = box64ExecOk
        )
    }

    private fun installDxvkDllsIntoPrefix(dxvkDir: File, prefixDir: File) {
        val windowsDir = File(prefixDir, "drive_c/windows")
        if (!windowsDir.isDirectory) return
        listOf("system32", "syswow64").forEach { archSub ->
            val srcDir = File(dxvkDir, archSub)
            val dstDir = File(windowsDir, archSub)
            if (srcDir.isDirectory && dstDir.isDirectory) {
                srcDir.listFiles()?.forEach { dll ->
                    if (dll.isFile && dll.name.endsWith(".dll", ignoreCase = true)) {
                        val target = File(dstDir, dll.name)
                        if (!target.exists() || target.length() != dll.length()) {
                            runCatching {
                                dll.copyTo(target, overwrite = true)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveNestedWineDir(dir: File?): File? {
        if (dir == null || !dir.isDirectory) return null
        val markers = listOf("bin/wine", "bin/wine64", "usr/bin/wine", "wine", "wine64")
        if (markers.any { File(dir, it).exists() }) return dir
        val subDirs = dir.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (sub in subDirs) {
            if (markers.any { File(sub, it).exists() }) return sub
        }
        return null
    }

    private fun resolveHostBinary(
        containerPath: String?,
        mountedDir: File?,
        rootfs: File,
        mountPoint: String
    ): File? {
        if (containerPath.isNullOrBlank()) return null
        return if (mountedDir != null && containerPath.startsWith("$mountPoint/")) {
            File(mountedDir, containerPath.removePrefix("$mountPoint/"))
        } else {
            File(rootfs, containerPath.removePrefix("/"))
        }
    }

    private fun ensureExecutablesInDir(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { f ->
            if (f.isFile) ensureExecutable(f)
        }
    }

    private fun ensureExecutable(file: File?): Boolean {
        if (file == null || !file.exists()) return false
        try {
            Os.chmod(file.absolutePath, 493) // 0755 octal
        } catch (_: Exception) {
        }
        try {
            file.setExecutable(true, false)
        } catch (_: Exception) {
        }
        return file.canExecute()
    }

    private fun findBinaryInside(baseDir: File?, relativeCandidates: List<String>, containerMount: String): String? {
        if (baseDir == null || !baseDir.isDirectory) return null
        for (rel in relativeCandidates) {
            val candidate = File(baseDir, rel)
            if (candidate.exists() || isSymlink(candidate)) {
                return if (containerMount.isNotBlank()) "$containerMount/$rel" else "/$rel"
            }
        }
        return null
    }

    companion object {
        const val DEFAULT_PROOT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    }
}
