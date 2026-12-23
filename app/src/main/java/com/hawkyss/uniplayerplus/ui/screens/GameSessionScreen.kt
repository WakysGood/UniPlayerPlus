package com.hawkyss.uniplayerplus.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import com.hawkyss.uniplayerplus.runtime.PointerMode
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.hawkyss.uniplayerplus.core.ControlLayout
import com.hawkyss.uniplayerplus.core.ControlLayoutRepository
import com.hawkyss.uniplayerplus.core.GameRepository
import com.hawkyss.uniplayerplus.core.GameSettings
import com.hawkyss.uniplayerplus.core.SettingsRepository
import com.hawkyss.uniplayerplus.core.VirtualControlConfig
import com.hawkyss.uniplayerplus.runtime.GameSessionManager
import com.hawkyss.uniplayerplus.runtime.SessionState
import com.hawkyss.uniplayerplus.ui.theme.UniError
import com.hawkyss.uniplayerplus.ui.theme.UniWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class OrientationMode(val label: String, val androidOrientation: Int) {
    LANDSCAPE("Horizontal", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
    REVERSE_LANDSCAPE("Horizontal invertida", ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
    PORTRAIT("Vertical", ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT)
}

private val KEY_OPTIONS = listOf(
    "ENTER", "ESC", "SPACE", "CTRL", "SHIFT", "ALT",
    "Z", "X", "C", "A", "S", "D", "W",
    "LEFT_CLICK", "RIGHT_CLICK", "TAB", "BACKSPACE"
)

@Composable
fun GameSessionScreen(
    gameId: String,
    onNavigateBack: () -> Unit,
    onNavigateToRuntimes: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val gameRepository = remember(context) { GameRepository(context) }
    val settingsRepository = remember(context) { SettingsRepository(context) }
    val layoutRepository = remember(context) { ControlLayoutRepository(context) }
    val sessionManager = remember(context) { GameSessionManager(context) }

    val game = remember(gameId) {
        gameRepository.loadGames().firstOrNull { it.id == gameId }
    }
    var currentSettings by remember(gameId) {
        mutableStateOf(settingsRepository.loadGameSettings(gameId))
    }
    var controlLayout by remember(gameId) {
        mutableStateOf(layoutRepository.loadLayout(gameId, currentSettings.controlsOpacity))
    }

    val state by sessionManager.state.collectAsState()
    val logs by sessionManager.logs.collectAsState()
    val launchSpec by sessionManager.launchSpec.collectAsState()
    val containerStatus by sessionManager.containerStatus.collectAsState()

    // Estados de interfaz (todo oculto por defecto menos el botón de control/gamepad)
    var controlsVisible by remember { mutableStateOf(false) }
    var editMode by remember { mutableStateOf(false) }
    var editingTargetId by remember { mutableStateOf<String?>(null) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var showDisplayDialog by remember { mutableStateOf(false) }
    var showTerminalPanel by remember { mutableStateOf(false) }
    var clearedLogOffset by remember { mutableIntStateOf(0) }
    var audioMuted by remember { mutableStateOf(false) }
    var avoidCutout by remember { mutableStateOf(true) }
    var scalingMode by remember { mutableStateOf("Llenar pantalla") }
    var orientationMode by remember(currentSettings.defaultLandscape) {
        mutableStateOf(
            if (currentSettings.defaultLandscape) OrientationMode.LANDSCAPE
            else OrientationMode.PORTRAIT
        )
    }

    // Modo de puntero (Táctil Directo vs Touchpad estilo Linux Mint) y sensibilidad
    var pointerMode by remember { mutableStateOf(sessionManager.inputController.pointerMode) }
    var touchpadSensitivity by remember { mutableFloatStateOf(sessionManager.inputController.touchpadSensitivity) }

    // Teclado virtual
    var virtualKeyboardVisible by remember { mutableStateOf(false) }
    var keyboardBuffer by remember { mutableStateOf("") }
    val keyboardFocusRequester = remember { FocusRequester() }

    // Primer frame gráfico confirmado, progreso real por fases y orientación detectada del juego
    val firstFrameConfirmed by sessionManager.firstFrameReady.collectAsState()
    val loadingProgress by sessionManager.loadingProgress.collectAsState()
    val detectedPortrait by sessionManager.detectedPortrait.collectAsState()

    LaunchedEffect(detectedPortrait) {
        when (detectedPortrait) {
            true -> orientationMode = OrientationMode.PORTRAIT
            false -> if (orientationMode == OrientationMode.PORTRAIT) {
                orientationMode = OrientationMode.LANDSCAPE
            }
            null -> Unit
        }
    }

    LaunchedEffect(scalingMode, state) {
        sessionManager.setScalingMode(scalingMode == "Ajustar")
    }

    // Orientación durante la sesión y pantalla completa inmersiva real (se reafirma al cambiar orientación)
    val previousOrientation = remember(activity) { activity?.requestedOrientation }
    LaunchedEffect(activity, orientationMode) {
        if (activity != null) {
            activity.requestedOrientation = orientationMode.androidOrientation
            val w = activity.window
            if (w != null) {
                val controller = WindowCompat.getInsetsController(w, view)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    w.attributes = w.attributes.apply {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
        }
    }
    DisposableEffect(Unit) {
        val window = activity?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousCutoutMode = if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode
        } else {
            null
        }

        if (window != null) {
            insetsController?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController?.hide(WindowInsetsCompat.Type.systemBars())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        onDispose {
            sessionManager.release()
            if (window != null) {
                insetsController?.show(WindowInsetsCompat.Type.systemBars())
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && previousCutoutMode != null) {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = previousCutoutMode
                    }
                }
            }
            if (activity != null && previousOrientation != null) {
                activity.requestedOrientation = previousOrientation
            }
        }
    }

    // Preparar sesión y extraer contenedor base incluido si hace falta (fuera del hilo UI)
    LaunchedEffect(game?.id) {
        if (game != null) {
            withContext(Dispatchers.IO) {
                gameRepository.updateGame(game.copy(lastPlayed = System.currentTimeMillis()))
                sessionManager.ensureBundledContainerIfNeeded()
                sessionManager.prepareSession(game, currentSettings)
            }
        }
    }

    val visibleLogs = remember(logs, clearedLogOffset) {
        if (clearedLogOffset <= logs.size) logs.drop(clearedLogOffset) else logs
    }

    fun handleVirtualButtonState(keyCode: String, pressed: Boolean) {
        sessionManager.inputController.dispatchVirtualControl(keyCode, pressed)
    }

    fun toggleSystemKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (!virtualKeyboardVisible) {
            virtualKeyboardVisible = true
            scope.launch {
                delay(80L)
                runCatching { keyboardFocusRequester.requestFocus() }
                imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            virtualKeyboardVisible = false
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        val density = LocalDensity.current
        val surfaceWidthPx = remember(maxWidth, density) { with(density) { maxWidth.toPx().coerceAtLeast(1f) } }
        val surfaceHeightPx = remember(maxHeight, density) { with(density) { maxHeight.toPx().coerceAtLeast(1f) } }

        // Superficie central conectada al servidor X11 embebido con OnTouchListener físico directo.
        // Envuelta en un Box negro con windowInsetsPadding(WindowInsets.displayCutout) cuando avoidCutout está activo
        // para que la cámara frontal nunca tape opciones del juego y las coordenadas de MotionEvent (locales a v) sean exactas.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .then(if (avoidCutout) Modifier.windowInsetsPadding(WindowInsets.displayCutout) else Modifier)
        ) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        setWillNotDraw(true)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setOnTouchListener { v, motionEvent ->
                            if (editMode || showQuickMenu || showTerminalPanel || showDisplayDialog) {
                                false
                            } else {
                                sessionManager.inputController.handleSurfaceTouch(motionEvent, v.width, v.height)
                            }
                        }
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                sessionManager.attachSurfaceHolder(holder)
                            }

                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                sessionManager.attachSurfaceHolder(holder, width, height)
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                sessionManager.attachSurfaceHolder(null)
                            }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Campo oculto para recibir teclas del teclado virtual de Android (IME)
        if (virtualKeyboardVisible) {
            BasicTextField(
                value = keyboardBuffer,
                onValueChange = { updated ->
                    if (updated.length > keyboardBuffer.length) {
                        val added = updated.substring(keyboardBuffer.length)
                        added.forEach { ch ->
                            sessionManager.inputController.dispatchCharacterTap(ch)
                        }
                    } else if (updated.length < keyboardBuffer.length) {
                        sessionManager.inputController.dispatchVirtualControl("BACKSPACE", true)
                        sessionManager.inputController.dispatchVirtualControl("BACKSPACE", false)
                    }
                    keyboardBuffer = updated.takeLast(32)
                },
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0f)
                    .focusRequester(keyboardFocusRequester)
                    .onPreviewKeyEvent { keyEv ->
                        val nativeKey = keyEv.nativeKeyEvent.keyCode
                        when (keyEv.type) {
                            KeyEventType.KeyDown -> sessionManager.inputController.dispatchAndroidKeyEvent(nativeKey, true)
                            KeyEventType.KeyUp -> sessionManager.inputController.dispatchAndroidKeyEvent(nativeKey, false)
                            else -> false
                        }
                    }
            )
        }

        // Si el juego no existe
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
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("Volver")
                }
            }
            return@BoxWithConstraints
        }

        // 1. Pantalla de carga cinematográfica estilo consola (sin textos técnicos ni cajas)
        val isLoadingActive = (state == SessionState.IDLE || state == SessionState.PREPARING || state == SessionState.RUNNING) &&
            !showTerminalPanel && !showQuickMenu
        GameLoadingScreen(
            game = game,
            progress = loadingProgress,
            isActive = isLoadingActive,
            firstFrameReady = firstFrameConfirmed,
            modifier = Modifier.fillMaxSize()
        )

        // Aviso discreto si terminó con ERROR o STOPPED sin frame
        if ((state == SessionState.ERROR || (state == SessionState.STOPPED && !firstFrameConfirmed)) &&
            !showTerminalPanel && !showQuickMenu
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF14171C).copy(alpha = 0.95f))
                    .border(
                        1.dp,
                        if (state == SessionState.ERROR) UniError.copy(alpha = 0.6f) else Color(0xFF333942),
                        RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 22.dp, vertical = 18.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = if (state == SessionState.ERROR) UniError else UniWarning,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = if (state == SessionState.ERROR) {
                            "No se pudo iniciar el juego."
                        } else {
                            "El juego se ha cerrado."
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Puedes revisar el registro si necesitas diagnóstico.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF9AA3B0),
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { showTerminalPanel = true },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text("Ver Terminal / Logs")
                        }
                        Button(
                            onClick = {
                                sessionManager.stopSession()
                                onNavigateBack()
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2B3038))
                        ) {
                            Text("Salir", color = Color.White)
                        }
                    }
                }
            }
        }

        // Aviso si falta el contenedor base (PRoot / rootfs) o runtimes
        if (state == SessionState.MISSING_RUNTIME && launchSpec != null && !showTerminalPanel && !showQuickMenu) {
            val warningScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 500.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                        .verticalScroll(warningScroll)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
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
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            onClick = { showTerminalPanel = true },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text("Ver Terminal / Logs")
                        }
                    }
                }
            }
        }

        // 6. Overlay de FPS opcional (esquina superior izquierda)
        if (currentSettings.showFpsCounter) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF141619).copy(alpha = 0.72f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "FPS: -- | ${state.label}",
                    color = Color(0xFFE6EDF3),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Barra superior del Modo Editar Botones (Guardar / Restablecer)
        AnimatedVisibility(
            visible = editMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF1E1E1E).copy(alpha = 0.9f))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Modo editar (arrastra o toca)",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium
                )
                Button(
                    onClick = {
                        layoutRepository.saveLayout(gameId, controlLayout)
                        editMode = false
                        editingTargetId = null
                        scope.launch {
                            snackbarHostState.showSnackbar("Diseño de controles guardado")
                        }
                    },
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Guardar", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(
                    onClick = {
                        controlLayout = layoutRepository.resetLayout(gameId, currentSettings.controlsOpacity)
                        editingTargetId = null
                        scope.launch {
                            snackbarHostState.showSnackbar("Controles restablecidos")
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Restablecer", color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // 2. Controles táctiles minimalistas translúcidos (D-Pad rombo + 4 botones circulares)
        // Redimensionamiento automático según orientación (Horizontal vs Vertical)
        if ((controlsVisible || editMode) && !showTerminalPanel) {
            val isPortraitScreen = maxHeight > maxWidth
            val responsiveScale = if (isPortraitScreen) {
                (maxWidth.value / 430f).coerceIn(0.72f, 0.92f)
            } else {
                (minOf(maxWidth.value, maxHeight.value) / 390f).coerceIn(0.88f, 1.12f)
            }
            // D-Pad en rombo (esquina inferior izquierda, arrastrable en modo edición)
            val dpadBaseDp = 128.dp
            val dpadSizeDp = dpadBaseDp * controlLayout.dpadScale * responsiveScale
            val dpadSizePx = with(density) { dpadSizeDp.toPx() }
            val dpadX = (controlLayout.dpadXPercent * surfaceWidthPx - dpadSizePx / 2f)
                .coerceIn(8f, (surfaceWidthPx - dpadSizePx - 8f).coerceAtLeast(8f))
            val dpadY = (controlLayout.dpadYPercent * surfaceHeightPx - dpadSizePx / 2f)
                .coerceIn(8f, (surfaceHeightPx - dpadSizePx - 8f).coerceAtLeast(8f))
            DiamondDpad(
                alpha = controlLayout.dpadAlpha,
                size = dpadSizeDp,
                editMode = editMode,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = dpadX.roundToInt(),
                            y = dpadY.roundToInt()
                        )
                    }
                    .then(
                        if (editMode) {
                            Modifier
                                .pointerInput(surfaceWidthPx, surfaceHeightPx) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        controlLayout = controlLayout.copy(
                                            dpadXPercent = (controlLayout.dpadXPercent + dragAmount.x / surfaceWidthPx).coerceIn(0.08f, 0.92f),
                                            dpadYPercent = (controlLayout.dpadYPercent + dragAmount.y / surfaceHeightPx).coerceIn(0.12f, 0.88f)
                                        )
                                    }
                                }
                                .clickable { editingTargetId = ControlLayout.DPAD_ID }
                        } else {
                            Modifier
                        }
                    ),
                onDirectionState = { dir, pressed ->
                    if (!editMode) {
                        handleVirtualButtonState(dir, pressed)
                    }
                }
            )

            // 4 botones circulares translúcidos (multitouch: pressed=true en DOWN, pressed=false en UP/CANCEL)
            controlLayout.buttons.forEach { btn ->
                val btnSizeDp = 52.dp * btn.scale * responsiveScale
                val btnSizePx = with(density) { btnSizeDp.toPx() }
                val btnX = (btn.xPercent * surfaceWidthPx - btnSizePx / 2f)
                    .coerceIn(8f, (surfaceWidthPx - btnSizePx - 8f).coerceAtLeast(8f))
                val btnY = (btn.yPercent * surfaceHeightPx - btnSizePx / 2f)
                    .coerceIn(8f, (surfaceHeightPx - btnSizePx - 8f).coerceAtLeast(8f))
                CircularActionButton(
                    config = btn,
                    size = btnSizeDp,
                    editMode = editMode,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = btnX.roundToInt(),
                                y = btnY.roundToInt()
                            )
                        }
                        .then(
                            if (editMode) {
                                Modifier
                                    .pointerInput(btn.id, surfaceWidthPx, surfaceHeightPx) {
                                        detectDragGestures { change, dragAmount ->
                                            change.consume()
                                            controlLayout = controlLayout.updateButton(btn.id) { current ->
                                                current.copy(
                                                    xPercent = (current.xPercent + dragAmount.x / surfaceWidthPx).coerceIn(0.05f, 0.95f),
                                                    yPercent = (current.yPercent + dragAmount.y / surfaceHeightPx).coerceIn(0.08f, 0.92f)
                                                )
                                            }
                                        }
                                    }
                                    .clickable { editingTargetId = btn.id }
                            } else {
                                Modifier.pointerInput(btn.id, btn.keyCode) {
                                    awaitPointerEventScope {
                                        var isDown = false
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val anyPressed = ev.changes.any { it.pressed }
                                            if (anyPressed && !isDown) {
                                                isDown = true
                                                handleVirtualButtonState(btn.keyCode, true)
                                            } else if (!anyPressed && isDown) {
                                                isDown = false
                                                handleVirtualButtonState(btn.keyCode, false)
                                            }
                                            ev.changes.forEach { it.consume() }
                                        }
                                    }
                                }
                            }
                        )
                )
            }
        }

        // 2. Barra vertical en esquina superior derecha (todo oculto por defecto menos gamepad)
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RightToolbarButton(
                icon = Icons.Rounded.SportsEsports,
                contentDescription = if (controlsVisible) "Ocultar controles" else "Mostrar controles",
                active = controlsVisible,
                onClick = {
                    val next = !controlsVisible
                    controlsVisible = next
                    if (!next) {
                        editMode = false
                        editingTargetId = null
                    }
                }
            )
            if (controlsVisible || editMode) {
                RightToolbarButton(
                    icon = Icons.Rounded.Edit,
                    contentDescription = "Editar botones",
                    active = editMode,
                    onClick = {
                        editMode = !editMode
                        if (editMode) {
                            controlsVisible = true
                            showQuickMenu = false
                        } else {
                            editingTargetId = null
                        }
                    }
                )
                RightToolbarButton(
                    icon = Icons.Rounded.AutoAwesome,
                    contentDescription = "Menú rápido",
                    active = showQuickMenu,
                    onClick = { showQuickMenu = !showQuickMenu }
                )
                RightToolbarButton(
                    icon = Icons.Rounded.Keyboard,
                    contentDescription = "Teclado virtual",
                    active = virtualKeyboardVisible,
                    onClick = { toggleSystemKeyboard() }
                )
            }
        }

        // 3. Menú rápido flotante centrado
        AnimatedVisibility(
            visible = showQuickMenu,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { showQuickMenu = false },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 360.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF1E1E1E).copy(alpha = 0.94f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {}
                        .padding(vertical = 14.dp, horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Menú rápido",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        IconButton(
                            onClick = { showQuickMenu = false },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Cerrar menú",
                                tint = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Selector de modo de puntero (Táctil Directo vs Touchpad estilo Linux Mint)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Modo de entrada",
                                color = Color.White.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.labelMedium
                            )
                            Text(
                                text = pointerMode.label,
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PointerMode.entries.forEach { mode ->
                                val selected = pointerMode == mode
                                Button(
                                    onClick = {
                                        pointerMode = mode
                                        sessionManager.inputController.pointerMode = mode
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF2B3038),
                                        contentColor = Color.White
                                    )
                                ) {
                                    Text(
                                        text = if (mode == PointerMode.TOUCH_DIRECT) "Táctil Directo" else "Touchpad",
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        if (pointerMode == PointerMode.TOUCHPAD_CURSOR) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Sensibilidad cursor",
                                    color = Color.White.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    text = String.format("%.2fx", touchpadSensitivity),
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            Slider(
                                value = touchpadSensitivity,
                                onValueChange = { v ->
                                    touchpadSensitivity = v
                                    sessionManager.inputController.touchpadSensitivity = v
                                },
                                valueRange = 0.5f..3.0f,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary
                                )
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1F2329))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Evitar cámara (Notch)",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                        )
                        Switch(
                            checked = avoidCutout,
                            onCheckedChange = { avoidCutout = it }
                        )
                    }

                    QuickMenuRow(
                        icon = if (audioMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        label = if (audioMuted) "Activar audio" else "Silenciar audio",
                        onClick = {
                            audioMuted = !audioMuted
                            sessionManager.recordVirtualInput(if (audioMuted) "AUDIO_MUTE" else "AUDIO_UNMUTE")
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    if (audioMuted) "Audio silenciado" else "Audio activado"
                                )
                            }
                        }
                    )
                    QuickMenuRow(
                        icon = Icons.Rounded.ScreenRotation,
                        label = "Rotar pantalla (${orientationMode.label})",
                        onClick = {
                            val values = OrientationMode.entries
                            val nextIdx = (values.indexOf(orientationMode) + 1) % values.size
                            orientationMode = values[nextIdx]
                        }
                    )
                    QuickMenuRow(
                        icon = Icons.Rounded.Edit,
                        label = "Remapear / Editar botones",
                        onClick = {
                            showQuickMenu = false
                            controlsVisible = true
                            editMode = true
                        }
                    )
                    QuickMenuRow(
                        icon = Icons.Rounded.Tune,
                        label = "Pantalla y FPS",
                        onClick = {
                            showQuickMenu = false
                            showDisplayDialog = true
                        }
                    )
                    QuickMenuRow(
                        icon = Icons.Rounded.Terminal,
                        label = "Terminal / Logs",
                        onClick = {
                            showQuickMenu = false
                            showTerminalPanel = true
                        }
                    )
                    QuickMenuRow(
                        icon = Icons.Rounded.AutoAwesome,
                        label = "Prueba de humo (winecfg)",
                        onClick = {
                            showQuickMenu = false
                            scope.launch(Dispatchers.IO) {
                                sessionManager.launchSmokeTest(game, currentSettings, "winecfg")
                            }
                            scope.launch {
                                snackbarHostState.showSnackbar("Iniciando prueba de humo: winecfg")
                            }
                        }
                    )
                    QuickMenuRow(
                        icon = Icons.Rounded.ExitToApp,
                        label = "Salir al lanzador",
                        tint = UniError,
                        onClick = {
                            showQuickMenu = false
                            sessionManager.stopSession()
                            onNavigateBack()
                        }
                    )
                }
            }
        }

        // Diálogo rápido de Pantalla y FPS
        if (showDisplayDialog) {
            DisplaySettingsDialog(
                settings = currentSettings,
                scalingMode = scalingMode,
                onDismiss = { showDisplayDialog = false },
                onApply = { updated, newScaling ->
                    currentSettings = updated
                    scalingMode = newScaling
                    settingsRepository.saveGameSettings(gameId, updated)
                    showDisplayDialog = false
                    scope.launch {
                        snackbarHostState.showSnackbar("Ajustes de pantalla guardados")
                    }
                }
            )
        }

        // Diálogo de edición de un botón o D-Pad
        editingTargetId?.let { targetId ->
            if (targetId == ControlLayout.DPAD_ID) {
                ControlPropertiesDialog(
                    title = "Editar D-Pad",
                    showKeyFields = false,
                    initialLabel = "D-Pad",
                    initialKeyCode = "",
                    initialScale = controlLayout.dpadScale,
                    initialAlpha = controlLayout.dpadAlpha,
                    onDismiss = { editingTargetId = null },
                    onApply = { _, _, scale, alpha ->
                        controlLayout = controlLayout.copy(dpadScale = scale, dpadAlpha = alpha)
                        editingTargetId = null
                    }
                )
            } else {
                val btn = controlLayout.buttons.firstOrNull { it.id == targetId }
                if (btn != null) {
                    ControlPropertiesDialog(
                        title = "Editar botón",
                        showKeyFields = true,
                        initialLabel = btn.keyLabel,
                        initialKeyCode = btn.keyCode,
                        initialScale = btn.scale,
                        initialAlpha = btn.alpha,
                        onDismiss = { editingTargetId = null },
                        onApply = { label, keyCode, scale, alpha ->
                            controlLayout = controlLayout.updateButton(btn.id) { current ->
                                current.copy(
                                    keyLabel = label.ifBlank { current.keyLabel },
                                    keyCode = keyCode.ifBlank { current.keyCode },
                                    scale = scale,
                                    alpha = alpha
                                )
                            }
                            editingTargetId = null
                        }
                    )
                }
            }
        }

        // 4. Apartado de Terminal para ver y copiar logs
        AnimatedVisibility(
            visible = showTerminalPanel,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            val listState = rememberLazyListState()
            LaunchedEffect(visibleLogs.size) {
                if (visibleLogs.isNotEmpty()) {
                    listState.animateScrollToItem(visibleLogs.lastIndex)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0A0D10))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF14181E))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Terminal,
                            contentDescription = null,
                            tint = Color(0xFF4ADE80),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Terminal / Logs (${visibleLogs.size})",
                            color = Color.White,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TerminalHeaderButton(
                            icon = Icons.Rounded.ContentCopy,
                            label = "Copiar todo",
                            onClick = {
                                val fullText = visibleLogs.joinToString("\n")
                                clipboardManager.setText(AnnotatedString(fullText))
                                scope.launch {
                                    snackbarHostState.showSnackbar("Logs copiados")
                                }
                            }
                        )
                        TerminalHeaderButton(
                            icon = Icons.Rounded.DeleteSweep,
                            label = "Limpiar",
                            onClick = { clearedLogOffset = logs.size }
                        )
                        TerminalHeaderButton(
                            icon = Icons.Rounded.Close,
                            label = "Cerrar",
                            onClick = { showTerminalPanel = false }
                        )
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (visibleLogs.isEmpty()) {
                        item {
                            Text(
                                text = "Sin registros por mostrar.",
                                color = Color(0xFF6E7681),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        items(visibleLogs) { line ->
                            Text(
                                text = line,
                                color = terminalLineColor(line),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                }
            }
        }

        // SnackbarHost para confirmaciones ("Logs copiados", "Diseño guardado", etc.)
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp)
        )
    }
}

