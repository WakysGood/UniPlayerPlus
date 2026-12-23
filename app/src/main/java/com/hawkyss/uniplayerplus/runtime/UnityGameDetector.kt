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
    val resolvedFolder: String?,
    val defaultScreenWidth: Int? = null,
    val defaultScreenHeight: Int? = null
) {
    val isPortrait: Boolean
        get() = defaultScreenWidth != null && defaultScreenHeight != null && defaultScreenHeight > defaultScreenWidth
}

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

        val nativeRes = if (isUnity) detectDefaultResolution(dataFolder) else null

        return UnityDetectionResult(
            isUnityProject = isUnity,
            backend = backend,
            architecture = architecture,
            executableName = executableName,
            resolvedFolder = folder.absolutePath,
            defaultScreenWidth = nativeRes?.first,
            defaultScreenHeight = nativeRes?.second
        )
    }

    /**
     * Lee defaultScreenWidth y defaultScreenHeight desde *_Data/globalgamemanagers
     * (usando app.info como ancla del bloque PlayerSettings) para detectar juegos verticales vs horizontales.
     */
    private fun detectDefaultResolution(dataFolder: File?): Pair<Int, Int>? {
        if (dataFolder == null || !dataFolder.isDirectory) return null
        val ggm = File(dataFolder, "globalgamemanagers")
        if (!ggm.isFile || ggm.length() <= 0L || ggm.length() > 8L * 1024L * 1024L) return null
        return try {
            val bytes = ggm.readBytes()
            val anchors = mutableListOf<ByteArray>()
            val appInfo = File(dataFolder, "app.info")
            if (appInfo.isFile) {
                appInfo.readLines()
                    .map { it.trim() }
                    .filter { it.length >= 2 }
                    .forEach { anchors.add(it.toByteArray(Charsets.UTF_8)) }
            }
            for (anchor in anchors) {
                val idx = indexOfBytes(bytes, anchor)
                if (idx < 0) continue
                // PlayerSettings guarda defaultScreenWidth y defaultScreenHeight justo después de company/productName
                val start = ((idx + anchor.size + 3) and 3.inv())
                val end = (idx + 320).coerceAtMost(bytes.size - 8)
                var off = start
                while (off <= end) {
                    val w = readLeInt(bytes, off)
                    val h = readLeInt(bytes, off + 4)
                    if (isPlausibleResolution(w, h)) {
                        return w to h
                    }
                    off += 4
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun isPlausibleResolution(w: Int, h: Int): Boolean {
        if (w !in 320..4320 || h !in 320..4320) return false
        val ratio = maxOf(w, h).toFloat() / minOf(w, h).toFloat()
        if (ratio > 2.6f) return false
        // Las resoluciones estándar de Unity suelen ser múltiplos de 8 o 10 (ej. 1080x1920, 1280x720, 1920x1080, 720x1280, 600x1024)
        return (w % 4 == 0) && (h % 4 == 0)
    }

    private fun readLeInt(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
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
