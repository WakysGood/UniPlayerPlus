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
    MISSING_RUNTIME("Faltan runtimes"),
    RUNNING("En ejecución"),
    ERROR("Error"),
    STOPPED("Detenido")
}

class GameSessionManager(context: Context) {

    private val filesDir: File = context.filesDir
    private val runtimeManager = RuntimeManager(context)
    private val configBuilder = LaunchConfigBuilder(filesDir)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val _state = MutableStateFlow(SessionState.IDLE)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _launchSpec = MutableStateFlow<LaunchSpec?>(null)
    val launchSpec: StateFlow<LaunchSpec?> = _launchSpec.asStateFlow()

    fun prepareSession(game: GameItem, settings: GameSettings) {
        _logs.value = emptyList()
        _state.value = SessionState.PREPARING
        appendLog("Preparando sesión para \"${game.title}\"...")

        try {
            val runtimes = runtimeManager.listRuntimes()
            val spec = configBuilder.build(game, settings, runtimes)
            _launchSpec.value = spec

            appendLog(
                "Detección: Unity=${spec.detection.isUnityProject}, " +
                    "Backend=${spec.detection.backend.label}, Arch=${spec.detection.architecture}"
            )
            appendLog("Ejecutable: ${spec.detection.executableName}")

            val prefixDir = File(spec.prefixPath).apply { mkdirs() }
            val envScriptFile = File(prefixDir, "launch_env.sh")
            val scriptContent = configBuilder.formatEnvScript(spec)
            envScriptFile.writeText(scriptContent)
            envScriptFile.setExecutable(true, false)

            appendLog("Prefijo Wine preparado: ${prefixDir.absolutePath}")
            appendLog("Script generado: ${envScriptFile.absolutePath}")
            appendLog("Comando: ${spec.command}")

            spec.environmentVariables.forEach { (key, value) ->
                appendLog("ENV $key=$value")
            }

            if (spec.missingRuntimes.isNotEmpty()) {
                spec.warnings.forEach { appendLog("AVISO: $it") }
                _state.value = SessionState.MISSING_RUNTIME
                appendLog("Sesión pausada: importa los runtimes faltantes para ejecutar.")
            } else {
                // Cuando se integren los binarios reales de PRoot/Box64/Wine, se invocará aquí.
                _state.value = SessionState.RUNNING
                appendLog("Entorno listo. Esperando motor de ejecución real PRoot/Box64/Wine.")
            }
        } catch (e: Exception) {
            _state.value = SessionState.ERROR
            appendLog("ERROR: ${e.message ?: "No se pudo preparar la sesión"}")
        }
    }

    fun recordVirtualInput(action: String) {
        appendLog("INPUT -> $action")
    }

    fun stopSession() {
        if (_state.value != SessionState.IDLE && _state.value != SessionState.STOPPED) {
            _state.value = SessionState.STOPPED
            appendLog("Sesión detenida por el usuario.")
        }
    }

    private fun appendLog(line: String) {
        val timestamp = timeFormat.format(Date())
        _logs.value = _logs.value + "[$timestamp] $line"
    }
}