private fun inferLoadingStage(state: SessionState, logs: List<String>): String {
    val last = logs.lastOrNull()?.lowercase().orEmpty()
    return when {
        state == SessionState.ERROR -> logs.lastOrNull() ?: "Ocurrió un error al iniciar la sesión."
        last.contains("rootfs") -> "Montando rootfs..."
        last.contains("prefijo") || last.contains("launch_env") -> "Preparando prefijo Wine..."
        last.contains("proot") || last.contains("box64") || last.contains("wine") -> "Iniciando Box64 / Wine..."
        last.contains("pulseaudio") -> "Preparando audio del contenedor..."
        state == SessionState.RUNNING -> "Esperando salida gráfica..."
        else -> "Preparando entorno de ejecución..."
    }
}

private fun terminalLineColor(line: String): Color {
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
            lower.contains("inválid") -> UniError

        lower.contains("warn") ||
            lower.contains("advertencia") ||
            lower.contains("falta") ||
            lower.contains("missing") ||
            lower.contains("timeout") -> UniWarning

        lower.contains("listo") ||
            lower.contains("iniciado") ||
            lower.contains("extraído") ||
            lower.contains("preparado") ||
            lower.contains("ok") -> Color(0xFF4ADE80)

        else -> Color(0xFFD8DEE9)
    }
}

