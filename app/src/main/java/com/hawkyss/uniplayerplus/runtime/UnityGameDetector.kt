package com.hawkyss.uniplayerplus.runtime

import java.io.File
import java.io.RandomAccessFile

enum class UnityBackend(val label: String) {
    MONO("MONO"),
    IL2CPP("IL2CPP"),
    UNKNOWN("DESCONOCIDO")
}

data class UnityDetectionResult(
    val isUnityProject: Boolean,
    val backend: UnityBackend,
    val architecture: String,
    val executableName: String,
    val resolvedFolder: String?
)

object UnityGameDetector {

    fun detect(executablePath: String, folderPath: String = ""): UnityDetectionResult {
        val execFile = executablePath.takeIf { it.isNotBlank() && !it.startsWith("content://") }
            ?.let { File(it) }
        val explicitFolder = folderPath.takeIf { it.isNotBlank() && !it.startsWith("content://") }
            ?.let { File(it) }

        val folder = when {
            explicitFolder != null && explicitFolder.isDirectory -> explicitFolder
            execFile?.parentFile?.isDirectory == true -> execFile.parentFile
            else -> null
        }

        val executableName = execFile?.name
            ?: executablePath.substringAfterLast("/").substringAfterLast("%2F").ifBlank { "game.exe" }

        if (folder == null || !folder.exists()) {
            return UnityDetectionResult(
                isUnityProject = false,
                backend = UnityBackend.UNKNOWN,
                architecture = detectPeArchitecture(execFile) ?: "x86_64",
                executableName = executableName,
                resolvedFolder = null
            )
        }

        val children = folder.listFiles().orEmpty()
        val hasUnityPlayerDll = children.any { it.isFile && it.name.equals("UnityPlayer.dll", ignoreCase = true) }
        val dataFolder = children.firstOrNull { it.isDirectory && it.name.endsWith("_Data", ignoreCase = true) }
        val isUnity = hasUnityPlayerDll || dataFolder != null

        val dataChildren = dataFolder?.listFiles().orEmpty()
        val hasMono = children.any { it.isDirectory && it.name.equals("MonoBleedingEdge", ignoreCase = true) } ||
            dataChildren.any { it.isDirectory && it.name.equals("Managed", ignoreCase = true) }
        val hasIl2Cpp = children.any { it.isFile && it.name.equals("GameAssembly.dll", ignoreCase = true) } ||
            dataChildren.any { it.isDirectory && it.name.equals("il2cpp_data", ignoreCase = true) }

        val backend = when {
            hasIl2Cpp -> UnityBackend.IL2CPP
            hasMono -> UnityBackend.MONO
            else -> UnityBackend.UNKNOWN
        }

        val architecture = detectPeArchitecture(execFile)
            ?: if (hasIl2Cpp || File(folder, "UnityCrashHandler64.exe").exists()) "x86_64" else "x86"

        return UnityDetectionResult(
            isUnityProject = isUnity,
            backend = backend,
            architecture = architecture,
            executableName = executableName,
            resolvedFolder = folder.absolutePath
        )
    }

    /**
     * Lee la cabecera PE básica de un ejecutable local para estimar si es x86_64 o x86.
     */
    private fun detectPeArchitecture(file: File?): String? {
        if (file == null || !file.exists() || !file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 0x40) return null
                val mz = raf.readUnsignedShort()
                if (mz != 0x4D5A) return null // "MZ"
                raf.seek(0x3C)
                val peOffset = Integer.reverseBytes(raf.readInt()).toLong()
                if (peOffset <= 0 || peOffset + 6 > raf.length()) return null
                raf.seek(peOffset)
                val peSig = Integer.reverseBytes(raf.readInt())
                if (peSig != 0x00004550) return null // "PE\0\0"
                val machine = java.lang.Short.reverseBytes(raf.readShort()).toInt() and 0xFFFF
                when (machine) {
                    0x8664 -> "x86_64"
                    0x014C -> "x86"
                    else -> "x86_64"
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
