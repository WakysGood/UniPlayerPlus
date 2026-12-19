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

    fun resolveShellBinary(root: File = resolveEffectiveRootfsDir()): String? {
        val candidates = listOf("/bin/sh", "/usr/bin/sh", "/bin/bash", "/usr/bin/bash")
        return candidates.firstOrNull { rel ->
            val file = File(root, rel.removePrefix("/"))
            file.exists() || isSymlink(file)
        }
    }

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
        val hasRootfsFiles = effectiveRootfs.exists() && (effectiveRootfs.listFiles()?.isNotEmpty() == true)
        val hasShell = hasRootfsFiles && resolveShellBinary(effectiveRootfs) != null
        val hasRootfs = hasRootfsFiles && hasShell

        val missingContainer = mutableListOf<String>()
        if (!hasProot) missingContainer.add("libproot.so (PRoot embebido)")
        if (!hasLibTalloc) missingContainer.add("libtalloc.so")
        if (!hasLibAndroidShmem) missingContainer.add("libandroid-shmem.so")
        if (!hasLibXlorie) missingContainer.add("libXlorie.so (servidor X11 embebido)")
        if (!hasRootfsFiles) {
            missingContainer.add("rootfs (filesDir/container/rootfs)")
        } else if (!hasShell) {
            missingContainer.add("shell (/bin/sh no encontrado en rootfs; re-extrae el contenedor base en Runtimes para recrear symlinks)")
        }

        val installedTypes = runtimeManager.listRuntimes()
            .filter { it.installed }
            .map { it.type }
            .toSet()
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
        val prootBinary = resolveProotBinary()?.absolutePath
            ?: File(nativeLibDir, "libproot.so").absolutePath
        val effectiveRootfs = resolveEffectiveRootfsDir()
        val shellBinary = resolveShellBinary(effectiveRootfs) ?: "/bin/sh"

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

        val defaultPath = DEFAULT_PROOT_PATH
        val envExports = buildList {
            add("export PATH=\"$defaultPath\"")
            add("export HOME=\"/root\"")
            add("export TMPDIR=\"/tmp\"")
            add("export LANG=\"en_US.UTF-8\"")
            add("export TERM=\"xterm-256color\"")
            spec.environmentVariables.entries.forEach { (k, v) ->
                add("export $k=\"${v.replace("\"", "\\\"")}\"")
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

        val envBinary = listOf("/usr/bin/env", "/bin/env").firstOrNull { rel ->
            val file = File(effectiveRootfs, rel.removePrefix("/"))
            file.exists() || isSymlink(file)
        }

        args.addAll(
            if (envBinary != null) {
                listOf(
                    "-w", "/mnt/game",
                    envBinary, "PATH=$defaultPath",
                    shellBinary, "-c", shellCommand
                )
            } else {
                listOf(
                    "-w", "/mnt/game",
                    shellBinary, "-c", shellCommand
                )
            }
        )
        return args
    }

    companion object {
        const val DEFAULT_PROOT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    }
}
