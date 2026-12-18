package com.hawkyss.uniplayerplus.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.hawkyss.uniplayerplus.core.GameRepository
import com.hawkyss.uniplayerplus.core.SettingsRepository
import com.hawkyss.uniplayerplus.runtime.GameSessionManager
import com.hawkyss.uniplayerplus.runtime.SessionState
import com.hawkyss.uniplayerplus.ui.theme.UniError
import com.hawkyss.uniplayerplus.ui.theme.UniWarning

@Composable
fun GameSessionScreen(
    gameId: String,
    onNavigateBack: () -> Unit,
    onNavigateToRuntimes: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    val gameRepository = remember(context) { GameRepository(context) }
    val settingsRepository = remember(context) { SettingsRepository(context) }
    val sessionManager = remember(context) { GameSessionManager(context) }

    val game = remember(gameId) {
        gameRepository.loadGames().firstOrNull { it.id == gameId }
    }
    val settings = remember(gameId) {
        settingsRepository.loadGameSettings(gameId)
    }

    val state by sessionManager.state.collectAsState()
    val logs by sessionManager.logs.collectAsState()
    val launchSpec by sessionManager.launchSpec.collectAsState()
    val containerStatus by sessionManager.containerStatus.collectAsState()

    var showTopOverlay by remember { mutableStateOf(true) }
    var showLogsPanel by remember { mutableStateOf(false) }
    var controlsVisible by remember(settings.touchControlsEnabled, settings.visualNovelMode) {
        mutableStateOf(settings.touchControlsEnabled || settings.visualNovelMode)
    }

    // Orientación horizontal durante la sesión y restauración al salir
    DisposableEffect(activity, settings.defaultLandscape) {
        val previousOrientation = activity?.requestedOrientation
        if (settings.defaultLandscape && activity != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            sessionManager.stopSession()
            if (settings.defaultLandscape && activity != null && previousOrientation != null) {
                activity.requestedOrientation = previousOrientation
            }
        }
    }

    // Preparar sesión y actualizar última vez jugado
    LaunchedEffect(game?.id) {
        if (game != null) {
            gameRepository.updateGame(game.copy(lastPlayed = System.currentTimeMillis()))
            sessionManager.prepareSession(game, settings)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                showTopOverlay = !showTopOverlay
            }
    ) {
        // Superficie central lista para acoplar salida X11 / Vulkan
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Estado si el juego no existe en el repositorio
        if (game == null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "No se encontró el juego seleccionado.",
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleMedium
                )
                Button(
                    onClick = onNavigateBack,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text("Volver")
                }
            }
            return@Box
        }

        // Aviso limpio si falta el contenedor base (PRoot / rootfs) o runtimes
        if (state == SessionState.MISSING_RUNTIME && launchSpec != null) {
            val warningScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .align(if (showLogsPanel) Alignment.TopCenter else Alignment.Center)
                    .fillMaxWidth()
                    .then(
                        if (showLogsPanel) {
                            Modifier
                                .fillMaxHeight(0.54f)
                                .padding(top = 44.dp)
                        } else {
                            Modifier.padding(top = 44.dp, bottom = 16.dp)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 500.dp)
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(16.dp)
                        )
                        .verticalScroll(warningScroll)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "Componentes internos faltantes",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    val missingContainer = containerStatus?.missingContainerComponents.orEmpty()
                    if (missingContainer.isNotEmpty()) {
                        Text(
                            text = "Contenedor base: ${missingContainer.joinToString(", ")}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val missingNames = launchSpec!!.missingRuntimes.joinToString(", ") { it.displayName }
                    if (missingNames.isNotEmpty()) {
                        Text(
                            text = "Runtimes: $missingNames.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "El entorno es autónomo (sin apps externas). Se generó launch_env.sh en el prefijo dedicado.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = onNavigateToRuntimes,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text("Ir a Runtimes")
                        }
                        Button(
                            onClick = { showLogsPanel = !showLogsPanel },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text(if (showLogsPanel) "Ocultar logs" else "Ver logs")
                        }
                    }
                }
            }
        }

        // Overlay superior discreto (ocultable)
        AnimatedVisibility(
            visible = showTopOverlay,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = game.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = if (settings.showFpsCounter) "${state.label} · -- FPS" else state.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(onClick = { controlsVisible = !controlsVisible }) {
                        Icon(
                            imageVector = if (controlsVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = if (controlsVisible) "Ocultar controles" else "Mostrar controles",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    OverlayActionChip(
                        label = "Logs",
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = { showLogsPanel = !showLogsPanel }
                    )
                    OverlayActionChip(
                        label = "Salir",
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            sessionManager.stopSession()
                            onNavigateBack()
                        }
                    )
                }
            }
        }

        // Controles táctiles superpuestos
        if (controlsVisible) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .alpha(settings.controlsOpacity.coerceIn(0.2f, 1.0f)),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    VirtualControlButton(
                        label = "Menú (ESC)",
                        onClick = { sessionManager.recordVirtualInput("ESC") }
                    )
                    VirtualControlButton(
                        label = "Skip (Ctrl)",
                        onClick = { sessionManager.recordVirtualInput("CTRL") }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    VirtualControlButton(
                        label = "Atrás / Clic Der",
                        onClick = { sessionManager.recordVirtualInput("RIGHT_CLICK") }
                    )
                    VirtualControlButton(
                        label = "Clic / Avanzar",
                        highlighted = true,
                        onClick = { sessionManager.recordVirtualInput("LEFT_CLICK") }
                    )
                }
            }
        }

        // Panel inferior de logs en vivo
        AnimatedVisibility(
            visible = showLogsPanel,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.45f)
        ) {
            val listState = rememberLazyListState()
            LaunchedEffect(logs.size) {
                if (logs.isNotEmpty()) {
                    listState.animateScrollToItem(logs.lastIndex)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outline
                    )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Logs de sesión (${logs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(onClick = { showLogsPanel = false }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Cerrar logs",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    items(logs) { line ->
                        Text(
                            text = line,
                            color = logLineColor(line),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }
        }
    }
}

private fun logLineColor(line: String): Color {
    val lower = line.lowercase()
    return when {
        lower.contains("error") ||
            lower.contains("falló") ||
            lower.contains("fallo") ||
            lower.contains("fail") ||
            lower.contains("fatal") ||
            lower.contains("exception") ||
            lower.contains("crash") ||
            lower.contains("segfault") ||
            lower.contains("panic") ||
            lower.contains("denegad") ||
            lower.contains("denied") ||
            lower.contains("no existe") ||
            lower.contains("inválid") -> UniError

        lower.contains("warn") ||
            lower.contains("advertencia") ||
            lower.contains("falta") ||
            lower.contains("pendiente") ||
            lower.contains("problema") ||
            lower.contains("missing") ||
            lower.contains("no instalad") ||
            lower.contains("no encontrad") ||
            lower.contains("timeout") ||
            lower.contains("reintent") ||
            lower.contains("deprecated") -> UniWarning

        else -> Color.White
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

@Composable
private fun OverlayActionChip(
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun VirtualControlButton(
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val bg = if (highlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surface
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onPrimary,
            maxLines = 1
        )
    }
}
