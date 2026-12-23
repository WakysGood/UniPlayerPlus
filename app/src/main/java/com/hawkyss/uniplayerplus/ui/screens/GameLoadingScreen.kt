package com.hawkyss.uniplayerplus.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hawkyss.uniplayerplus.core.GameItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

private data class GameLoadingVisuals(
    val icon: ImageBitmap?,
    val backgrounds: List<ImageBitmap>
)

@Composable
fun GameLoadingScreen(
    game: GameItem,
    progress: Float,
    isActive: Boolean,
    firstFrameReady: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Cargar ícono y capturas/portadas del juego fuera del hilo UI
    var visuals by remember(game.id, game.iconUri, game.folderPath) {
        mutableStateOf(GameLoadingVisuals(icon = null, backgrounds = emptyList()))
    }
    LaunchedEffect(game.id, game.iconUri, game.folderPath) {
        visuals = withContext(Dispatchers.IO) {
            loadGameLoadingVisuals(context, game)
        }
    }

    // Progreso fluido: avanza suavemente dentro de la fase actual sin congelarse ni saltar bruscamente
    var smoothTarget by remember(game.id) { mutableFloatStateOf(0.04f) }
    var dismissed by remember(game.id) { mutableStateOf(false) }

    LaunchedEffect(isActive, firstFrameReady) {
        if (!isActive && !firstFrameReady) {
            dismissed = true
        } else if (isActive && !firstFrameReady) {
            dismissed = false
        }
    }

    LaunchedEffect(progress, firstFrameReady, isActive) {
        if (!isActive && !firstFrameReady) return@LaunchedEffect
        if (firstFrameReady) {
            smoothTarget = 1f
            delay(380L)
            dismissed = true
            return@LaunchedEffect
        }
        if (isActive && !firstFrameReady && progress <= 0.06f) {
            smoothTarget = 0.04f
        }
        val floor = progress.coerceIn(0.04f, 0.94f)
        if (floor > smoothTarget) {
            smoothTarget = floor
        }
        val phaseCeiling = when {
            floor < 0.25f -> 0.24f
            floor < 0.55f -> 0.53f
            floor < 0.85f -> 0.83f
            else -> 0.96f
        }
        while (smoothTarget < phaseCeiling) {
            delay(450L)
            val remaining = phaseCeiling - smoothTarget
            smoothTarget = (smoothTarget + (remaining * 0.08f).coerceAtLeast(0.004f))
                .coerceAtMost(phaseCeiling)
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = smoothTarget.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "loading_progress"
    )

    val phaseText = remember(animatedProgress) {
        when {
            animatedProgress < 0.25f -> "Cargando archivos..."
            animatedProgress < 0.55f -> "Preparando recursos..."
            animatedProgress < 0.85f -> "Inicializando gráficos..."
            else -> "Iniciando..."
        }
    }
    val percentText = "${(animatedProgress * 100f).roundToInt().coerceIn(0, 100)}%"

    // Rotación suave de imágenes cada 5 segundos
    var currentBgIndex by remember(visuals.backgrounds.size) { mutableIntStateOf(0) }
    LaunchedEffect(visuals.backgrounds.size, dismissed) {
        if (visuals.backgrounds.size > 1 && !dismissed) {
            while (true) {
                delay(5000L)
                currentBgIndex = (currentBgIndex + 1) % visuals.backgrounds.size
            }
        }
    }

    // Entrada suave de la identidad del juego (fadeIn + ligero desplazamiento vertical)
    var identityVisible by remember(game.id) { mutableStateOf(false) }
    LaunchedEffect(game.id) {
        delay(80L)
        identityVisible = true
    }
    val identityAlpha by animateFloatAsState(
        targetValue = if (identityVisible) 1f else 0f,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "identity_alpha"
    )
    val identityOffsetY by animateFloatAsState(
        targetValue = if (identityVisible) 0f else 18f,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "identity_offset"
    )

    val cleanTitle = remember(game.title) {
        game.title
            .removeSuffix(".exe")
            .removeSuffix(".EXE")
            .trim()
            .ifBlank { game.title }
    }

    AnimatedVisibility(
        visible = !dismissed && (isActive || firstFrameReady),
        enter = fadeIn(animationSpec = tween(220)),
        exit = fadeOut(animationSpec = tween(400)),
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF000000))
        ) {
            // 1. Fondo dinámico con imágenes del juego o degradado radial sutil sobre negro puro
            if (visuals.backgrounds.isNotEmpty()) {
                Crossfade(
                    targetState = currentBgIndex.coerceIn(0, visuals.backgrounds.lastIndex),
                    animationSpec = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                    label = "loading_bg_crossfade"
                ) { idx ->
                    val bitmap = visuals.backgrounds[idx]
                    KenBurnsBackgroundImage(bitmap = bitmap)
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF141414), Color(0xFF000000)),
                                center = Offset.Unspecified,
                                radius = 900f
                            )
                        )
                )
            }

            // 2. Capa de degradado oscuro (oscurece bordes y zona inferior para contraste perfecto sin cajas)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0xFF000000).copy(alpha = 0.42f),
                            0.35f to Color(0xFF000000).copy(alpha = 0.24f),
                            0.68f to Color(0xFF000000).copy(alpha = 0.78f),
                            1.0f to Color(0xFF000000).copy(alpha = 0.96f)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to Color(0xFF000000).copy(alpha = 0.45f),
                            0.25f to Color.Transparent,
                            0.75f to Color.Transparent,
                            1.0f to Color(0xFF000000).copy(alpha = 0.45f)
                        )
                    )
            )

            // 3. Zona inferior: identidad del juego (izquierda) + barra de progreso real (borde a borde)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 42.dp, end = 42.dp, bottom = 32.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .alpha(identityAlpha)
                        .offset(y = identityOffsetY.dp)
                ) {
                    visuals.icon?.let { iconBmp ->
                        Image(
                            bitmap = iconBmp,
                            contentDescription = cleanTitle,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    }
                    Text(
                        text = cleanTitle,
                        color = Color(0xFFFFFFFF),
                        style = TextStyle(
                            fontSize = 28.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                            lineHeight = 32.sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = phaseText,
                        color = Color(0xFFA0A0A0),
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = 0.2.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = percentText,
                        color = Color(0xFFFFFFFF),
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                            letterSpacing = 0.3.sp
                        )
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Barra de progreso minimalista (3.5dp, pista blanca 15%, relleno blanco sólido)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFFFFFF).copy(alpha = 0.15f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress.coerceIn(0f, 1f))
                            .clip(CircleShape)
                            .background(Color(0xFFFFFFFF))
                    )
                }
            }
        }
    }
}

