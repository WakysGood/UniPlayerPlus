package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class RuntimeManager(private val context: Context) {

    private val baseDir: File
        get() = File(context.filesDir, "runtimes").apply { mkdirs() }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun folderFor(type: RuntimeType): File {
        return File(baseDir, type.folderName).apply { mkdirs() }
    }

    /**
     * Devuelve los paquetes recomendados por defecto (marcando installed=true si ya existe su archivo)
     * junto con cualquier paquete adicional importado manualmente por el usuario.
     */
    fun listRuntimes(): List<RuntimePackage> {
        val installedRecords = loadInstalledRecords()
            .filter { record -> record.localPath != null && File(record.localPath).exists() }

        // Sincronizar por si algún archivo se eliminó externamente
        saveInstalledRecords(installedRecords)

        val recommended = defaultRecommendedRuntimes().map { rec ->
            val match = installedRecords.firstOrNull {
                it.type == rec.type && it.name.equals(rec.name, ignoreCase = true)
            }
            if (match != null) match else rec
        }

        val customInstalled = installedRecords.filter { inst ->
            recommended.none { it.id == inst.id }
        }

        return recommended + customInstalled
    }

    /**
     * Importa un paquete local desde un Uri copiándolo a filesDir/runtimes/<tipo>/ sin descomprimir.
     */
    fun importRuntime(uri: Uri, type: RuntimeType): RuntimePackage? {
        return try {
            val fileName = sanitizeFileName(
                resolveDisplayName(uri) ?: "${type.folderName}_${System.currentTimeMillis()}.tar.xz"
            )
            val targetDir = folderFor(type)
            val targetFile = File(targetDir, fileName)

            context.contentResolver.openInputStream(uri)?.use { input ->
                targetFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return null

            val sizeMb = targetFile.length() / (1024f * 1024f)
            val version = inferVersion(fileName)
            val pkg = RuntimePackage(
                id = UUID.randomUUID().toString(),
                name = fileName.substringBeforeLast(".").ifBlank { fileName },
                type = type,
                version = version,
                installed = true,
                sizeMb = sizeMb,
                localPath = targetFile.absolutePath
            )

            val updated = loadInstalledRecords().filterNot { it.localPath == pkg.localPath } + pkg
            saveInstalledRecords(updated)
            pkg
        } catch (_: Exception) {
            null
        }
    }

    fun deleteRuntime(pkg: RuntimePackage): Boolean {
        var deleted = false
        pkg.localPath?.let { path ->
            val file = File(path)
            if (file.exists()) {
                deleted = file.delete()
            }
        }
        val updated = loadInstalledRecords().filterNot { it.id == pkg.id }
        saveInstalledRecords(updated)
        return deleted
    }

    /**
     * Elimina todos los paquetes de tiempo de ejecución en filesDir/runtimes/.
     */
    fun clearAllRuntimes(): Int {
        var count = 0
        RuntimeType.entries.forEach { type ->
            val dir = folderFor(type)
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.delete()) {
                    count++
                } else if (file.isDirectory && file.deleteRecursively()) {
                    count++
                }
            }
        }
        saveInstalledRecords(emptyList())
        return count
    }

    private fun defaultRecommendedRuntimes(): List<RuntimePackage> = listOf(
        RuntimePackage(
            id = "rec-wine-9.20",
            name = "Wine 9.20 (WoW64)",
            type = RuntimeType.WINE,
            version = "9.20",
            installed = false,
            sizeMb = 185f
        ),
        RuntimePackage(
            id = "rec-box64-0.3.0",
            name = "Box64 ARM64",
            type = RuntimeType.BOX64,
            version = "0.3.0",
            installed = false,
            sizeMb = 14f
        ),
        RuntimePackage(
            id = "rec-dxvk-2.4.1",
            name = "DXVK",
            type = RuntimeType.DXVK,
            version = "2.4.1",
            installed = false,
            sizeMb = 28f
        ),
        RuntimePackage(
            id = "rec-turnip-24.2",
            name = "Turnip Vulkan (Adreno)",
            type = RuntimeType.TURNIP,
            version = "24.2.0",
            installed = false,
            sizeMb = 9f
        )
    )

    private fun loadInstalledRecords(): List<RuntimePackage> {
        val raw = prefs.getString(KEY_INSTALLED, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    val type = runCatching {
                        RuntimeType.valueOf(o.optString("type"))
                    }.getOrNull() ?: continue
                    add(
                        RuntimePackage(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            type = type,
                            version = o.optString("version", "local"),
                            installed = true,
                            sizeMb = o.optDouble("sizeMb", 0.0).toFloat(),
                            localPath = o.optString("localPath").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveInstalledRecords(records: List<RuntimePackage>) {
        val array = JSONArray()
        records.forEach { pkg ->
            array.put(
                JSONObject().apply {
                    put("id", pkg.id)
                    put("name", pkg.name)
                    put("type", pkg.type.name)
                    put("version", pkg.version)
                    put("sizeMb", pkg.sizeMb.toDouble())
                    put("localPath", pkg.localPath ?: "")
                }
            )
        }
        prefs.edit().putString(KEY_INSTALLED, array.toString()).apply()
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun inferVersion(fileName: String): String {
        val match = Regex("""(\d+\.\d+(?:\.\d+)?)""").find(fileName)
        return match?.groupValues?.get(1) ?: "local"
    }

    companion object {
        private const val PREFS_NAME = "uniplayerplus_runtimes_prefs"
        private const val KEY_INSTALLED = "installed_runtimes_json"
    }
}