@Composable
private fun RightToolbarButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                else Color(0xFF1E1E1E).copy(alpha = 0.75f)
            )
            .border(
                width = 1.dp,
                color = if (active) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun DiamondDpad(
    alpha: Float,
    size: androidx.compose.ui.unit.Dp,
    editMode: Boolean,
    modifier: Modifier = Modifier,
    onDirectionState: (String, Boolean) -> Unit
) {
    val keySize = size * 0.34f
    Box(
        modifier = modifier
            .size(size)
            .alpha(alpha.coerceIn(0.2f, 1f))
            .then(
                if (editMode) {
                    Modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(16.dp))
                } else {
                    Modifier
                }
            )
    ) {
        DpadKeyButton(
            icon = Icons.Rounded.KeyboardArrowUp,
            description = "Arriba",
            modifier = Modifier
                .size(keySize)
                .align(Alignment.TopCenter),
            onStateChange = { pressed -> onDirectionState("UP", pressed) }
        )
        DpadKeyButton(
            icon = Icons.Rounded.KeyboardArrowDown,
            description = "Abajo",
            modifier = Modifier
                .size(keySize)
                .align(Alignment.BottomCenter),
            onStateChange = { pressed -> onDirectionState("DOWN", pressed) }
        )
        DpadKeyButton(
            icon = Icons.Rounded.KeyboardArrowLeft,
            description = "Izquierda",
            modifier = Modifier
                .size(keySize)
                .align(Alignment.CenterStart),
            onStateChange = { pressed -> onDirectionState("LEFT", pressed) }
        )
        DpadKeyButton(
            icon = Icons.Rounded.KeyboardArrowRight,
            description = "Derecha",
            modifier = Modifier
                .size(keySize)
                .align(Alignment.CenterEnd),
            onStateChange = { pressed -> onDirectionState("RIGHT", pressed) }
        )
    }
}

