package com.hawkyss.uniplayerplus.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

data class ResolvedStoragePath(
    val executablePath: String,
    val folderPath: String,
    val saveFolderPath: String,
    val isRealPosixPath: Boolean,
    val isAccessibleByProot: Boolean
)

object StoragePathResolver {

    /**
     * Comprueba si la app tiene acceso real a /storage/emulated/0/ para que PRoot pueda montar carpetas.
     */
    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * Construye el Intent para abrir la pantalla de "Acceso a todos los archivos" en Android 11+.
     */
    fun createAllFilesAccessIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
            } catch (_: Exception) {
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            }
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        }
    }

    /**
     * Resuelve un Uri de OpenDocument o OpenDocumentTree a una ruta POSIX real cuando sea posible.
     */
    fun resolveDocumentUri(context: Context, uri: Uri): ResolvedStoragePath {
        val posixPath = resolvePosixPath(context, uri)
        if (posixPath != null) {
            val file = File(posixPath)
            val folder = if (DocumentsContract.isTreeUri(uri) && !DocumentsContract.isDocumentUri(context, uri)) {
                posixPath
            } else {
                file.parent ?: posixPath
            }
            val saveFolder = resolveDefaultSaveFolder(folder)
            val accessible = hasAllFilesAccess(context) && (file.exists() || File(folder).exists())
            return ResolvedStoragePath(
                executablePath = posixPath,
                folderPath = folder,
                saveFolderPath = saveFolder,
                isRealPosixPath = true,
                isAccessibleByProot = accessible
            )
        }

        // Fallback: no se pudo mapear a una ruta POSIX real
        return ResolvedStoragePath(
            executablePath = uri.toString(),
            folderPath = "",
            saveFolderPath = "",
            isRealPosixPath = false,
            isAccessibleByProot = false
        )
    }

    fun resolveDefaultSaveFolder(folderPath: String): String {
        if (folderPath.isBlank()) return ""
        val savesDir = File(folderPath, "Saves")
        val lowerSaveDir = File(folderPath, "save")
        return if (lowerSaveDir.exists() && !savesDir.exists()) {
            lowerSaveDir.absolutePath
        } else {
            savesDir.absolutePath
        }
    }

    fun isPathAccessibleByProot(context: Context, path: String): Boolean {
        if (path.isBlank() || path.startsWith("content://")) return false
        return hasAllFilesAccess(context) && File(path).exists()
    }

    private fun resolvePosixPath(context: Context, uri: Uri): String? {
        if ("file".equals(uri.scheme, ignoreCase = true)) {
            return uri.path
        }
        if (!"content".equals(uri.scheme, ignoreCase = true)) {
            return null
        }

        val authority = uri.authority ?: return null
        if (authority == "com.android.externalstorage.documents") {
            val docId = when {
                DocumentsContract.isDocumentUri(context, uri) ->
                    DocumentsContract.getDocumentId(uri)
                DocumentsContract.isTreeUri(uri) ->
                    DocumentsContract.getTreeDocumentId(uri)
                else -> return null
            }

            val split = docId.split(":", limit = 2)
            val volume = split.getOrNull(0).orEmpty()
            val relativePath = split.getOrNull(1).orEmpty()

            return if (volume.equals("primary", ignoreCase = true)) {
                val base = Environment.getExternalStorageDirectory().absolutePath
                if (relativePath.isBlank()) base else "$base/$relativePath"
            } else {
                // Volumen externo (tarjeta SD)
                val sdPath = "/storage/$volume"
                if (relativePath.isBlank()) sdPath else "$sdPath/$relativePath"
            }
        }

        return null
    }
}
