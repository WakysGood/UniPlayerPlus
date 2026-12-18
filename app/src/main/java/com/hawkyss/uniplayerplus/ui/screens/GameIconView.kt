package com.hawkyss.uniplayerplus.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideogameAsset
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
fun GameIconView(
    iconUri: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    placeholderIconSize: Dp = 28.dp
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(cornerRadius)

    val bitmap by produceState<ImageBitmap?>(initialValue = null, iconUri) {
        value = if (!iconUri.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                decodeBitmapFromPathOrUri(context, iconUri)
            }
        } else {
            null
        }
    }

    if (bitmap != null) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    } else {
        Box(
            modifier = modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.surface)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline,
                    shape = shape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.VideogameAsset,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(placeholderIconSize)
            )
        }
    }
}

private fun decodeBitmapFromPathOrUri(context: Context, value: String): ImageBitmap? {
    return try {
        val stream = if (value.startsWith("content://") || value.startsWith("file://")) {
            context.contentResolver.openInputStream(Uri.parse(value))
        } else {
            File(value).takeIf { it.exists() }?.inputStream()
        }
        stream?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
    } catch (_: Exception) {
        null
    }
}

fun copyIconToInternalStorage(context: Context, sourceUri: Uri): String? {
    return try {
        val iconsDir = File(context.filesDir, "game_icons").apply { mkdirs() }
        val targetFile = File(iconsDir, "icon_${UUID.randomUUID()}.img")
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: return null
        targetFile.absolutePath
    } catch (_: Exception) {
        null
    }
}
