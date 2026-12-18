package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import com.hawkyss.uniplayerplus.core.GameItem
import com.hawkyss.uniplayerplus.core.GameSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SessionState(val label: String) {
    IDLE("Inactivo"),
    PREPARING("Preparando"),
    MISSING_RUNTIME("Faltan componentes"),
    RUNNING("En ejecución"),
    ERROR("Error"),
    STOPPED("Detenido")
}

class GameSessionManager(context: Context) {

    private val filesDir: File = context.filesDir
    private val runtimeManager = RuntimeManager(context)
    private val containerManager = EmbeddedContainerManager(context)
    private val configBuilder = LaunchConfigBuilder(filesDir)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var activeProcess: Process? = null

    private val _state = MutableStateFlow(SessionState.IDLE)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _launchSpec = MutableStateFlow<LaunchSpec?>(null)
    val launchSpec: StateFlow<LaunchSpec?> = _launchSpec.asStateFlow()

    private val _containerStatus = MutableStateFlow<ContainerStatus?>(null)
    val containerStatus: StateFlow<ContainerStatus?> = _containerStatus.asStateFlow()

    fun prepareSession(game: GameItem, settings: GameSettings) {
        stopSession()
        _logs.value = emptyList()
        _state.value = SessionState.PREPARING
        appendLog("Preparando sesión autónoma para \"${game.title}\"...")

        try {
            val runtimes = runtimeManager.listRuntimes()
            val spec = configBuilder.build(game, settings, runtimes)
            val status = containerManager.checkEnvironment()
            _launchSpec.value = spec
            _containerStatus.value = status

            appendLog(
                "Detección: Unity=${spec.detection.isUnityProject}, " +
                    "Backend=${spec.detection.backend.label}, Arch=${spec.detection.architecture}"
            )
            appendLog("Ejecutable: ${spec.detection.executableName}")

            val prefixDir = File(spec.prefixPath).apply { mkdirs() }
            val envScriptFile = File(prefixDir, "launch_env.sh")
            envScriptFile.writeText(configBuilder.formatEnvScript(spec))
            envScriptFile.setExecutable(true, false)

            appendLog("Prefijo Wine preparado: ${prefixDir.absolutePath}")
            appendLog("Script generado: ${envScriptFile.absolutePath}")

            val prootCommand = containerManager.buildStandaloneProotCommand(
                spec = spec,
                gameFolder = spec.detection.resolvedFolder ?: game.folderPath
            )
            appendLog("Comando PRoot standalone listo (${prootCommand.size} args).")

            val missingContainer = status.missingContainerComponents
            val missingRuntimes = status.missingRuntimes

            if (missingContainer.isNotEmpty() || missingRuntimes.isNotEmpty()) {
                missingContainer.forEach { appendLog("CONTENEDOR FALTANTE: $it") }
                missingRuntimes.forEach { appendLog("RUNTIME FALTANTE: ${it.displayName}") }
                _state.value = SessionState.MISSING_RUNTIME
                appendLog("Sesión pausada: completa los componentes internos faltantes.")
                return
            }

            // Entorno completo: preparar ProcessBuilder con salida combinada para captura en vivo
            val processBuilder = ProcessBuilder(prootCommand).apply {
                redirectErrorStream(true)
                environment()["LD_LIBRARY_PATH"] = containerManager.nativeLibDir.absolutePath
                environment()["PROOT_TMP_DIR"] = containerManager.tmpDir.absolutePath
                environment().putAll(spec.environmentVariables)
            }

            activeProcess = processBuilder.start()
            _state.value = SessionState.RUNNING
            appendLog("Proceso PRoot iniciado.")

            Thread {
                try {
                    activeProcess?.inputStream?.bufferedReader()?.useLines { lines ->
                        lines.forEach { line -> appendLog(line) }
                    }
                    val exitCode = activeProcess?.waitFor() ?: -1
                    appendLog("Proceso finalizado (código $exitCode).")
                    if (_state.value == SessionState.RUNNING) {
                        _state.value = SessionState.STOPPED
                    }
                } catch (e: Exception) {
                    if (_state.value == SessionState.RUNNING) {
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
    }

    fun stopSession() {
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
        if (_state.value != SessionState.IDLE && _state.value != SessionState.STOPPED) {
            _state.value = SessionState.STOPPED
            appendLog("Sesión detenida.")
        }
    }

    private fun appendLog(line: String) {
        val timestamp = timeFormat.format(Date())
        _logs.value = _logs.value + "[$timestamp] $line"
    }
}