@Composable
private fun DpadKeyButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    onStateChange: (Boolean) -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1E1E1E).copy(alpha = 0.85f))
            .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
            .pointerInput(description) {
                awaitPointerEventScope {
                    var isDown = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val anyPressed = ev.changes.any { it.pressed }
                        if (anyPressed && !isDown) {
                            isDown = true
                            onStateChange(true)
                        } else if (!anyPressed && isDown) {
                            isDown = false
                            onStateChange(false)
                        }
                        ev.changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun CircularActionButton(
    config: VirtualControlConfig,
    size: androidx.compose.ui.unit.Dp,
    editMode: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .alpha(config.alpha.coerceIn(0.2f, 1f))
            .clip(CircleShape)
            .background(Color(0xFF1E1E1E).copy(alpha = 0.8f))
            .border(
                width = if (editMode) 1.5.dp else 1.dp,
                color = if (editMode) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.26f),
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = config.keyLabel,
            color = Color.White,
            fontSize = if (config.keyLabel.length > 3) 9.sp else 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}

@Composable
private fun QuickMenuRow(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            color = tint,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
        )
    }
}

@Composable
private fun TerminalHeaderButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF21262D))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun DisplaySettingsDialog(
    settings: GameSettings,
    scalingMode: String,
    onDismiss: () -> Unit,
    onApply: (GameSettings, String) -> Unit
) {
    var resolution by remember(settings) { mutableStateOf(settings.resolutionLimit) }
    var fpsLimit by remember(settings) { mutableStateOf(settings.fpsLimit) }
    var showFps by remember(settings) { mutableStateOf(settings.showFpsCounter) }
    var scaling by remember(scalingMode) { mutableStateOf(scalingMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        titleContentColor = Color.White,
        textContentColor = Color(0xFFD0D7DE),
        title = { Text("Pantalla y FPS") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Resolución", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA3B0))
                OptionChipsRow(
                    options = listOf("720p", "1080p", "Nativa"),
                    selected = resolution,
                    onSelect = { resolution = it }
                )
                Text("Límite de FPS", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA3B0))
                OptionChipsRow(
                    options = listOf("30 FPS", "60 FPS", "Ilimitado"),
                    selected = fpsLimit,
                    onSelect = { fpsLimit = it }
                )
                Text("Escalado", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA3B0))
                OptionChipsRow(
                    options = listOf("Llenar pantalla", "Ajustar"),
                    selected = scaling,
                    onSelect = { scaling = it }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Mostrar contador de FPS", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                    Switch(checked = showFps, onCheckedChange = { showFps = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApply(
                        settings.copy(
                            resolutionLimit = resolution,
                            fpsLimit = fpsLimit,
                            showFpsCounter = showFps
                        ),
                        scaling
                    )
                },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text("Aplicar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = Color(0xFF9AA3B0))
            }
        }
    )
}

