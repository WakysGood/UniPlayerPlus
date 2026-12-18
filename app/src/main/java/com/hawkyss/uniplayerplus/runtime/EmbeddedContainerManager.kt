package com.hawkyss.uniplayerplus.runtime

import android.content.Context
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

    fun checkEnvironment(): ContainerStatus {
        val prootFile = resolveProotBinary()
        val hasProot = prootFile != null
        val hasLibTalloc = File(nativeLibDir, "libtalloc.so").exists()
        val hasLibAndroidShmem = File(nativeLibDir, "libandroid-shmem.so").exists()
        val hasLibXlorie = File(nativeLibDir, "libXlorie.so").exists()
        val hasRootfs = rootfsDir.exists() && (rootfsDir.listFiles()?.isNotEmpty() == true)

        val missingContainer = mutableListOf<String>()
        if (!hasProot) missingContainer.add("libproot.so (PRoot embebido)")
        if (!hasLibTalloc) missingContainer.add("libtalloc.so")
        if (!hasLibAndroidShmem) missingContainer.add("libandroid-shmem.so")
        if (!hasLibXlorie) missingContainer.add("libXlorie.so (servidor X11 embebido)")
        if (!hasRootfs) missingContainer.add("rootfs (filesDir/container/rootfs)")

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

        val args = mutableListOf(
            prootBinary,
            "--kill-on-exit",
            "--link2symlink",
            "-0",
            "-r", rootfsDir.absolutePath,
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

        val envExports = spec.environmentVariables.entries.joinToString("; ") { (k, v) ->
            "export $k=\"${v.replace("\"", "\\\"")}\""
        }
        val saveLinkCmd = if (spec.saveInGameFolder) {
            "; GAME_SAVE_DIR=\"/mnt/game/Saves\"; " +
                "if [ -d \"/mnt/game/save\" ] && [ ! -d \"/mnt/game/Saves\" ]; then GAME_SAVE_DIR=\"/mnt/game/save\"; fi; " +
                "mkdir -p \"\$GAME_SAVE_DIR\" \"\$WINEPREFIX/drive_c/users/steamuser/AppData\"; " +
                "ln -sfn \"\$GAME_SAVE_DIR\" \"\$WINEPREFIX/drive_c/users/steamuser/AppData/LocalLow\""
        } else {
            ""
        }
        val shellCommand = "$envExports$saveLinkCmd; ${spec.command}"

        args.addAll(
            listOf(
                "-w", "/mnt/game",
                "/bin/sh", "-c", shellCommand
            )
        )
        return args
    }
}