@Composable
private fun KenBurnsBackgroundImage(bitmap: ImageBitmap) {
    var zoomed by remember(bitmap) { mutableStateOf(false) }
    LaunchedEffect(bitmap) {
        zoomed = true
    }
    val scale by animateFloatAsState(
        targetValue = if (zoomed) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 5500, easing = LinearEasing),
        label = "ken_burns_scale"
    )
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    )
}

private fun loadGameLoadingVisuals(context: Context, game: GameItem): GameLoadingVisuals {
    val iconBmp = game.iconUri
        ?.takeIf { it.isNotBlank() }
        ?.let { decodeImageFromUriOrPath(context, it, maxDim = 256) }

    val candidateFiles = linkedSetOf<File>()
    val rootDir = when {
        game.folderPath.isNotBlank() -> File(game.folderPath)
        game.executablePath.isNotBlank() -> File(game.executablePath).parentFile
        else -> null
    }
    if (rootDir != null && rootDir.isDirectory) {
        collectImageFiles(rootDir, maxDepth = 3, out = candidateFiles)
    }

    val backgrounds = mutableListOf<ImageBitmap>()
    // Si el ícono personalizado es grande (portada/banner), incluirlo primero como fondo
    game.iconUri
        ?.takeIf { it.isNotBlank() }
        ?.let { uriStr ->
            val dims = readImageDimensions(context, uriStr)
            if (dims != null && dims.first >= 320 && dims.second >= 200) {
                decodeImageFromUriOrPath(context, uriStr, maxDim = 1280)?.let { backgrounds.add(it) }
            }
        }

    candidateFiles
        .sortedByDescending { it.length() }
        .forEach { file ->
            if (backgrounds.size >= 8) return@forEach
            val dims = readFileDimensions(file) ?: return@forEach
            if (dims.first >= 240 && dims.second >= 200) {
                decodeFileBitmap(file, maxDim = 1280)?.let { backgrounds.add(it) }
            }
        }

    return GameLoadingVisuals(icon = iconBmp, backgrounds = backgrounds)
}

private fun collectImageFiles(dir: File, maxDepth: Int, out: MutableSet<File>) {
    if (maxDepth < 0 || out.size >= 24) return
    val entries = runCatching { dir.listFiles() }.getOrNull() ?: return
    for (entry in entries) {
        if (out.size >= 24) break
        if (entry.isFile) {
            val lower = entry.name.lowercase()
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")) {
                out.add(entry)
            }
        } else if (entry.isDirectory && !entry.name.startsWith(".")) {
            collectImageFiles(entry, maxDepth - 1, out)
        }
    }
}

private fun readFileDimensions(file: File): Pair<Int, Int>? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, opts)
    if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
}.getOrNull()

private fun readImageDimensions(context: Context, uriOrPath: String): Pair<Int, Int>? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    if (uriOrPath.startsWith("content://") || uriOrPath.startsWith("file://")) {
        context.contentResolver.openInputStream(Uri.parse(uriOrPath))?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    } else {
        BitmapFactory.decodeFile(uriOrPath, opts)
    }
    if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
}.getOrNull()

private fun decodeFileBitmap(file: File, maxDim: Int): ImageBitmap? = runCatching {
    val dims = readFileDimensions(file) ?: return@runCatching null
    val sample = computeInSampleSize(dims.first, dims.second, maxDim)
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
}.getOrNull()

private fun decodeImageFromUriOrPath(context: Context, uriOrPath: String, maxDim: Int): ImageBitmap? = runCatching {
    val dims = readImageDimensions(context, uriOrPath) ?: return@runCatching null
    val sample = computeInSampleSize(dims.first, dims.second, maxDim)
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = if (uriOrPath.startsWith("content://") || uriOrPath.startsWith("file://")) {
        context.contentResolver.openInputStream(Uri.parse(uriOrPath))?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    } else {
        BitmapFactory.decodeFile(uriOrPath, opts)
    }
    bmp?.asImageBitmap()
}.getOrNull()

private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
    var sample = 1
    val largest = max(width, height)
    while (largest / (sample * 2) >= maxDim) {
        sample *= 2
    }
    return sample
}
