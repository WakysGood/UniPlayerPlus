package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import android.view.SurfaceHolder
import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.GameSettings
import com.hawkyss.uniplayerplus.core.RuntimeBackend
import com.winlator.xenvironment.components.VirGLRendererComponent
import com.winlator.xenvironment.components.VortekRendererComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

enum class SessionState(val label: String) {
    IDLE("Inactivo"),
    PREPARING("Preparando"),
    MISSING_RUNTIME("Faltan componentes"),
    RUNNING("En ejecución"),
    ERROR("Error"),
    STOPPED("Detenido")
}

class GameSessionManager(context: Context) {

    companion object {
        /**
         * Extensiones que WineD3D exige para anunciar feature level 10_0 (Unity D3D11 lo necesita como
         * mínimo). Se fuerzan en Mesa porque el host GLES suele carecer de ellas; su ausencia solo
         * afecta al clamp del depth bias / codificación de bits, sin romper el renderizado.
         */
        const val D3D10_REQUIRED_GL_EXTENSIONS =
            "GL_ARB_polygon_offset_clamp GL_EXT_polygon_offset_clamp GL_ARB_shader_bit_encoding"
    }

    private val filesDir: File = context.filesDir
    private val runtimeManager = RuntimeManager(context)
    private val containerManager = EmbeddedContainerManager(context)
    private val bionicManager = BionicContainerManager(context)
    private val configBuilder = LaunchConfigBuilder(filesDir)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val inputExecutor = Executors.newSingleThreadExecutor()

    private val sessionLock = Any()
    private var activeProcess: Process? = null
    private var x11Server: EmbeddedX11Server? = null
    private var lorieServer: LorieX11Server? = null
    private var virglServer: VirGLRendererComponent? = null
    private var vortekServer: VortekRendererComponent? = null
    private var pulseAudioServer: EmbeddedPulseAudioServer? = null
    private val debugBridge = LocalDebugBridge(sessionManager = this)
    val inputController = InputController(
        sinkProvider = { lorieServer ?: x11Server },
        onLog = { line -> appendLog(line) }
    )
    private var attachedSurfaceHolder: SurfaceHolder? = null
    @Volatile private var lastGame: GameItem? = null
    @Volatile private var lastSettings: GameSettings? = null
    @Volatile private var released = false

    init {
        debugBridge.start()
    }
    // Juegos cuyo arranque D3D11 (WineD3D) falló: se relanzan con -force-glcore
    private val glCoreFallbackGames: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var glCoreRetryScheduled = false
    private val inputPipeFile: File
        get() = File(containerManager.tmpDir, "input.fifo")

    private val _firstFrameReady = MutableStateFlow(false)
    val firstFrameReady: StateFlow<Boolean> = _firstFrameReady.asStateFlow()

    private val _loadingProgress = MutableStateFlow(0f)
    val loadingProgress: StateFlow<Float> = _loadingProgress.asStateFlow()

    private val _detectedPortrait = MutableStateFlow<Boolean?>(null)
    val detectedPortrait: StateFlow<Boolean?> = _detectedPortrait.asStateFlow()

    fun setScalingMode(preserveAspect: Boolean) {
        lorieServer?.preserveAspectRatio = preserveAspect
        x11Server?.updateScalingMode(preserveAspect)
    }

    private fun advanceLoadingProgress(target: Float) {
        val clamped = target.coerceIn(0f, 1f)
        if (clamped > _loadingProgress.value) {
            _loadingProgress.value = clamped
        }
    }

    suspend fun ensureBundledContainerIfNeeded(): Result<Float>? {
        var rootfsResult: Result<Float>? = null
        if (runtimeManager.isRootfsInstalled()) {
            if (!runtimeManager.isValidRootfsStructure()) {
                appendLog("WARN: rootfs existente vacío o corrupto. Re-extrae el contenedor base en Runtimes.")
                appendLog("DIAG: ${containerManager.describeMissingShellDiagnostics()}")
            }
        } else if (containerManager.hasBundledBaseContainer()) {
            _state.value = SessionState.PREPARING
            appendLog("Primer inicio detectado: extrayendo contenedor base incluido...")
            rootfsResult = containerManager.ensureBundledContainerInstalled { status ->
                appendLog(status)
            }
            rootfsResult.fold(
                onSuccess = { sizeMb ->
                    appendLog("Contenedor base extraído (${String.format(Locale.US, "%.1f MB", sizeMb)}).")
                },
                onFailure = { err ->
                    appendLog("ERROR al extraer contenedor base: ${err.message ?: "error desconocido"}")
                }
            )
        }

        // Auto-instalar runtimes incluidos recomendados (Box64, DXVK 2.4.1, Turnip) si falta alguno
        val allRuntimes = runtimeManager.listRuntimes()
        val installedTypes = allRuntimes.filter { it.installed }.map { it.type }.toSet()
        val autoCandidates = listOfNotNull(
            allRuntimes.firstOrNull { it.type == RuntimeType.BOX64 && !it.bundledAssetPath.isNullOrBlank() && RuntimeType.BOX64 !in installedTypes },
            allRuntimes.firstOrNull { it.type == RuntimeType.DXVK && it.name.contains("2.4.1", ignoreCase = true) && !it.bundledAssetPath.isNullOrBlank() && RuntimeType.DXVK !in installedTypes },
            allRuntimes.firstOrNull { it.type == RuntimeType.TURNIP && it.name.contains("turnip", ignoreCase = true) && !it.bundledAssetPath.isNullOrBlank() && RuntimeType.TURNIP !in installedTypes }
        )
        for (pkg in autoCandidates) {
            appendLog("Auto-instalando runtime incluido: ${pkg.name}...")
            runtimeManager.installBundledRuntime(pkg) { status -> appendLog(status) }
        }
        return rootfsResult
    }

    private val _state = MutableStateFlow(SessionState.IDLE)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val logsLock = Any()
    private val logsBuffer = ArrayDeque<String>(1000)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _launchSpec = MutableStateFlow<LaunchSpec?>(null)
    val launchSpec: StateFlow<LaunchSpec?> = _launchSpec.asStateFlow()

