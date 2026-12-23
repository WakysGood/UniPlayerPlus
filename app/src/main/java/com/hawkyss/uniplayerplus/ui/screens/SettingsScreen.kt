package com.hawkyss.uniplayerplus.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.GameRepository
import com.hawkyss.uniplayerplus.core.GameSettings
import com.hawkyss.uniplayerplus.core.RuntimeBackend
import com.hawkyss.uniplayerplus.core.SettingsRepository
import com.hawkyss.uniplayerplus.runtime.RuntimeManager
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class SettingsSection {
    APP,
    CONTROLS,
    UNITY,
    BOX64,
    GRAPHICS,
    AUDIO
}

private enum class ConfirmAction {
    RESET_DEFAULTS,
    CLEAR_RUNTIMES
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initialGameId: String? = null,
    onNavigateBack: () -> Unit,
    onNavigateToRuntimes: () -> Unit
) {
    val context = LocalContext.current
    val gameRepository = remember(context) { GameRepository(context) }
    val settingsRepository = remember(context) { SettingsRepository(context) }
    val runtimeManager = remember(context) { RuntimeManager(context) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun showMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val games = remember { gameRepository.loadGames() }
    // null representa "Todos" (configuración global)
    val initialSelectedGame: GameItem? = remember(games, initialGameId) {
        initialGameId?.let { id -> games.firstOrNull { it.id == id } }
    }
    var selectedGameId by remember { mutableStateOf(initialSelectedGame?.id) }
    var gameSelectorExpanded by remember { mutableStateOf(false) }

    val selectedGameLabel = remember(selectedGameId, games) {
        selectedGameId?.let { id -> games.firstOrNull { it.id == id }?.title } ?: "Todos"
    }

    // Estado de expansión de secciones (acordeón)
    var expandedSections by remember { mutableStateOf(setOf(SettingsSection.APP)) }

    fun toggleSection(section: SettingsSection) {
        expandedSections = if (section in expandedSections) {
            expandedSections - section
        } else {
            expandedSections + section
        }
    }

    fun loadForScope(gameId: String?): GameSettings {
        return if (gameId == null) {
            settingsRepository.loadGlobalSettings()
        } else {
            settingsRepository.loadGameSettings(gameId)
        }
    }

    val initialSettings = remember { loadForScope(initialSelectedGame?.id) }

    // Estado local: Configuración de la Aplicación
    var language by remember { mutableStateOf(initialSettings.language) }
    var defaultLandscape by remember { mutableStateOf(initialSettings.defaultLandscape) }
    var showFpsCounter by remember { mutableStateOf(initialSettings.showFpsCounter) }
    var gamesFolder by remember { mutableStateOf(initialSettings.gamesFolder) }
    var runtimeBackend by remember { mutableStateOf(initialSettings.runtimeBackend) }

    // Estado local: Gamepad / Controles
    var touchControlsEnabled by remember { mutableStateOf(initialSettings.touchControlsEnabled) }
    var controlsOpacity by remember { mutableFloatStateOf(initialSettings.controlsOpacity) }
    var visualNovelMode by remember { mutableStateOf(initialSettings.visualNovelMode) }

    // Estado local: Motor Unity
    var unityBackend by remember { mutableStateOf(initialSettings.unityBackend) }
    var wineVersion by remember { mutableStateOf(initialSettings.wineVersion) }
    var fullscreenMode by remember { mutableStateOf(initialSettings.fullscreenMode) }
    var saveInGameFolder by remember { mutableStateOf(initialSettings.saveInGameFolder) }

    // Estado local: Box64
    var box64Preset by remember { mutableStateOf(initialSettings.box64Preset) }
    var dynarecEnabled by remember { mutableStateOf(initialSettings.dynarecEnabled) }

    // Estado local: Gráficos (DXVK / Turnip)
    var graphicsDriver by remember { mutableStateOf(initialSettings.graphicsDriver) }
    var dxvkVersion by remember { mutableStateOf(initialSettings.dxvkVersion) }
    var resolutionLimit by remember { mutableStateOf(initialSettings.resolutionLimit) }
    var fpsLimit by remember { mutableStateOf(initialSettings.fpsLimit) }

    // Estado local: Audio
    var audioEngine by remember { mutableStateOf(initialSettings.audioEngine) }
    var muteInBackground by remember { mutableStateOf(initialSettings.muteInBackground) }

    var pendingConfirm by remember { mutableStateOf<ConfirmAction?>(null) }

    fun applySettingsToState(s: GameSettings) {
        language = s.language
        defaultLandscape = s.defaultLandscape
        showFpsCounter = s.showFpsCounter
        gamesFolder = s.gamesFolder
        runtimeBackend = s.runtimeBackend
        touchControlsEnabled = s.touchControlsEnabled
        controlsOpacity = s.controlsOpacity
        visualNovelMode = s.visualNovelMode
        unityBackend = s.unityBackend
        wineVersion = s.wineVersion
        fullscreenMode = s.fullscreenMode
        saveInGameFolder = s.saveInGameFolder
        box64Preset = s.box64Preset
        dynarecEnabled = s.dynarecEnabled
        graphicsDriver = s.graphicsDriver
        dxvkVersion = s.dxvkVersion
        resolutionLimit = s.resolutionLimit
        fpsLimit = s.fpsLimit
        audioEngine = s.audioEngine
        muteInBackground = s.muteInBackground
    }

    fun collectSettingsFromState(): GameSettings = GameSettings(
        language = language,
        defaultLandscape = defaultLandscape,
        showFpsCounter = showFpsCounter,
        gamesFolder = gamesFolder,
        runtimeBackend = runtimeBackend,
        touchControlsEnabled = touchControlsEnabled,
        controlsOpacity = controlsOpacity,
        visualNovelMode = visualNovelMode,
        unityBackend = unityBackend,
        wineVersion = wineVersion,
        fullscreenMode = fullscreenMode,
        saveInGameFolder = saveInGameFolder,
        box64Preset = box64Preset,
        dynarecEnabled = dynarecEnabled,
        graphicsDriver = graphicsDriver,
        dxvkVersion = dxvkVersion,
        resolutionLimit = resolutionLimit,
        fpsLimit = fpsLimit,
        audioEngine = audioEngine,
        muteInBackground = muteInBackground
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "UniPlayer+",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Volver",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    val current = collectSettingsFromState()
                    if (selectedGameId == null) {
                        settingsRepository.saveGlobalSettings(current)
                        showMessage("Configuración global guardada")
                    } else {
                        settingsRepository.saveGameSettings(selectedGameId!!, current)
                        showMessage("Guardado para $selectedGameLabel")
                    }
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(
                    imageVector = Icons.Rounded.Save,
                    contentDescription = "Guardar configuración"
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Selector desplegable superior: Juego seleccionado
            item {
                ExposedDropdownMenuBox(
                    expanded = gameSelectorExpanded,
                    onExpandedChange = { gameSelectorExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = selectedGameLabel,
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text("Juego seleccionado") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = gameSelectorExpanded)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            focusedTextColor = MaterialTheme.colorScheme.onBackground,
                            unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = gameSelectorExpanded,
                        onDismissRequest = { gameSelectorExpanded = false },
                        modifier = Modifier.background(MaterialTheme.colorScheme.surface)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Todos",
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            onClick = {
                                selectedGameId = null
                                applySettingsToState(loadForScope(null))
                                gameSelectorExpanded = false
                            }
                        )
                        games.forEach { game ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = game.title,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = {
                                    selectedGameId = game.id
                                    applySettingsToState(loadForScope(game.id))
                                    gameSelectorExpanded = false
                                }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // 1. Configuración de la Aplicación
            item {
                SettingsAccordionSection(
                    title = "Configuración de la Aplicación",
                    expanded = SettingsSection.APP in expandedSections,
                    onToggle = { toggleSection(SettingsSection.APP) }
                ) {
                    SettingsDropdownRow(
                        label = "Idioma",
                        options = listOf("Español", "English", "Português"),
                        selected = language,
                        onSelected = { language = it }
                    )
                    SettingsSwitchRow(
                        title = "Orientación horizontal por defecto",
                        subtitle = "Iniciar juegos en modo apaisado",
                        checked = defaultLandscape,
                        onCheckedChange = { defaultLandscape = it }
                    )
                    SettingsSwitchRow(
                        title = "Mostrar FPS",
                        subtitle = "Superposición de fotogramas por segundo",
                        checked = showFpsCounter,
                        onCheckedChange = { showFpsCounter = it }
                    )
                    SettingsInfoRow(
                        title = "Carpeta de juegos",
                        value = gamesFolder,
                        onClick = { showMessage("Selección de carpeta pendiente") }
                    )
                    SettingsDropdownRow(
                        label = "Backend de ejecución",
                        options = RuntimeBackend.entries.map { it.label },
                        selected = RuntimeBackend.fromId(runtimeBackend).label,
                        onSelected = { label ->
                            runtimeBackend = RuntimeBackend.entries.firstOrNull { it.label == label }?.id
                                ?: RuntimeBackend.BIONIC_NATIVE.id
                        }
                    )
                }
            }

            // 2. Configuración de Gamepad / Controles
            item {
                SettingsAccordionSection(
                    title = "Configuración de Gamepad / Controles",
                    expanded = SettingsSection.CONTROLS in expandedSections,
                    onToggle = { toggleSection(SettingsSection.CONTROLS) }
                ) {
                    SettingsSwitchRow(
                        title = "Controles táctiles en pantalla",
                        subtitle = "Mostrar botones virtuales al iniciar",
                        checked = touchControlsEnabled,
                        onCheckedChange = { touchControlsEnabled = it }
                    )
                    SettingsSliderRow(
                        title = "Opacidad de controles",
                        valueLabel = "${(controlsOpacity * 100).roundToInt()}%",
                        value = controlsOpacity,
                        valueRange = 0.2f..1.0f,
                        onValueChange = { controlsOpacity = it }
                    )
                    SettingsSwitchRow(
                        title = "Modo novela visual",
                        subtitle = "Optimizar clic y avance rápido con toques",
                        checked = visualNovelMode,
                        onCheckedChange = { visualNovelMode = it }
                    )
                }
            }

            // 3. Configuración del Motor Unity
            item {
                SettingsAccordionSection(
                    title = "Configuración del Motor Unity",
                    expanded = SettingsSection.UNITY in expandedSections,
                    onToggle = { toggleSection(SettingsSection.UNITY) }
                ) {
                    SettingsDropdownRow(
                        label = "Backend de scripting",
                        options = listOf("Automático", "Mono", "IL2CPP"),
                        selected = unityBackend,
                        onSelected = { unityBackend = it }
                    )
                    SettingsDropdownRow(
                        label = "Versión de Wine por defecto",
                        options = listOf("Wine 9.20 (WoW64)", "Wine 9.13", "Wine 8.21"),
                        selected = wineVersion,
                        onSelected = { wineVersion = it }
                    )
                    SettingsSwitchRow(
                        title = "Pantalla completa",
                        subtitle = if (fullscreenMode) "Modo pantalla completa" else "Modo ventana",
                        checked = fullscreenMode,
                        onCheckedChange = { fullscreenMode = it }
                    )
                    SettingsSwitchRow(
                        title = "Guardar partidas en la carpeta del juego",
                        subtitle = "Enlazar AppData/LocalLow del prefijo Wine hacia Saves/",
                        checked = saveInGameFolder,
                        onCheckedChange = { saveInGameFolder = it }
                    )
                }
            }

            // 4. Configuración de Box64
            item {
                SettingsAccordionSection(
                    title = "Configuración de Box64",
                    expanded = SettingsSection.BOX64 in expandedSections,
                    onToggle = { toggleSection(SettingsSection.BOX64) }
                ) {
                    SettingsDropdownRow(
                        label = "Preset de rendimiento",
                        options = listOf("Estabilidad", "Equilibrado", "Rendimiento"),
                        selected = box64Preset,
                        onSelected = { box64Preset = it }
                    )
                    SettingsSwitchRow(
                        title = "Dynarec habilitado",
                        subtitle = "Recompilador dinámico x86_64 a ARM64",
                        checked = dynarecEnabled,
                        onCheckedChange = { dynarecEnabled = it }
                    )
                }
            }

            // 5. Gráficos (DXVK / Turnip)
            item {
                SettingsAccordionSection(
                    title = "Gráficos (DXVK / Turnip)",
                    expanded = SettingsSection.GRAPHICS in expandedSections,
                    onToggle = { toggleSection(SettingsSection.GRAPHICS) }
                ) {
                    SettingsDropdownRow(
                        label = "Driver Vulkan / Turnip",
                        options = listOf("Turnip (Adreno)", "Vulkan del sistema", "VirGL"),
                        selected = graphicsDriver,
                        onSelected = { graphicsDriver = it }
                    )
                    SettingsDropdownRow(
                        label = "Versión de DXVK",
                        options = listOf("DXVK 2.4.1", "DXVK 2.3.1", "DXVK 1.10.3"),
                        selected = dxvkVersion,
                        onSelected = { dxvkVersion = it }
                    )
                    SettingsDropdownRow(
                        label = "Límite de resolución",
                        options = listOf("720p", "1080p", "Nativa"),
                        selected = resolutionLimit,
                        onSelected = { resolutionLimit = it }
                    )
                    SettingsDropdownRow(
                        label = "Límite de FPS",
                        options = listOf("30 FPS", "60 FPS", "Sin límite"),
                        selected = fpsLimit,
                        onSelected = { fpsLimit = it }
                    )
                }
            }

            // 6. Audio
            item {
                SettingsAccordionSection(
                    title = "Audio",
                    expanded = SettingsSection.AUDIO in expandedSections,
                    onToggle = { toggleSection(SettingsSection.AUDIO) }
                ) {
                    SettingsDropdownRow(
                        label = "Motor de audio",
                        options = listOf("PulseAudio", "ALSA", "AAudio"),
                        selected = audioEngine,
                        onSelected = { audioEngine = it }
                    )
                    SettingsSwitchRow(
                        title = "Silenciar en segundo plano",
                        subtitle = "Pausar salida de audio al minimizar la app",
                        checked = muteInBackground,
                        onCheckedChange = { muteInBackground = it }
                    )
                }
            }

            // Botones tipo píldora en la parte inferior, centrados
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PillActionButton(
                        text = "Restablecer valores predeterminados",
                        onClick = { pendingConfirm = ConfirmAction.RESET_DEFAULTS }
                    )
                    PillActionButton(
                        text = "Borrar paquetes de tiempo de ejecución",
                        onClick = { pendingConfirm = ConfirmAction.CLEAR_RUNTIMES }
                    )
                    PillActionButton(
                        text = "Importar Paquetes de Runtime",
                        onClick = onNavigateToRuntimes
                    )
                }
            }
        }
    }

    pendingConfirm?.let { action ->
        val (title, body, confirmLabel) = when (action) {
            ConfirmAction.RESET_DEFAULTS -> {
                val scopeText = if (selectedGameId == null) {
                    "la configuración global"
                } else {
                    "la configuración personalizada de $selectedGameLabel (heredará la global)"
                }
                Triple(
                    "Restablecer valores",
                    "¿Deseas restablecer $scopeText?",
                    "Restablecer"
                )
            }
            ConfirmAction.CLEAR_RUNTIMES -> Triple(
                "Borrar runtimes",
                "¿Deseas eliminar todos los paquetes de tiempo de ejecución instalados?",
                "Borrar"
            )
        }
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (action) {
                            ConfirmAction.RESET_DEFAULTS -> {
                                val resetValues = settingsRepository.resetSettings(selectedGameId)
                                applySettingsToState(resetValues)
                                val msg = if (selectedGameId == null) {
                                    "Configuración global restablecida"
                                } else {
                                    "Configuración de $selectedGameLabel restablecida"
                                }
                                showMessage(msg)
                            }
                            ConfirmAction.CLEAR_RUNTIMES -> {
                                val removed = runtimeManager.clearAllRuntimes()
                                val msg = if (removed == 0) {
                                    "No había paquetes de runtime instalados"
                                } else {
                                    "Se eliminaron $removed paquete(s) de runtime"
                                }
                                showMessage(msg)
                            }
                        }
                        pendingConfirm = null
                    }
                ) {
                    Text(
                        text = confirmLabel,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) {
                    Text(
                        text = "Cancelar",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }
}

@Composable
private fun SettingsAccordionSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Contraer sección" else "Expandir sección",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
            ) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outline,
                    thickness = 1.dp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline
            )
        )
    }
}

@Composable
private fun SettingsSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsDropdownRow(
    label: String,
    options: List<String>,
    selected: String,
    onSelected: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(MaterialTheme.colorScheme.surface)
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    onClick = {
                        onSelected(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun SettingsInfoRow(
    title: String,
    value: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PillActionButton(
    text: String,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        modifier = Modifier.widthIn(min = 260.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
