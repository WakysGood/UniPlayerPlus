package com.hawkyss.uniplayerplus.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hawkyss.uniplayerplus.core.GameIconExtractor
import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.StoragePathResolver
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

@Composable
fun AddGameDialog(
    initialGame: GameItem? = null,
    onDismiss: () -> Unit,
    onConfirm: (GameItem) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isEditing = initialGame != null

    var title by remember { mutableStateOf(initialGame?.title ?: "") }
    var executablePath by remember { mutableStateOf(initialGame?.executablePath ?: "") }
    var folderPath by remember { mutableStateOf(initialGame?.folderPath ?: "") }
    var saveFolderPath by remember {
        mutableStateOf(
            initialGame?.saveFolderPath?.ifBlank {
                StoragePathResolver.resolveDefaultSaveFolder(initialGame.folderPath)
            } ?: ""
        )
    }
    var iconUri by remember { mutableStateOf(initialGame?.iconUri) }
    var hasAllFilesAccess by remember { mutableStateOf(StoragePathResolver.hasAllFilesAccess(context)) }

    val executablePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Algunos proveedores no soportan permisos persistentes
            }
            val resolved = StoragePathResolver.resolveDocumentUri(context, uri)
            val displayName = if (resolved.isRealPosixPath) {
                File(resolved.executablePath).name
            } else {
                resolveDisplayName(context, uri) ?: uri.lastPathSegment ?: uri.toString()
            }

            executablePath = resolved.executablePath
            folderPath = resolved.folderPath
            saveFolderPath = resolved.saveFolderPath
            hasAllFilesAccess = StoragePathResolver.hasAllFilesAccess(context)

            if (title.isBlank()) {
                title = displayName.substringBeforeLast(".")
            }

            // Si el usuario no eligió ícono manualmente, intentar extraerlo automáticamente del juego/.exe
            if (iconUri.isNullOrBlank()) {
                scope.launch {
                    val autoIcon = GameIconExtractor.extractAndSaveIcon(
                        context = context,
                        executablePath = resolved.executablePath,
                        folderPath = resolved.folderPath
                    )
                    if (autoIcon != null && iconUri.isNullOrBlank()) {
                        iconUri = autoIcon
                    }
                }
            }
        }
    }

    val iconPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            iconUri = copyIconToInternalStorage(context, uri) ?: uri.toString()
        }
    }

    val canSubmit = title.isNotBlank() && executablePath.isNotBlank()
    val isRealPosix = executablePath.isNotBlank() && !executablePath.startsWith("content://")
    val isProotAccessible = isRealPosix && hasAllFilesAccess && File(executablePath).exists()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = if (isEditing) "Editar juego" else "Agregar juego",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("Nombre del juego") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                        cursorColor = MaterialTheme.colorScheme.primary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                // Selector de ejecutable (.exe)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { executablePicker.launch(arrayOf("*/*")) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (executablePath.isBlank()) {
                                "Seleccionar ejecutable (.exe)"
                            } else {
                                "Cambiar ejecutable (.exe)"
                            },
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (executablePath.isNotBlank()) {
                        Text(
                            text = executablePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Carpeta de guardados (opcional)
                OutlinedTextField(
                    value = saveFolderPath,
                    onValueChange = { saveFolderPath = it },
                    singleLine = true,
                    label = { Text("Carpeta de guardados (opcional)") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                        cursorColor = MaterialTheme.colorScheme.primary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                // Indicador de accesibilidad por PRoot y permiso de almacenamiento
                if (executablePath.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isProotAccessible) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.WarningAmber
                            },
                            contentDescription = null,
                            tint = if (isProotAccessible) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                isProotAccessible -> "Ruta accesible para PRoot"
                                !hasAllFilesAccess -> "Falta permiso \"Acceso a todos los archivos\""
                                !isRealPosix -> "Ruta content:// (PRoot requiere ruta real)"
                                else -> "El archivo no es accesible en esta ruta"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (!hasAllFilesAccess) {
                            TextButton(
                                onClick = {
                                    context.startActivity(StoragePathResolver.createAllFilesAccessIntent(context))
                                }
                            ) {
                                Text(
                                    text = "Conceder",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }

                // Selector opcional de ícono con vista previa
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { iconPicker.launch("image/*") },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GameIconView(
                        iconUri = iconUri,
                        modifier = Modifier.size(56.dp),
                        cornerRadius = 12.dp,
                        placeholderIconSize = 24.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (iconUri == null) "Elegir ícono (opcional)" else "Cambiar ícono",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (iconUri == null) "Toca para seleccionar imagen" else "Imagen seleccionada",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (iconUri != null) {
                        TextButton(onClick = { iconUri = null }) {
                            Text(
                                text = "Quitar",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val game = GameItem(
                        id = initialGame?.id ?: UUID.randomUUID().toString(),
                        title = title.trim(),
                        executablePath = executablePath.trim(),
                        folderPath = folderPath.trim(),
                        saveFolderPath = saveFolderPath.trim().ifBlank {
                            StoragePathResolver.resolveDefaultSaveFolder(folderPath.trim())
                        },
                        iconUri = iconUri,
                        engineType = initialGame?.engineType ?: "Unity",
                        lastPlayed = initialGame?.lastPlayed
                    )
                    onConfirm(game)
                },
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                shape = RoundedCornerShape(50)
            ) {
                Text(if (isEditing) "Guardar" else "Agregar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Cancelar",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }
}