    private val _containerStatus = MutableStateFlow<ContainerStatus?>(null)
    val containerStatus: StateFlow<ContainerStatus?> = _containerStatus.asStateFlow()

    fun attachSurfaceHolder(holder: SurfaceHolder?, width: Int = 0, height: Int = 0) {
        attachedSurfaceHolder = holder
        lorieServer?.attachSurfaceHolder(holder, width, height)
        x11Server?.attachSurfaceHolder(holder)
    }

    fun launchSmokeTest(game: GameItem, settings: GameSettings, targetExe: String = "winecfg") {
        prepareSession(game, settings, overrideExe = targetExe)
    }

    fun launchSmokeTestForLastSession(targetExe: String = "winecfg"): Boolean {
        val g = lastGame ?: return false
        val s = lastSettings ?: return false
        Thread { prepareSession(g, s, overrideExe = targetExe) }.start()
        return true
    }

    fun prepareSession(
        game: GameItem,
        settings: GameSettings,
        overrideExe: String? = null
    ): Unit = synchronized(sessionLock) {
        if (released) return
        lastGame = game
        lastSettings = settings
        glCoreRetryScheduled = false
        stopSession()
        _firstFrameReady.value = false
        _loadingProgress.value = 0.05f
        _logs.value = emptyList()
        synchronized(logsLock) { logsBuffer.clear() }
        _state.value = SessionState.PREPARING
        if (overrideExe.isNullOrBlank()) {
            appendLog("Preparando sesión autónoma para \"${game.title}\"...")
        } else {
            appendLog("Iniciando SMOKE TEST ($overrideExe) en el contenedor de \"${game.title}\"...")
        }

        try {
            val runtimes = runtimeManager.listRuntimes()
            val spec = configBuilder.build(game, settings, runtimes)

            // Si el backend activo es BIONIC_NATIVE y el stack Bionic está instalado, ejecutar directo sin PRoot ni Vortek
            val requestedBackend = RuntimeBackend.fromId(settings.runtimeBackend)
            if (requestedBackend == RuntimeBackend.BIONIC_NATIVE) {
                if (bionicManager.isInstalled()) {
                    launchBionicNativeSession(game, settings, spec, overrideExe)
                    return
                } else {
                    appendLog("INFO: BIONIC_NATIVE no instalado aún (${bionicManager.missingSummary()}); usando fallback PRoot + Vortek.")
                }
            }

            val status = containerManager.checkEnvironment()
            val effectiveMissing = status.missingRuntimes
            val adjustedSpec = spec.copy(missingRuntimes = effectiveMissing)
            _launchSpec.value = adjustedSpec
            _containerStatus.value = status

            appendLog(
                "Detección: Unity=${spec.detection.isUnityProject}, " +
                    "Backend=${spec.detection.backend.label}, Arch=${spec.detection.architecture}, " +
                    "ResNativa=${spec.detection.defaultScreenWidth ?: 0}x${spec.detection.defaultScreenHeight ?: 0} " +
                    "(${if (spec.detection.isPortrait) "Vertical" else "Horizontal"})"
            )
            appendLog("Ejecutable: ${spec.detection.executableName}")
            val autoSummary = RuntimeType.entries.joinToString(", ") { type ->
                val picked = spec.selectedRuntimes[type]?.name
                    ?: if (type == RuntimeType.WINE && status.hasRootfs) "Wine integrado (rootfs)" else "ninguno"
                "${type.displayName}=$picked"
            }
            appendLog("Selección automática: $autoSummary")

            val prefixDir = File(spec.prefixPath).apply { mkdirs() }
            File(prefixDir, "dxvk_cache").mkdirs()
            File(prefixDir, "box64_dynacache").mkdirs()
            runtimeManager.installContainerPatternIfNeeded(prefixDir) { appendLog(it) }
            runtimeManager.ensurePrefixDrivesAndX11Config(prefixDir) { appendLog(it) }
            val envScriptFile = File(prefixDir, "launch_env.sh")
            envScriptFile.writeText(configBuilder.formatEnvScript(spec))
            envScriptFile.setExecutable(true, false)

            appendLog("Prefijo Wine preparado: ${prefixDir.absolutePath}")
            appendLog("Script generado: ${envScriptFile.absolutePath}")
            advanceLoadingProgress(0.15f)

            val effectiveRootfs = containerManager.resolveEffectiveRootfsDir()
            runtimeManager.ensureContainerNetworkConfig(effectiveRootfs) { appendLog(it) }
            runtimeManager.applyWineCompatPatches(effectiveRootfs, prefixDir) { appendLog(it) }
            val kgslDevice = File("/dev/kgsl-3d0")
            val hasAdrenoGpu = kgslDevice.exists() && kgslDevice.canRead()
            val vortekAssetsOk = !hasAdrenoGpu &&
                runtimeManager.ensureBundledVortekInstalled(effectiveRootfs) { appendLog(it) } &&
                runtimeManager.ensureBundledDxvk1103Installed(prefixDir) { appendLog(it) }
            val useVirglFallback = !hasAdrenoGpu && !vortekAssetsOk
            val hasLibGl = runtimeManager.ensureBundledGlDriverInstalled(
                rootfsDir = effectiveRootfs,
                useVirgl = !hasAdrenoGpu
            ) { appendLog(it) }

            val gameKey = game.folderPath
            val forceGlCore = overrideExe.isNullOrBlank() && spec.detection.isUnityProject && gameKey in glCoreFallbackGames
            val prootResult = containerManager.buildStandaloneProotCommandDetailed(
                spec = spec,
                gameFolder = spec.detection.resolvedFolder ?: game.folderPath,
                runtimes = runtimes,
                forceGlCore = forceGlCore,
                overrideExe = overrideExe
            )
            val apiLabel = when {
                !overrideExe.isNullOrBlank() -> "Smoke Test ($overrideExe)"
                forceGlCore -> "OpenGL Core (-force-glcore)"
                vortekAssetsOk -> "Direct3D 11 (-force-d3d11, Vortek + DXVK 1.10.3)"
                else -> "Direct3D 11 (-force-d3d11, WineD3D)"
            }
            appendLog("API gráfica Unity: $apiLabel")
            val prootCommand = prootResult.args
            appendLog("Modo PRoot: ${prootResult.mode}")
            appendLog("Wine dir: ${prootResult.wineDir?.absolutePath ?: "(no instalado)"} | bin: ${prootResult.wineBin ?: "(no encontrado)"} | exec=${prootResult.wineExecutable}")
            appendLog("Box64 dir: ${prootResult.box64Dir?.absolutePath ?: "(no instalado)"} | bin: ${prootResult.box64Bin ?: "(no encontrado)"} | exec=${prootResult.box64Executable}")
            val hasLibc = File(effectiveRootfs, "usr/lib/libc.so.6").exists()
            val driverSummary = when {
                hasAdrenoGpu -> "zink-22.2.5 + turnip"
                vortekAssetsOk -> "vortek-3.0 + dxvk-1.10.3"
                else -> "virgl-23.1.9"
            }
            appendLog("Rootfs libc.so.6=$hasLibc | libGL.so.1.7.0=$hasLibGl | driver=$driverSummary")
            appendLog("Comando PRoot completo (${prootCommand.size} args): ${prootCommand.joinToString(" ")}")

            val missingContainer = status.missingContainerComponents
            val missingRuntimes = status.missingRuntimes

            if (missingContainer.isNotEmpty() || missingRuntimes.isNotEmpty()) {
                missingContainer.forEach { appendLog("CONTENEDOR FALTANTE: $it") }
                missingRuntimes.forEach { appendLog("RUNTIME FALTANTE: ${it.displayName}") }
                _state.value = SessionState.MISSING_RUNTIME
                appendLog("Sesión pausada: completa los componentes internos faltantes.")
                return
            }

            // Iniciar servidor X11 embebido antes de lanzar PRoot (480x854 si el juego es vertical, 854x480 si horizontal)
            val isPortraitGame = spec.detection.isPortrait || !settings.defaultLandscape
            val forceResFile = File(containerManager.tmpDir, ".uni_force_res")
            val forcedPair = if (forceResFile.isFile) {
                runCatching {
                    val parts = forceResFile.readText().trim().split("x")
                    if (parts.size == 2) {
                        val fw = parts[0].toIntOrNull()
                        val fh = parts[1].toIntOrNull()
                        if (fw != null && fh != null && fw >= 240 && fh >= 240) fw to fh else null
                    } else null
                }.getOrNull()
            } else null
            val (screenW, screenH) = forcedPair ?: when {
                isPortraitGame && settings.resolutionLimit == "1080p" -> 720 to 1280
                isPortraitGame -> 480 to 854
                settings.resolutionLimit == "1080p" -> 1280 to 720
                else -> 854 to 480
            }
            _detectedPortrait.value = isPortraitGame
            val server = EmbeddedX11Server(
                screenWidth = screenW,
                screenHeight = screenH,
                onLog = { line -> appendLog(line) },
                onFirstFrame = {
                    _loadingProgress.value = 1f
                    _firstFrameReady.value = true
                },
                onWindowOrientationDetected = { isPortrait ->
                    _detectedPortrait.value = isPortrait
                }
            )
            server.attachSurfaceHolder(attachedSurfaceHolder)
            server.setCursorVisible(inputController.pointerMode == PointerMode.TOUCHPAD_CURSOR)
            server.start()
            x11Server = server

            var useVortek = false
            if (vortekAssetsOk) {
                val vortekSocket = File(containerManager.tmpDir, ".vortek/V0")
                val vortek = VortekRendererComponent(
                    nativeLibDir = containerManager.nativeLibDir.absolutePath,
                    socketFile = vortekSocket,
                    onLog = { line -> appendLog(line) },
                    resolveWindowSize = { drawableId -> server.getWindowSize(drawableId) },
                    onPresentFrame = { drawableId, rgba, w, h, stride ->
                        server.presentVortekFrame(drawableId, rgba, w, h, stride)
                    }
                )
                if (vortek.start()) {
                    vortekServer = vortek
                    useVortek = true
                }
            }
            if (useVirglFallback || (!hasAdrenoGpu && !useVortek)) {
                val virglSocket = File(containerManager.tmpDir, ".virgl_server")
                val virgl = VirGLRendererComponent(
                    socketFile = virglSocket,
                    onLog = { line -> appendLog(line) },
                    resolveWindowSize = { drawableId -> server.getWindowSize(drawableId) },
                    onFlushFrame = { drawableId, rgba, w, h ->
                        server.presentVirglFrame(drawableId, rgba, w, h)
                    }
                )
                virgl.start()
                virglServer = virgl
            }

            // Iniciar servidor PulseAudio embebido (AAudio nativo via /tmp/.pulse_socket)
            val disableAudio = File(containerManager.tmpDir, ".uni_no_audio").exists()
            val pulseDir = if (disableAudio) null else runtimeManager.ensurePulseAudioModulesInstalled { appendLog(it) }
            if (disableAudio) {
                appendLog("DIAG: Audio desactivado por .uni_no_audio")
                val userReg = File(prefixDir, "user.reg")
                if (userReg.isFile) {
                    runCatching {
                        val content = userReg.readText()
                        val updated = content.replace(
                            Regex("""(?im)^"Audio"="[^"]*"\r?$"""),
                            "\"Audio\"=\"\""
                        )
                        if (updated != content) userReg.writeText(updated)
                    }
                }
            }
            if (pulseDir != null) {
                val pulse = EmbeddedPulseAudioServer(
                    nativeLibDir = containerManager.nativeLibDir,
                    pulseDir = pulseDir,
                    tmpDir = containerManager.tmpDir,
                    onLog = { line -> appendLog(line) }
                )
                pulseAudioServer = pulse
                pulse.start()
            }

            val glBackendLabel = when {
                hasAdrenoGpu -> "zink + Turnip (Adreno /dev/kgsl-3d0)"
                useVortek -> "Vortek Vulkan (Mali nativo via /tmp/.vortek/V0) + DXVK 1.10.3"
                else -> "VirGL GPU (OpenGL ES 3.x nativo via /tmp/.virgl_server)"
            }
            appendLog("Renderizador 3D: $glBackendLabel")

            // Afinidad automática a los núcleos grandes (mayor frecuencia en cpuinfo_max_freq)
            val bigCoreMaskHex = detectBigCoreAffinityMask()
            val tasksetBin = File("/system/bin/taskset")
            val launchCommand = if (bigCoreMaskHex != null && tasksetBin.exists() && tasksetBin.canExecute()) {
                appendLog("Afinidad CPU aplicada: taskset 0x$bigCoreMaskHex (núcleos grandes).")
                listOf(tasksetBin.absolutePath, bigCoreMaskHex) + prootCommand
            } else {
                prootCommand
            }

            // Entorno completo: configurar PATH, WINEPREFIX=/mnt/prefix, HOME, TMPDIR, LANG, TERM y PROOT_TMP_DIR antes de iniciar PRoot
            val processBuilder = ProcessBuilder(launchCommand).apply {
                redirectErrorStream(true)
                environment().putAll(spec.environmentVariables)
                environment()["WINEPREFIX"] = "/mnt/prefix"
                environment()["WINESERVER"] = "/opt/wine/bin/wineserver"
                environment()["WINEDLLPATH"] = "/opt/wine/lib/wine:/opt/wine/lib64/wine"
                environment()["BOX64_PATH"] = "/opt/wine/bin"
                environment()["BOX64_LD_LIBRARY_PATH"] = "/opt/wine/lib:/opt/wine/lib64:/opt/wine/lib/wine/x86_64-unix:/usr/lib/x86_64-linux-gnu:/lib/x86_64-linux-gnu"
                environment()["DISPLAY"] = server.displayString
                environment()["XDG_RUNTIME_DIR"] = "/tmp"
                if (!disableAudio) {
                    environment()["PULSE_SERVER"] = EmbeddedPulseAudioServer.CONTAINER_SOCKET_URI
                    environment()["PULSE_CLIENTCONFIG"] = EmbeddedPulseAudioServer.CONTAINER_CLIENT_CONF
                    environment()["PULSE_LATENCY_MSEC"] = "150"
                } else {
                    environment().remove("PULSE_SERVER")
                    environment().remove("PULSE_CLIENTCONFIG")
                    environment().remove("PULSE_LATENCY_MSEC")
                }
                environment()["XLIB_NO_SHM"] = "1"
                // El libc.so.6 de Winlator llama strncpy(sun_path, getenv("ANDROID_SYSVSHM_SERVER"), 107)
                // dentro de shmget() con el mutex global bloqueado. Si la variable es null, hace SIGSEGV
                // en strnlen(NULL), SEH hace siglongjmp sin desbloquear el mutex y deadlockea Unity.
                // Apuntar a un socket inexistente hace que shmget() falle limpio y winex11 use XPutImage.
                environment()["ANDROID_SYSVSHM_SERVER"] = "/tmp/.sysvshm_disabled"
                environment()["WINEESYNC"] = "1"
                environment()["WINEFSYNC"] = "0"
                if (hasAdrenoGpu) {
                    environment()["WINE_D3D_CONFIG"] = "renderer=gl;csmt=0"
                    environment()["GALLIUM_DRIVER"] = "zink"
                    environment()["VK_ICD_FILENAMES"] = "/opt/driver/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"
                    environment()["TU_DEBUG"] = "noconform"
                    environment()["MESA_GL_VERSION_OVERRIDE"] = "4.5"
                    environment()["MESA_GLSL_VERSION_OVERRIDE"] = "450"
                    environment()["MESA_EXTENSION_OVERRIDE"] = D3D10_REQUIRED_GL_EXTENSIONS
                } else if (useVortek) {
                    // Perfil Vortek + DXVK 1.10.3 en Mali: usar ICD Vulkan de Vortek y limpiar variables VirGL/Mesa
                    environment().remove("GALLIUM_DRIVER")
                    environment().remove("VIRGL_SERVER_PATH")
                    environment().remove("VIRGL_NO_READBACK")
                    environment().remove("MESA_GL_VERSION_OVERRIDE")
                    environment().remove("MESA_GLSL_VERSION_OVERRIDE")
                    environment().remove("MESA_EXTENSION_OVERRIDE")
                    environment().remove("WINE_D3D_CONFIG")
                    environment()["VK_ICD_FILENAMES"] = "/usr/share/vulkan/icd.d/vortek_icd.aarch64.json"
                    environment()["WINEDLLOVERRIDES"] =
                        "d3d11,dxgi,d3d10core,d3d9=n,b;winegstreamer=d;winemenubuilder.exe=d;mscoree=d;mshtml=d;winedbg.exe=d"
                    environment()["DXVK_HUD"] = "fps,frametimes,drawcalls,submissions,compiler"
                    environment()["DXVK_LOG_LEVEL"] = "none"
                    environment()["DXVK_STATE_CACHE"] = "1"
                    environment()["DXVK_STATE_CACHE_PATH"] = "/mnt/prefix/dxvk_cache"
                    environment()["DXVK_CONFIG"] =
                        "dxvk.maxChunkSize = 32; dxvk.maxMemoryBudget = 2048; d3d11.maxFeatureLevel = 11_0; dxgi.maxDeviceMemory = 2048; dxgi.maxSharedMemory = 2048; " +
                            "d3d11.relaxedBarriers = True; d3d11.ignoreGraphicsBarriers = True; dxgi.maxFrameLatency = 3; dxgi.syncInterval = 0; " +
                            "dxvk.numCompilerThreads = 4; d3d11.allowMapFlagNoWait = True; d3d11.cachedDynamicResources = a; d3d11.maxImplicitDiscardSize = 1024; " +
                            "d3d11.samplerAnisotropy = 0;"
                } else {
                    environment()["WINE_D3D_CONFIG"] = "renderer=gl;csmt=0"
                    environment()["GALLIUM_DRIVER"] = "virpipe"
                    environment()["VIRGL_SERVER_PATH"] = "/tmp/.virgl_server"
                    environment()["VIRGL_NO_READBACK"] = "1"
                    environment()["MESA_GL_VERSION_OVERRIDE"] = "3.3"
                    environment()["MESA_GLSL_VERSION_OVERRIDE"] = "330"
                    environment()["MESA_EXTENSION_OVERRIDE"] =
                        "$D3D10_REQUIRED_GL_EXTENSIONS -GL_ARB_buffer_storage -GL_ARB_viewport_array -GL_ARB_depth_clamp"
                }
                environment()["LD_LIBRARY_PATH"] = containerManager.nativeLibDir.absolutePath
                environment()["PROOT_TMP_DIR"] = containerManager.tmpDir.absolutePath
                val loader64 = File(containerManager.nativeLibDir, "libproot-loader.so")
                if (loader64.exists()) {
                    environment()["PROOT_LOADER"] = loader64.absolutePath
                }
                val loader32 = File(containerManager.nativeLibDir, "libproot-loader32.so")
                if (loader32.exists()) {
                    environment()["PROOT_LOADER_32"] = loader32.absolutePath
                }
                // Dejar seccomp BPF habilitado en PRoot (sin PROOT_NO_SECCOMP=1) para evitar
                // que libproot.so intercepte por ptrace cada futex/read/write/clock_gettime.
                environment().remove("PROOT_NO_SECCOMP")
                environment()["PATH"] = "/opt/wine/bin:/opt/box64/usr/local/bin:/opt/box64/bin:/opt/box64:${EmbeddedContainerManager.DEFAULT_PROOT_PATH}"
                environment()["HOME"] = "/root"
                environment()["TMPDIR"] = "/tmp"
                environment()["LANG"] = "en_US.UTF-8"
                environment()["TERM"] = "xterm-256color"
            }

            val extraEnvFile = File(containerManager.tmpDir, ".uni_env_override")
            if (extraEnvFile.isFile) {
                runCatching {
                    extraEnvFile.readLines().forEach { raw ->
                        val line = raw.trim()
                        if (line.isBlank() || line.startsWith("#")) return@forEach
                        val idx = line.indexOf('=')
                        if (idx > 0) {
                            val k = line.substring(0, idx).trim()
                            val v = line.substring(idx + 1).trim()
                            processBuilder.environment()[k] = v
                            appendLog("DIAG ENV: $k=$v")
                        }
                    }
                }
            }

            val proc = processBuilder.start()
            activeProcess = proc
            _state.value = SessionState.RUNNING
            advanceLoadingProgress(0.28f)
            appendLog("Proceso PRoot iniciado.")

            val engineReadyAtMs = java.util.concurrent.atomic.AtomicLong(0L)
            Thread({
                val checkpointsSec = listOf(15L, 35L)
                var nextIdx = 0
                while (activeProcess === proc && proc.isAlive && !_firstFrameReady.value && nextIdx < checkpointsSec.size) {
                    try {
                        Thread.sleep(2000L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    val readyAt = engineReadyAtMs.get()
                    if (readyAt == 0L) continue
                    val sinceReadySec = (System.currentTimeMillis() - readyAt) / 1000L
                    if (sinceReadySec >= checkpointsSec[nextIdx]) {
                        nextIdx++
                        appendLog("DIAG POST-INIT #$nextIdx (+${sinceReadySec}s tras D3D/Input):")
                        appendLog("  X11: ${x11Server?.getDiagStatus() ?: "off"}")
                        appendLog("  VirGL: ${virglServer?.getDiagStatus() ?: "off"}")
                        appendLog("  PulseAudio: ${pulseAudioServer?.getDiagStatus() ?: "off"}")
                        val procSnap = collectChildProcSnapshot()
                        procSnap.forEach { appendLog("  PROC: $it") }
                    }
                }
            }, "UniPlayer-StallDiag").apply {
                isDaemon = true
                start()
            }

            Thread {
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.contains("Initialized touch support") || line.contains("Version:  Direct3D")) {
                                engineReadyAtMs.set(System.currentTimeMillis())
                            }
                            when {
                                line.contains("UnloadTime:") || line.contains("Initialized touch support") ->
                                    advanceLoadingProgress(0.88f)
                                line.contains("Actual swap chain properties") || line.contains("X11 MapWindow") ->
                                    advanceLoadingProgress(0.78f)
                                line.contains("DXVK: v") || line.contains("D3D11CoreCreateDevice") ||
                                    line.contains("Direct3D:") || line.contains("Renderer:") ->
                                    advanceLoadingProgress(0.62f)
                                line.contains("winex11.so") || line.contains("Cliente X11 conectado") ->
                                    advanceLoadingProgress(0.45f)
                            }
                            appendLog(line)
                            when {
                                line.contains("Permission denied", ignoreCase = true) ||
                                    line.contains("No such file or directory", ignoreCase = true) && line.contains("proot", ignoreCase = true) ->
                                    appendLog("[DIAG CAPA 1 - PROOT/PERMISOS]: $line")
                                line.contains("Cannot open display", ignoreCase = true) ||
                                    line.contains("Make sure that your X server is running", ignoreCase = true) ->
                                    appendLog("[DIAG CAPA 2 - X11 DISPLAY]: Wine no pudo conectar con DISPLAY=${server.displayString}.")
                                line.contains("UnityPlayer.dll", ignoreCase = true) &&
                                    (line.contains("fault", ignoreCase = true) || line.contains("err:", ignoreCase = true)) ->
                                    appendLog("[DIAG CAPA 3 - BOX64/WINE]: Fallo al cargar/ejecutar UnityPlayer.dll.")
                                line.contains("VK_ERROR", ignoreCase = true) ||
                                    line.contains("Failed to initialize Vulkan", ignoreCase = true) ||
                                    line.contains("Failed to create D3D", ignoreCase = true) ->
                                    appendLog("[DIAG CAPA 4 - VULKAN/DXVK/VIRGL]: Fallo creando contexto gráfico.")
                            }
                            if (forceGlCore && line.contains("was not built from editor")) {
                                // El juego no incluye shaders OpenGL: no volver a forzar GLCore.
                                glCoreFallbackGames.remove(gameKey)
                                appendLog("Este juego solo incluye shaders Direct3D: OpenGL Core no es viable. " +
                                    "Se usará Direct3D 11 en el próximo inicio.")
                            }
                            if (line.contains("None of the requested D3D feature levels")) {
                                appendLog("DIAG: el driver GL expuesto no alcanza feature level D3D10/11 en WineD3D.")
                            }
                            if (!useVortek && !forceGlCore && !glCoreRetryScheduled &&
                                line.contains("InitializeEngineGraphics failed")
                            ) {
                                glCoreRetryScheduled = true
                                glCoreFallbackGames.add(gameKey)
                                appendLog("D3D11 no disponible: reintentando automáticamente con OpenGL Core (-force-glcore)...")
                                Thread {
                                    Thread.sleep(500)
                                    prepareSession(game, settings)
                                }.start()
                            }
                        }
                    }
                    val exitCode = proc.waitFor()
                    if (activeProcess !== proc) return@Thread // sesión reemplazada (reintento)
                    appendLog("Proceso finalizado (código $exitCode).")
                    if (_state.value == SessionState.RUNNING) {
                        _state.value = SessionState.STOPPED
                    }
                } catch (e: Exception) {
                    if (activeProcess === proc && _state.value == SessionState.RUNNING) {
                        appendLog("ERROR al leer salida: ${e.message}")
                        _state.value = SessionState.ERROR
                    }
                }
            }.start()
        } catch (e: Exception) {
            _state.value = SessionState.ERROR
            appendLog("ERROR: ${e.message ?: "No se pudo preparar la sesión"}")
        }
    }

    fun recordVirtualInput(action: String) {
        appendLog("INPUT -> $action")
        dispatchInputCommand("ACTION $action")
    }

    fun sendPointerMove(normalizedX: Float, normalizedY: Float) {
        x11Server?.sendPointerMove(normalizedX, normalizedY)
        val nx = String.format(Locale.US, "%.4f", normalizedX.coerceIn(0f, 1f))
        val ny = String.format(Locale.US, "%.4f", normalizedY.coerceIn(0f, 1f))
        dispatchInputCommand("MOVE $nx $ny")
    }

    fun sendMouseButton(button: String, pressed: Boolean, normalizedX: Float, normalizedY: Float) {
        x11Server?.sendMouseButton(button, pressed, normalizedX, normalizedY)
        val nx = String.format(Locale.US, "%.4f", normalizedX.coerceIn(0f, 1f))
        val ny = String.format(Locale.US, "%.4f", normalizedY.coerceIn(0f, 1f))
        val phase = if (pressed) "DOWN" else "UP"
        if (pressed) {
            appendLog("MOUSE -> $button ($nx, $ny)")
        }
        dispatchInputCommand("BTN $button $phase $nx $ny")
    }

    fun sendKeyEvent(key: String, pressed: Boolean) {
        x11Server?.sendKeyEvent(key, pressed)
        val phase = if (pressed) "DOWN" else "UP"
        appendLog("KEY -> $key $phase")
        dispatchInputCommand("KEY $key $phase")
    }

    private fun dispatchInputCommand(command: String) {
        inputExecutor.execute {
            runCatching {
                val pipe = inputPipeFile
                if (pipe.exists()) {
                    FileOutputStream(pipe, true).use { out ->
                        out.write((command + "\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
            }
        }
    }

    fun stopSession() = synchronized(sessionLock) {
        pulseAudioServer?.stop()
        pulseAudioServer = null
        vortekServer?.stop()
        vortekServer = null
        virglServer?.stop()
        virglServer = null
        lorieServer?.stop()
        lorieServer = null
        x11Server?.stop()
        x11Server = null
        _firstFrameReady.value = false
        activeProcess?.let { proc ->
            try {
                proc.destroy()
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
            } catch (_: Exception) {
                // Ignorar errores al cerrar proceso hijo
            }
            activeProcess = null
        }
        killOrphanedWineProcesses()
        if (_state.value != SessionState.IDLE && _state.value != SessionState.STOPPED) {
            _state.value = SessionState.STOPPED
            appendLog("Sesión detenida.")
        }
    }

    fun release() {
        released = true
        stopSession()
        debugBridge.stop()
        runCatching { inputExecutor.shutdownNow() }
    }

    fun buildDebugStatusJson(): org.json.JSONObject {
        val json = org.json.JSONObject()
        json.put("state", _state.value.name)
        json.put("firstFrameReady", _firstFrameReady.value)
        json.put("gameTitle", _launchSpec.value?.detection?.executableName ?: "")
        json.put("x11", lorieServer?.getDiagStatus() ?: x11Server?.getDiagStatus() ?: "off")
        json.put("vortek", vortekServer?.getDiagStatus() ?: "off")
        json.put("virgl", virglServer?.getDiagStatus() ?: "off")
        json.put("pulseAudio", pulseAudioServer?.getDiagStatus() ?: "off")
        val procArr = org.json.JSONArray()
        collectChildProcSnapshot().forEach { procArr.put(it) }
        json.put("procs", procArr)
        return json
    }

    private fun collectChildProcSnapshot(): List<String> = runCatching {
        val myPid = android.os.Process.myPid()
        val procRoot = File("/proc")
        val entries = procRoot.listFiles { f -> f.isDirectory && f.name.all { it.isDigit() } }
            ?: return emptyList()
        val results = mutableListOf<String>()
        for (dir in entries) {
            val pid = dir.name.toIntOrNull() ?: continue
            if (pid == myPid) continue
            val comm = runCatching { File(dir, "comm").readText().trim() }.getOrNull() ?: continue
            val statText = runCatching { File(dir, "stat").readText().trim() }.getOrNull() ?: continue
            val afterComm = statText.substringAfterLast(") ", "")
            val fields = afterComm.split(' ')
            val state = fields.getOrNull(0) ?: "?"
            val utime = fields.getOrNull(11) ?: "0"
            val stime = fields.getOrNull(12) ?: "0"
            val wchan = runCatching { File(dir, "wchan").readText().trim() }.getOrDefault("?")
            val taskDir = File(dir, "task")
            val taskEntries = taskDir.listFiles()
            val tidCount = taskEntries?.size ?: 1
            results.add("pid=$pid comm=$comm state=$state cpu=${utime}+${stime} wchan=$wchan tids=$tidCount")
            // Para el proceso del juego (no servicios de Wine), volcar los hilos no ociosos
            if (comm !in setOf("libpulseaudio.s", "libproot.so", "wineserver", "services.exe", "winedevice.exe", "plugplay.exe", "svchost.exe", "explorer.exe", "rpcss.exe") &&
                taskEntries != null
            ) {
                var shown = 0
                for (td in taskEntries) {
                    val tComm = runCatching { File(td, "comm").readText().trim() }.getOrDefault("?")
                    val tStat = runCatching { File(td, "stat").readText().trim() }.getOrDefault("")
                    val tf = tStat.substringAfterLast(") ", "").split(' ')
                    val tState = tf.getOrNull(0) ?: "?"
                    val tU = tf.getOrNull(11)?.toLongOrNull() ?: 0L
                    val tS = tf.getOrNull(12)?.toLongOrNull() ?: 0L
                    val tCpu = "${tU}+${tS}"
                    val tWchan = runCatching { File(td, "wchan").readText().trim() }.getOrDefault("?")
                    val isInteresting = td.name.toIntOrNull() == pid || tState == "R" || tWchan != "pipe_read" || (tU + tS) > 5L
                    if (isInteresting && shown < 16) {
                        shown++
                        results.add("  tid=${td.name} ($tComm) $tState cpu=$tCpu wchan=$tWchan")
                    }
                }
            }
            if (results.size >= 30) break
        }
        results
    }.getOrDefault(emptyList())

    private fun killOrphanedWineProcesses() {
        runCatching {
            val myPid = android.os.Process.myPid()
            val procRoot = File("/proc")
            val entries = procRoot.listFiles { f -> f.isDirectory && f.name.all { it.isDigit() } } ?: return
            for (dir in entries) {
                val pid = dir.name.toIntOrNull() ?: continue
                if (pid == myPid) continue
                val comm = runCatching { File(dir, "comm").readText().trim() }.getOrNull() ?: continue
                val lower = comm.lowercase(Locale.ROOT)
                if (lower == "libproot.so" ||
                    lower == "box64" ||
                    lower == "wineserver" ||
                    lower == "wine" ||
                    lower == "wine64" ||
                    lower == "wineboot.exe" ||
                    lower == "services.exe" ||
                    lower == "winedevice.exe" ||
                    lower == "plugplay.exe" ||
                    lower == "svchost.exe" ||
                    lower == "explorer.exe" ||
                    lower == "rpcss.exe" ||
                    lower == "rundll32.exe" ||
                    lower.endsWith(".exe")
                ) {
                    runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) }
                }
            }
        }
    }

    /**
     * Detecta dinámicamente los núcleos grandes (mayor frecuencia en cpuinfo_max_freq)
     * para devolver la máscara hexadecimal de afinidad (ej. "c0" en Helio G99 -> cpu6,7).
     */
    private fun detectBigCoreAffinityMask(): String? = runCatching {
        val cpuDir = File("/sys/devices/system/cpu")
        val freqs = mutableListOf<Pair<Int, Long>>()
        val entries = cpuDir.listFiles { f -> f.isDirectory && f.name.startsWith("cpu") && f.name.drop(3).all { it.isDigit() } }
            ?: return null
        for (dir in entries) {
            val id = dir.name.drop(3).toIntOrNull() ?: continue
            if (id >= 64) continue
            val maxFreq = runCatching {
                File(dir, "cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull()
            }.getOrNull() ?: continue
            freqs.add(id to maxFreq)
        }
        if (freqs.size < 2) return null
        val distinctDesc = freqs.map { it.second }.distinct().sortedDescending()
        if (distinctDesc.size < 2) return null
        val topFreq = distinctDesc[0]
        val bigCores = freqs.filter { it.second == topFreq }.map { it.first }.toMutableList()
        if (bigCores.size < 2 && distinctDesc.size >= 2) {
            val secondFreq = distinctDesc[1]
            bigCores.addAll(freqs.filter { it.second == secondFreq }.map { it.first })
        }
        if (bigCores.isEmpty() || bigCores.size >= freqs.size) return null
        var mask = 0L
        bigCores.forEach { id -> mask = mask or (1L shl id) }
        if (mask == 0L) null else java.lang.Long.toHexString(mask)
    }.getOrNull()

    /**
     * Ejecución nativa Bionic ARM64EC directa con ProcessBuilder (0 procesos libproot.so, 0 Vortek).
     * Reutiliza EmbeddedX11Server (DISPLAY=127.0.0.1:0) y EmbeddedPulseAudioServer (AAudio).
     */
    private fun launchBionicNativeSession(
        game: GameItem,
        settings: GameSettings,
        spec: LaunchSpec,
        overrideExe: String?
    ) {
        _launchSpec.value = spec.copy(missingRuntimes = emptyList())
        val translatorMode = bionicManager.selectTranslatorMode(spec)
        appendLog(
            "Detección [BIONIC_NATIVE/$translatorMode]: Unity=${spec.detection.isUnityProject}, " +
                "Backend=${spec.detection.backend.label}, Arch=${spec.detection.architecture}, " +
                "ResNativa=${spec.detection.defaultScreenWidth ?: 0}x${spec.detection.defaultScreenHeight ?: 0} " +
                "(${if (spec.detection.isPortrait) "Vertical" else "Horizontal"})"
        )
        val prefixDir = bionicManager.resolveBionicPrefixDir(game.id, translatorMode)
        val gameFolder = spec.detection.resolvedFolder ?: game.folderPath
        runtimeManager.ensurePrefixDrivesAndX11Config(prefixDir) { appendLog(it) }
        if (!bionicManager.prepareEnvironment(prefixDir, gameFolder, translatorMode) { appendLog(it) }) {
            _state.value = SessionState.ERROR
            return
        }
        advanceLoadingProgress(0.18f)

        val isPortraitGame = spec.detection.isPortrait || !settings.defaultLandscape
        val (screenW, screenH) = when {
            !overrideExe.isNullOrBlank() -> 854 to 480
            isPortraitGame && settings.resolutionLimit == "1080p" -> 720 to 1280
            isPortraitGame -> 480 to 854
            settings.resolutionLimit == "1080p" -> 1280 to 720
            else -> 854 to 480
        }
        _detectedPortrait.value = if (overrideExe.isNullOrBlank()) isPortraitGame else false

        val server = LorieX11Server(
            screenWidth = screenW,
            screenHeight = screenH,
            tmpDir = bionicManager.tmpDir,
            onLog = { line -> appendLog(line) },
            onFirstFrame = {
                _loadingProgress.value = 1f
                _firstFrameReady.value = true
            }
        )
        server.attachSurfaceHolder(attachedSurfaceHolder)
        val lorieStarted = server.start()
        val displayStr = if (lorieStarted) {
            lorieServer = server
            server.displayString
        } else {
            appendLog("WARN: libXlorie no inició; usando EmbeddedX11Server como respaldo.")
            val fallback = EmbeddedX11Server(
                screenWidth = screenW,
                screenHeight = screenH,
                onLog = { line -> appendLog(line) },
                onFirstFrame = {
                    _loadingProgress.value = 1f
                    _firstFrameReady.value = true
                },
                onWindowOrientationDetected = { isPortrait ->
                    _detectedPortrait.value = isPortrait
                }
            )
            fallback.attachSurfaceHolder(attachedSurfaceHolder)
            fallback.setCursorVisible(inputController.pointerMode == PointerMode.TOUCHPAD_CURSOR)
            fallback.start()
            x11Server = fallback
            fallback.displayString
        }

        val disableAudio = File(containerManager.tmpDir, ".uni_no_audio").exists()
        val pulseDir = if (disableAudio) null else runtimeManager.ensurePulseAudioModulesInstalled { appendLog(it) }
        var pulseSocketHost: File? = null
        if (pulseDir != null) {
            val pulse = EmbeddedPulseAudioServer(
                nativeLibDir = containerManager.nativeLibDir,
                pulseDir = pulseDir,
                tmpDir = containerManager.tmpDir,
                onLog = { line -> appendLog(line) }
            )
            pulseAudioServer = pulse
            pulse.start()
            pulseSocketHost = File(containerManager.tmpDir, ".pulse_socket")
        }

        val bigCoreMaskHex = detectBigCoreAffinityMask()
        val cmd = bionicManager.buildDirectCommand(
            spec = spec,
            gameFolder = gameFolder,
            screenW = screenW,
            screenH = screenH,
            overrideExe = overrideExe,
            bigCoreMaskHex = bigCoreMaskHex,
            mode = translatorMode
        )
        val env = bionicManager.buildEnvironment(
            prefixDir = prefixDir,
            displayString = displayStr,
            nativeLibDir = containerManager.nativeLibDir,
            pulseSocketFile = pulseSocketHost,
            disableAudio = disableAudio,
            mode = translatorMode
        )

        val modeLabel = when (translatorMode) {
            BionicTranslatorMode.BOX64_X64 -> "Box64 0.4.4 Bionic + Wine x86_64 + DXVK 1.10.3 x64"
            BionicTranslatorMode.FEX_ARM64EC -> "FEXCore ARM64EC + Proton ARM64EC + DXVK 1.10.3 Async"
        }
        appendLog("Backend: BIONIC_NATIVE [$modeLabel] (0 PRoot, 0 Vortek, libvulkan_wrapper.so in-process)")
        if (bigCoreMaskHex != null) {
            appendLog("Afinidad CPU aplicada: taskset 0x$bigCoreMaskHex (núcleos grandes).")
        }
        appendLog("Comando nativo Bionic (${cmd.size} args): ${cmd.joinToString(" ")}")

        val processBuilder = ProcessBuilder(cmd).apply {
            redirectErrorStream(true)
            val workDir = if (gameFolder.isNotBlank() && File(gameFolder).isDirectory) File(gameFolder) else prefixDir
            directory(workDir)
            environment().putAll(env)
        }

        val proc = processBuilder.start()
        activeProcess = proc
        _state.value = SessionState.RUNNING
        advanceLoadingProgress(0.30f)
        appendLog("Proceso Wine Bionic ($translatorMode) iniciado directamente (sin PRoot).")

        Thread {
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        when {
                            line.contains("UnloadTime:") || line.contains("Initialized touch support") ->
                                advanceLoadingProgress(0.88f)
                            line.contains("Actual swap chain properties") || line.contains("X11 MapWindow") ->
                                advanceLoadingProgress(0.78f)
                            line.contains("DXVK: v") || line.contains("D3D11CoreCreateDevice") ||
                                line.contains("Direct3D:") || line.contains("Renderer:") ->
                                advanceLoadingProgress(0.62f)
                            line.contains("winex11") || line.contains("Cliente X11 conectado") ->
                                advanceLoadingProgress(0.45f)
                        }
                        appendLog(line)
                    }
                }
                val exitCode = proc.waitFor()
                if (activeProcess !== proc) return@Thread
                appendLog("Proceso Bionic finalizado (código $exitCode).")
                if (_state.value == SessionState.RUNNING) {
                    _state.value = SessionState.STOPPED
                }
            } catch (e: Exception) {
                if (activeProcess === proc && _state.value == SessionState.RUNNING) {
                    appendLog("ERROR al leer salida Bionic: ${e.message}")
                    _state.value = SessionState.ERROR
                }
            }
        }.start()
    }

    private fun appendLog(line: String) {
        val timestamp = timeFormat.format(Date())
        val entry = "[$timestamp] $line"
        val snapshot = synchronized(logsLock) {
            if (logsBuffer.size >= 1000) {
                logsBuffer.removeFirst()
            }
            logsBuffer.addLast(entry)
            logsBuffer.toList()
        }
        _logs.value = snapshot
    }
}
