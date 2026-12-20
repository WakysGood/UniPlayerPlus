package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import android.view.SurfaceHolder
import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.GameSettings
import com.winlator.xenvironment.components.VirGLRendererComponent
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
    private val configBuilder = LaunchConfigBuilder(filesDir)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val inputExecutor = Executors.newSingleThreadExecutor()

    private val sessionLock = Any()
    private var activeProcess: Process? = null
    private var x11Server: EmbeddedX11Server? = null
    private var virglServer: VirGLRendererComponent? = null
    private var pulseAudioServer: EmbeddedPulseAudioServer? = null
    private val debugBridge = LocalDebugBridge(sessionManager = this)
    private var attachedSurfaceHolder: SurfaceHolder? = null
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

    fun attachSurfaceHolder(holder: SurfaceHolder?) {
        attachedSurfaceHolder = holder
        x11Server?.attachSurfaceHolder(holder)
    }

    fun prepareSession(game: GameItem, settings: GameSettings): Unit = synchronized(sessionLock) {
        if (released) return
        glCoreRetryScheduled = false
        stopSession()
        _firstFrameReady.value = false
        _logs.value = emptyList()
        synchronized(logsLock) { logsBuffer.clear() }
        _state.value = SessionState.PREPARING
        appendLog("Preparando sesión autónoma para \"${game.title}\"...")

        try {
            val runtimes = runtimeManager.listRuntimes()
            val spec = configBuilder.build(game, settings, runtimes)
            val status = containerManager.checkEnvironment()
            val effectiveMissing = status.missingRuntimes
            val adjustedSpec = spec.copy(missingRuntimes = effectiveMissing)
            _launchSpec.value = adjustedSpec
            _containerStatus.value = status

            appendLog(
                "Detección: Unity=${spec.detection.isUnityProject}, " +
                    "Backend=${spec.detection.backend.label}, Arch=${spec.detection.architecture}"
            )
            appendLog("Ejecutable: ${spec.detection.executableName}")
            val autoSummary = RuntimeType.entries.joinToString(", ") { type ->
                val picked = spec.selectedRuntimes[type]?.name
                    ?: if (type == RuntimeType.WINE && status.hasRootfs) "Wine integrado (rootfs)" else "ninguno"
                "${type.displayName}=$picked"
            }
            appendLog("Selección automática: $autoSummary")

            val prefixDir = File(spec.prefixPath).apply { mkdirs() }
            runtimeManager.installContainerPatternIfNeeded(prefixDir) { appendLog(it) }
            runtimeManager.ensurePrefixDrivesAndX11Config(prefixDir) { appendLog(it) }
            val envScriptFile = File(prefixDir, "launch_env.sh")
            envScriptFile.writeText(configBuilder.formatEnvScript(spec))
            envScriptFile.setExecutable(true, false)

            appendLog("Prefijo Wine preparado: ${prefixDir.absolutePath}")
            appendLog("Script generado: ${envScriptFile.absolutePath}")

            val effectiveRootfs = containerManager.resolveEffectiveRootfsDir()
            val kgslDevice = File("/dev/kgsl-3d0")
            val hasAdrenoGpu = kgslDevice.exists() && kgslDevice.canRead()
            val useVirgl = !hasAdrenoGpu
            val hasLibGl = runtimeManager.ensureBundledGlDriverInstalled(
                rootfsDir = effectiveRootfs,
                useVirgl = useVirgl
            ) { appendLog(it) }

            // WineD3D sobre VirGL (host GLES) no expone feature level D3D10/11 -> Unity aborta con
            // "InitializeEngineGraphics failed". Usar OpenGL Core de Unity directamente en ese caso.
            val gameKey = game.folderPath
            val forceGlCore = spec.detection.isUnityProject && gameKey in glCoreFallbackGames
            val prootResult = containerManager.buildStandaloneProotCommandDetailed(
                spec = spec,
                gameFolder = spec.detection.resolvedFolder ?: game.folderPath,
                runtimes = runtimes,
                forceGlCore = forceGlCore
            )
            appendLog("API gráfica Unity: ${if (forceGlCore) "OpenGL Core (-force-glcore)" else "Direct3D 11 (WineD3D)"}")
            val prootCommand = prootResult.args
            appendLog("Modo PRoot: ${prootResult.mode}")
            appendLog("Wine dir: ${prootResult.wineDir?.absolutePath ?: "(no instalado)"} | bin: ${prootResult.wineBin ?: "(no encontrado)"} | exec=${prootResult.wineExecutable}")
            appendLog("Box64 dir: ${prootResult.box64Dir?.absolutePath ?: "(no instalado)"} | bin: ${prootResult.box64Bin ?: "(no encontrado)"} | exec=${prootResult.box64Executable}")
            val hasLibc = File(effectiveRootfs, "usr/lib/libc.so.6").exists()
            appendLog("Rootfs libc.so.6=$hasLibc | libGL.so.1.7.0=$hasLibGl | driver=${if (useVirgl) "virgl-23.1.9" else "zink-22.2.5"}")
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

            // Iniciar servidor X11 embebido antes de lanzar PRoot
            val (screenW, screenH) = when (settings.resolutionLimit) {
                "1080p" -> 1920 to 1080
                else -> 1280 to 720
            }
            val server = EmbeddedX11Server(
                screenWidth = screenW,
                screenHeight = screenH,
                onLog = { line -> appendLog(line) },
                onFirstFrame = { _firstFrameReady.value = true }
            )
            server.attachSurfaceHolder(attachedSurfaceHolder)
            server.start()
            x11Server = server

            if (useVirgl) {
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

            val glBackendLabel = if (hasAdrenoGpu) {
                "zink + Turnip (Adreno /dev/kgsl-3d0)"
            } else {
                "VirGL GPU (OpenGL ES 3.x nativo via /tmp/.virgl_server)"
            }
            appendLog("Renderizador OpenGL: $glBackendLabel")

            // Entorno completo: configurar PATH, WINEPREFIX=/mnt/prefix, HOME, TMPDIR, LANG, TERM y PROOT_TMP_DIR antes de iniciar PRoot
            val processBuilder = ProcessBuilder(prootCommand).apply {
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
                environment()["WINE_D3D_CONFIG"] = "renderer=gl;csmt=0"
                environment()["WINEESYNC"] = "0"
                environment()["WINEFSYNC"] = "0"
                if (hasAdrenoGpu) {
                    environment()["GALLIUM_DRIVER"] = "zink"
                    environment()["VK_ICD_FILENAMES"] = "/opt/driver/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"
                    environment()["TU_DEBUG"] = "noconform"
                    environment()["MESA_GL_VERSION_OVERRIDE"] = "4.5"
                    environment()["MESA_GLSL_VERSION_OVERRIDE"] = "450"
                    environment()["MESA_EXTENSION_OVERRIDE"] = D3D10_REQUIRED_GL_EXTENSIONS
                } else {
                    environment()["GALLIUM_DRIVER"] = "virpipe"
                    environment()["VIRGL_SERVER_PATH"] = "/tmp/.virgl_server"
                    // VirGL 23.1.9 sobre GLES Mali no soporta GL 4.3/4.4 (GL_PRIMITIVE_RESTART_FIXED_INDEX
                    // ni GL_ARB_buffer_storage -> glMapBufferRange falla con GL_INVALID_VALUE).
                    // GL 4.1 ofrece Direct3D 11.0 [level 10.1] sin esos errores.
                    environment()["MESA_GL_VERSION_OVERRIDE"] = "4.1"
                    environment()["MESA_GLSL_VERSION_OVERRIDE"] = "410"
                    // Los drivers GLES de Android (Mali, PowerVR, Xclipse...) no suelen exponer
                    // EXT_polygon_offset_clamp; sin ella WineD3D limita el adaptador a feature level 9_3
                    // y d3d11 falla ("None of the requested D3D feature levels is supported").
                    environment()["MESA_EXTENSION_OVERRIDE"] = "$D3D10_REQUIRED_GL_EXTENSIONS -GL_ARB_buffer_storage"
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
                environment()["PROOT_NO_SECCOMP"] = "1"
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
                            appendLog(line)
                            if (forceGlCore && line.contains("was not built from editor")) {
                                // El juego no incluye shaders OpenGL: no volver a forzar GLCore.
                                glCoreFallbackGames.remove(gameKey)
                                appendLog("Este juego solo incluye shaders Direct3D: OpenGL Core no es viable. " +
                                    "Se usará Direct3D 11 en el próximo inicio.")
                            }
                            if (line.contains("None of the requested D3D feature levels")) {
                                appendLog("DIAG: el driver GL expuesto no alcanza feature level D3D10/11 en WineD3D.")
                            }
                            if (!forceGlCore && !glCoreRetryScheduled &&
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
        virglServer?.stop()
        virglServer = null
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
        json.put("x11", x11Server?.getDiagStatus() ?: "off")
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
                    lower == "wineserver" ||
                    lower == "wine" ||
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