@Composable
private fun OptionChipsRow(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { opt ->
            val isSelected = selected.equals(opt, ignoreCase = true)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary else Color(0xFF2B3038)
                    )
                    .clickable { onSelect(opt) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = opt,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun ControlPropertiesDialog(
    title: String,
    showKeyFields: Boolean,
    initialLabel: String,
    initialKeyCode: String,
    initialScale: Float,
    initialAlpha: Float,
    onDismiss: () -> Unit,
    onApply: (String, String, Float, Float) -> Unit
) {
    var label by remember(initialLabel) { mutableStateOf(initialLabel) }
    var keyCode by remember(initialKeyCode) { mutableStateOf(initialKeyCode) }
    var scale by remember(initialScale) { mutableFloatStateOf(initialScale) }
    var alpha by remember(initialAlpha) { mutableFloatStateOf(initialAlpha) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        titleContentColor = Color.White,
        textContentColor = Color(0xFFD0D7DE),
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (showKeyFields) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it.take(8) },
                        singleLine = true,
                        label = { Text("Etiqueta") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color(0xFF444C56),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Tecla asignada: $keyCode", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA3B0))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KEY_OPTIONS.take(5).forEach { key ->
                            SmallKeyChip(key, keyCode == key) { keyCode = key }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KEY_OPTIONS.drop(5).take(5).forEach { key ->
                            SmallKeyChip(key, keyCode == key) { keyCode = key }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KEY_OPTIONS.drop(10).take(4).forEach { key ->
                            SmallKeyChip(key, keyCode == key) { keyCode = key }
                        }
                    }
                }
                Text("Tamaño (${String.format(java.util.Locale.US, "%.1fx", scale)})", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA3B0))
                Slider(
                    value = scale,
                    onValueChange = { scale = it },
                    valueRange = 0.6f..1.8f,
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary
                    )
                )
                Text("Opacidad (${(alpha * 100).roundToInt()}%)", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA3B0))
                Slider(
                    value = alpha,
                    onValueChange = { alpha = it },
                    valueRange = 0.2f..1.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary
                    )
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onApply(label.trim(), keyCode, scale, alpha) },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text("Aplicar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = Color(0xFF9AA3B0))
            }
        }
    )
}

@Composable
private fun SmallKeyChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val short = when (label) {
        "LEFT_CLICK" -> "LMB"
        "RIGHT_CLICK" -> "RMB"
        "BACKSPACE" -> "BKSP"
        else -> label
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else Color(0xFF2B3038))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(text = short, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium)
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
