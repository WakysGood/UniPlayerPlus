package com.hawkyss.uniplayerplus.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hawkyss.uniplayerplus.runtime.RuntimeManager
import com.hawkyss.uniplayerplus.runtime.RuntimePackage
import com.hawkyss.uniplayerplus.runtime.RuntimeType
import com.hawkyss.uniplayerplus.ui.theme.UniWarning
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuntimesScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val runtimeManager = remember(context) { RuntimeManager(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var runtimes by remember { mutableStateOf(runtimeManager.listRuntimes()) }
    var rootfsInstalled by remember { mutableStateOf(runtimeManager.isRootfsInstalled()) }
    var rootfsValid by remember { mutableStateOf(runtimeManager.isValidRootfsStructure()) }
    var rootfsSizeMb by remember { mutableStateOf(runtimeManager.getRootfsSizeMb()) }
    val hasBundledContainer = remember(runtimeManager) { runtimeManager.hasBundledBaseContainer() }
    var showAddMenuDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var showRootfsUrlDialog by remember { mutableStateOf(false) }
    var urlDialogInitialType by remember { mutableStateOf(RuntimeType.WINE) }
    var pendingImportType by remember { mutableStateOf<RuntimeType?>(null) }
    var downloadErrorDialog by remember { mutableStateOf<Pair<RuntimeType, String>?>(null) }
    var reloadErrorDialog by remember { mutableStateOf<String?>(null) }
    var rootfsNeedsReload by remember { mutableStateOf(false) }
    var failedRuntimeIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var isBusy by remember { mutableStateOf(false) }
    var busyStatus by remember { mutableStateOf("") }
    var busyProgress by remember { mutableIntStateOf(-1) } // -1 = indeterminado

    fun refreshRootfsStatus() {
        rootfsInstalled = runtimeManager.isRootfsInstalled()
        rootfsValid = runtimeManager.isValidRootfsStructure()
        rootfsSizeMb = runtimeManager.getRootfsSizeMb()
    }

    fun showMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    fun startDownload(pkg: RuntimePackage) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            if (!pkg.bundledAssetPath.isNullOrBlank()) {
                busyProgress = -1
                busyStatus = "Instalando ${pkg.name}..."
                val result = runtimeManager.installBundledRuntime(
                    pkg = pkg,
                    onStatus = { status -> busyStatus = status }
                )
                isBusy = false
                busyProgress = -1
                busyStatus = ""
                result.fold(
                    onSuccess = { installed ->
                        runtimes = runtimeManager.listRuntimes()
                        showMessage("Instalado: ${installed.name} (${installed.type.displayName})")
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "falló la extracción del paquete incluido"
                        showMessage("Error: $msg")
                    }
                )
                return@launch
            }

            val targetPkg = if (pkg.downloadUrl.isNullOrBlank()) {
                busyProgress = -1
                busyStatus = "Buscando última versión..."
                val resolved = runtimeManager.resolveLatestReleaseUrl(pkg)
                val url = resolved.getOrElse { err ->
                    isBusy = false
                    busyProgress = -1
                    busyStatus = ""
                    val msg = err.message ?: "No se pudo encontrar la última versión."
                    downloadErrorDialog = pkg.type to msg
                    showMessage("Error: $msg")
                    return@launch
                }
                pkg.copy(downloadUrl = url)
            } else {
                pkg
            }

            busyProgress = 0
            busyStatus = "Descargando 0%..."
            val result = runtimeManager.downloadAndInstallRuntime(
                pkg = targetPkg,
                onProgress = { pct -> busyProgress = pct },
                onStatus = { status -> busyStatus = status }
            )
            isBusy = false
            busyProgress = -1
            busyStatus = ""
            result.fold(
                onSuccess = { installed ->
                    runtimes = runtimeManager.listRuntimes()
                    showMessage("Instalado: ${installed.name} (${installed.type.displayName})")
                },
                onFailure = { err ->
                    val msg = err.message ?: "falló la descarga o extracción"
                    downloadErrorDialog = pkg.type to msg
                    showMessage("Error: $msg")
                }
            )
        }
    }

    val rootfsPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null && !isBusy) {
            isBusy = true
            busyProgress = -1
            busyStatus = "Preparando rootfs..."
            scope.launch {
                val result = runtimeManager.importRootfs(
                    uri = uri,
                    onStatus = { status -> busyStatus = status }
                )
                isBusy = false
                busyProgress = -1
                busyStatus = ""
                result.fold(
                    onSuccess = { sizeMb ->
                        refreshRootfsStatus()
                        showMessage("Rootfs instalado (${String.format(Locale.US, "%.1f MB", sizeMb)})")
                    },
                    onFailure = { err ->
                        showMessage("Error al importar rootfs: ${err.message ?: "formato inválido"}")
                    }
                )
            }
        }
    }

    fun startBundledRootfsInstall(isReload: Boolean = false) {
        if (isBusy) return
        isBusy = true
        busyProgress = -1
        busyStatus = if (isReload) "Recargando contenedor base..." else "Instalando contenedor base incluido..."
        scope.launch {
            val result = runtimeManager.reinstallEmbeddedContainer(
                onStatus = { status -> busyStatus = status }
            )
            isBusy = false
            busyProgress = -1
            busyStatus = ""
            refreshRootfsStatus()
            result.fold(
                onSuccess = { (sizeMb, stats) ->
                    rootfsNeedsReload = false
                    showMessage(
                        "Contenedor base listo (${String.format(Locale.US, "%.1f MB", sizeMb)} · ${stats.summary()})"
                    )
                },
                onFailure = { err ->
                    rootfsNeedsReload = true
                    val msg = err.message ?: "falló la extracción"
                    reloadErrorDialog = "Error al recargar contenedor base (rootfs):\n\n$msg"
                }
            )
        }
    }

    fun startReextractRuntime(pkg: RuntimePackage) {
        if (isBusy) return
        isBusy = true
        busyProgress = -1
        busyStatus = "Recargando ${pkg.name}..."
        scope.launch {
            val result = runtimeManager.reextractRuntime(
                pkg = pkg,
                onStatus = { status -> busyStatus = status }
            )
            isBusy = false
            busyProgress = -1
            busyStatus = ""
            result.fold(
                onSuccess = { (updatedPkg, stats) ->
                    failedRuntimeIds = failedRuntimeIds - pkg.id
                    runtimes = runtimeManager.listRuntimes()
                    showMessage("Recargado ${updatedPkg.name} (${stats.summary()})")
                },
                onFailure = { err ->
                    failedRuntimeIds = failedRuntimeIds + pkg.id
                    val msg = err.message ?: "no disponible"
                    reloadErrorDialog = "Error al recargar ${pkg.name} (${pkg.type.displayName}):\n\n$msg"
                }
            )
        }
    }

    fun startRootfsDownload(url: String) {
        if (isBusy) return
        isBusy = true
        busyProgress = 0
        busyStatus = "Descargando rootfs 0%..."
        scope.launch {
            val result = runtimeManager.downloadAndInstallRootfs(
                urlString = url,
                onProgress = { pct -> busyProgress = pct },
                onStatus = { status -> busyStatus = status }
            )
            isBusy = false
            busyProgress = -1
            busyStatus = ""
            result.fold(
                onSuccess = { sizeMb ->
                    refreshRootfsStatus()
                    showMessage("Rootfs instalado (${String.format(Locale.US, "%.1f MB", sizeMb)})")
                },
                onFailure = { err ->
                    showMessage("Error al descargar rootfs: ${err.message ?: "falló la descarga o extracción"}")
                }
            )
        }
    }

    val packagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val type = pendingImportType
        pendingImportType = null
        if (uri != null && type != null) {
            isBusy = true
            busyProgress = -1
            busyStatus = "Preparando importación..."
            scope.launch {
                val result = runtimeManager.importRuntime(
                    uri = uri,
                    type = type,
                    onStatus = { status -> busyStatus = status }
                )
                isBusy = false
                busyProgress = -1
                busyStatus = ""
                result.fold(
                    onSuccess = { imported ->
                        runtimes = runtimeManager.listRuntimes()
                        showMessage("Importado: ${imported.name} (${type.displayName})")
                    },
                    onFailure = { err ->
                        showMessage("Error al importar: ${err.message ?: "formato inválido"}")
                    }
                )
            }
        }
    }

    val grouped = remember(runtimes) {
        RuntimeType.entries.associateWith { type ->
            runtimes.filter { it.type == type }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Complementos (Runtimes)",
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
                onClick = { if (!isBusy) showAddMenuDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Importar o descargar paquete"
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (isBusy) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = busyStatus.ifBlank { "Procesando..." },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (busyProgress in 0..100) {
                        LinearProgressIndicator(
                            progress = { busyProgress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = 96.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "header_rootfs") {
                    Text(
                        text = "Contenedor base",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                    )
                }
                item(key = "card_rootfs") {
                    RootfsCard(
                        installed = rootfsInstalled,
                        hasValidShell = rootfsValid,
                        showReloadButton = rootfsInstalled && (!rootfsValid || rootfsNeedsReload),
                        sizeMb = rootfsSizeMb,
                        hasBundledContainer = hasBundledContainer,
                        isBusy = isBusy,
                        onInstallBundled = { startBundledRootfsInstall(isReload = false) },
                        onReload = { startBundledRootfsInstall(isReload = true) },
                        onImportLocal = { rootfsPicker.launch(arrayOf("*/*")) },
                        onDownloadUrl = { showRootfsUrlDialog = true },
                        onDelete = {
                            runtimeManager.deleteRootfs()
                            refreshRootfsStatus()
                            showMessage("Contenedor base (rootfs) eliminado")
                        }
                    )
                }
                RuntimeType.entries.forEach { type ->
                    val itemsForType = grouped[type].orEmpty()
                    if (itemsForType.isNotEmpty()) {
                        item(key = "header_${type.name}") {
                            Text(
                                text = type.displayName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(itemsForType, key = { it.id }) { pkg ->
                            val extractedBroken = !pkg.extractedPath.isNullOrBlank() &&
                                java.io.File(pkg.extractedPath).let { !it.exists() || it.listFiles().isNullOrEmpty() }
                            val needsReload = pkg.installed && (pkg.id in failedRuntimeIds || extractedBroken) &&
                                (!pkg.bundledAssetPath.isNullOrBlank() || !pkg.localPath.isNullOrBlank())
                            RuntimeCard(
                                pkg = pkg,
                                showReloadButton = needsReload,
                                isBusy = isBusy,
                                onDownload = { startDownload(pkg) },
                                onReload = { startReextractRuntime(pkg) },
                                onDelete = {
                                    runtimeManager.deleteRuntime(pkg)
                                    runtimes = runtimeManager.listRuntimes()
                                    showMessage("${pkg.name} eliminado")
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // Diálogo principal del botón +
    if (showAddMenuDialog) {
        AlertDialog(
            onDismissRequest = { showAddMenuDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Agregar paquete") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Descarga desde URL directa (.zip, .tar.gz, .tar.xz, .tzst) o importa un archivo local:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary)
                            .clickable {
                                showAddMenuDialog = false
                                urlDialogInitialType = RuntimeType.WINE
                                showUrlDialog = true
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudDownload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Descargar desde URL",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Importar archivo local como:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    RuntimeType.entries.forEach { type ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    showAddMenuDialog = false
                                    pendingImportType = type
                                    packagePicker.launch(arrayOf("*/*"))
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = type.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showAddMenuDialog = false }) {
                    Text(
                        text = "Cancelar",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }

    // Diálogo de error de recarga con botón para copiar log completo
    reloadErrorDialog?.let { errorLog ->
        AlertDialog(
            onDismissRequest = { reloadErrorDialog = null },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Error al recargar") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    Text(
                        text = errorLog,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(errorLog))
                        reloadErrorDialog = null
                        showMessage("Log copiado al portapapeles")
                    },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copiar log")
                }
            },
            dismissButton = {
                TextButton(onClick = { reloadErrorDialog = null }) {
                    Text("Cerrar", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        )
    }

    // Diálogo de error con acceso rápido a URL manual
    downloadErrorDialog?.let { (failedType, errorMessage) ->
        AlertDialog(
            onDismissRequest = { downloadErrorDialog = null },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("No se pudo descargar") },
            text = {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        downloadErrorDialog = null
                        urlDialogInitialType = failedType
                        showUrlDialog = true
                    },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text("Pegar URL manual")
                }
            },
            dismissButton = {
                TextButton(onClick = { downloadErrorDialog = null }) {
                    Text(
                        text = "Cerrar",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }

    // Diálogo para descargar rootfs desde URL directa
    if (showRootfsUrlDialog) {
        RootfsFromUrlDialog(
            onDismiss = { showRootfsUrlDialog = false },
            onConfirm = { url ->
                showRootfsUrlDialog = false
                startRootfsDownload(url)
            }
        )
    }

    // Diálogo para pegar URL directa de GitHub Releases
    if (showUrlDialog) {
        DownloadFromUrlDialog(
            initialType = urlDialogInitialType,
            onDismiss = { showUrlDialog = false },
            onConfirm = { url, type ->
                showUrlDialog = false
                val fileName = url.substringBefore("?").substringBefore("#").substringAfterLast("/")
                val lowerFile = fileName.lowercase()
                val isArchiveName = lowerFile.endsWith(".zip") ||
                    lowerFile.endsWith(".tar") ||
                    lowerFile.endsWith(".tar.zst") || lowerFile.endsWith(".tzst") || lowerFile.endsWith(".zst") ||
                    lowerFile.endsWith(".tar.gz") || lowerFile.endsWith(".tgz") ||
                    lowerFile.endsWith(".tar.xz") || lowerFile.endsWith(".txz")
                val pkg = RuntimePackage(
                    id = "url-${UUID.randomUUID()}",
                    name = if (isArchiveName) fileName.substringBeforeLast(".") else "",
                    type = type,
                    version = "",
                    installed = false,
                    sizeMb = 0f,
                    downloadUrl = url.trim()
                )
                startDownload(pkg)
            }
        )
    }
}

@Composable
private fun RootfsCard(
    installed: Boolean,
    hasValidShell: Boolean,
    showReloadButton: Boolean,
    sizeMb: Float,
    hasBundledContainer: Boolean,
    isBusy: Boolean,
    onInstallBundled: () -> Unit,
    onReload: () -> Unit,
    onImportLocal: () -> Unit,
    onDownloadUrl: () -> Unit,
    onDelete: () -> Unit
) {
    val sizeText = remember(sizeMb) {
        String.format(Locale.US, "%.1f MB", sizeMb)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Contenedor base (Rootfs ARM64)",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (installed) "$sizeText · filesDir/container/rootfs" else "filesDir/container/rootfs",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val statusText = when {
                        !installed -> "No instalado"
                        !hasValidShell -> "Incompleto / corrupto"
                        else -> "Instalado"
                    }
                    val statusColor = when {
                        !installed -> MaterialTheme.colorScheme.onSurfaceVariant
                        !hasValidShell -> UniWarning
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor
                    )
                }
            }
            if (installed) {
                if (hasBundledContainer && showReloadButton) {
                    IconButton(onClick = onReload, enabled = !isBusy) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Recargar rootfs",
                            tint = UniWarning
                        )
                    }
                }
                IconButton(onClick = onDelete, enabled = !isBusy) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Eliminar rootfs",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (hasBundledContainer) {
            Button(
                onClick = onInstallBundled,
                enabled = !isBusy,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Instalar contenedor base incluido",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onImportLocal,
                enabled = !isBusy,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (hasBundledContainer) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primary,
                    contentColor = if (hasBundledContainer) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(
                    text = if (installed) "Reemplazar local" else "Importar local",
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Button(
                onClick = onDownloadUrl,
                enabled = !isBusy,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
            ) {
                Text(
                    text = "Desde URL",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun RootfsFromUrlDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var urlText by remember { mutableStateOf("") }
    val validUrl = urlText.trim().let { it.startsWith("https://") || it.startsWith("http://") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { Text("Descargar Rootfs ARM64") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Pega un enlace directo (.tzst, .tar.xz, .tar.gz, .tar o .zip) para extraerlo en filesDir/container/rootfs:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    singleLine = true,
                    label = { Text("URL directa del Rootfs") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(urlText.trim()) },
                enabled = validUrl,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text("Descargar")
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

@Composable
private fun DownloadFromUrlDialog(
    initialType: RuntimeType = RuntimeType.WINE,
    onDismiss: () -> Unit,
    onConfirm: (String, RuntimeType) -> Unit
) {
    var urlText by remember { mutableStateOf("") }
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
    val validUrl = urlText.trim().let { it.startsWith("https://") || it.startsWith("http://") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { Text("Descargar desde URL") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    singleLine = true,
                    label = { Text("URL directa (.zip, .tar.gz, .tar.xz, .tzst)") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Tipo de runtime:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RuntimeType.entries.forEach { type ->
                        val active = selectedType == type
                        Text(
                            text = type.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .clickable { selectedType = type }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(urlText.trim(), selectedType) },
                enabled = validUrl,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text("Descargar")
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

@Composable
private fun RuntimeCard(
    pkg: RuntimePackage,
    showReloadButton: Boolean,
    isBusy: Boolean,
    onDownload: () -> Unit,
    onReload: () -> Unit,
    onDelete: () -> Unit
) {
    val sizeText = remember(pkg.sizeMb) {
        String.format(Locale.US, "%.1f MB", pkg.sizeMb)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pkg.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "v${pkg.version} · $sizeText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (pkg.installed) "Instalado" else "No instalado",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (pkg.installed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
        if (pkg.installed) {
            if (showReloadButton) {
                IconButton(onClick = onReload, enabled = !isBusy) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Recargar runtime",
                        tint = UniWarning
                    )
                }
            }
            IconButton(onClick = onDelete, enabled = !isBusy) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Eliminar runtime",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Button(
                onClick = onDownload,
                enabled = !isBusy,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(
                    text = if (!pkg.bundledAssetPath.isNullOrBlank()) "Instalar" else "Descargar",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}
