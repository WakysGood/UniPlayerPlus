package com.hawkyss.uniplayerplus.runtime

import android.system.Os
import java.io.File

/**
 * Ejecuta el servidor PulseAudio nativo incluido (libpulseaudio.so + module-aaudio-sink.so)
 * sobre un socket UNIX en tmpDir/.pulse_socket para que Wine (winepulse.drv) reproduzca
 * audio nativamente a través de Android AAudio sin depender de ALSA/android_aserver.
 */
class EmbeddedPulseAudioServer(
    private val nativeLibDir: File,
    private val pulseDir: File,
    private val tmpDir: File,
    private val onLog: (String) -> Unit
) {
    companion object {
        const val SOCKET_NAME = ".pulse_socket"
        const val CLIENT_CONF_NAME = "pulse_client.conf"
        const val CONTAINER_SOCKET_URI = "unix:/tmp/$SOCKET_NAME"
        const val CONTAINER_CLIENT_CONF = "/tmp/$CLIENT_CONF_NAME"
    }

    @Volatile
    private var process: Process? = null

    private val socketFile: File
        get() = File(tmpDir, SOCKET_NAME)

    fun start(): Boolean {
        stop()

        val pulseBinary = File(nativeLibDir, "libpulseaudio.so")
        if (!pulseBinary.isFile) {
            onLog("WARN: libpulseaudio.so no encontrado en ${nativeLibDir.absolutePath}; audio desactivado.")
            return false
        }

        val modulesDir = File(pulseDir, "modules")
        val unixMod = File(modulesDir, "module-native-protocol-unix.so")
        val aaudioMod = File(modulesDir, "module-aaudio-sink.so")
        if (!unixMod.isFile || !aaudioMod.isFile) {
            onLog("WARN: Módulos PulseAudio faltantes en ${modulesDir.absolutePath}; audio desactivado.")
            return false
        }

        // Asegurar permisos de solo lectura + ejecución (0555) en módulos para compatibilidad Android 14+
        modulesDir.listFiles()?.forEach { modFile ->
            if (modFile.isFile && modFile.name.endsWith(".so")) {
                runCatching { Os.chmod(modFile.absolutePath, 365) } // 0555
            }
        }

        tmpDir.mkdirs()
        pulseDir.mkdirs()
        runCatching { socketFile.delete() }

        val defaultPa = File(pulseDir, "default.pa")
        defaultPa.writeText(
            buildString {
                appendLine(
                    "load-module module-native-protocol-unix " +
                        "auth-anonymous=1 auth-cookie-enabled=0 srbchannel=false " +
                        "socket=${socketFile.absolutePath}"
                )
                appendLine("load-module module-aaudio-sink rate=48000")
            }
        )

        val clientConf = File(tmpDir, CLIENT_CONF_NAME)
        clientConf.writeText(
            buildString {
                appendLine("default-server = $CONTAINER_SOCKET_URI")
                appendLine("autospawn = no")
                appendLine("enable-shm = no")
            }
        )

        val cmd = listOf(
            pulseBinary.absolutePath,
            "--system=false",
            "--disable-shm=true",
            "--fail=false",
            "-n",
            "--file=${defaultPa.absolutePath}",
            "--daemonize=false",
            "--use-pid-file=false",
            "--exit-idle-time=-1",
            "--log-target=stderr",
            "--log-level=notice",
            "--dl-search-path=${modulesDir.absolutePath}"
        )

        return try {
            val pb = ProcessBuilder(cmd).apply {
                directory(pulseDir)
                redirectErrorStream(true)
                environment()["LD_LIBRARY_PATH"] = "${nativeLibDir.absolutePath}:${modulesDir.absolutePath}"
                environment()["HOME"] = pulseDir.absolutePath
                environment()["TMPDIR"] = tmpDir.absolutePath
                environment()["PULSE_RUNTIME_PATH"] = pulseDir.absolutePath
                environment()["PULSE_STATE_PATH"] = pulseDir.absolutePath
                environment()["PULSE_CONFIG_PATH"] = pulseDir.absolutePath
                environment()["PULSE_DLPATH"] = modulesDir.absolutePath
            }
            val proc = pb.start()
            process = proc

            Thread({
                runCatching {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.isNotBlank()) {
                                onLog("PulseAudio: $line")
                            }
                        }
                    }
                }
            }, "EmbeddedPulseAudio-Log").apply {
                isDaemon = true
                start()
            }

            // Esperar brevemente a que PulseAudio cree el socket UNIX antes de arrancar Wine
            val deadline = System.currentTimeMillis() + 1500L
            while (System.currentTimeMillis() < deadline && proc.isAlive) {
                if (socketFile.exists()) break
                Thread.sleep(50L)
            }

            if (socketFile.exists()) {
                onLog("Servidor PulseAudio (AAudio) escuchando en $SOCKET_NAME.")
                true
            } else {
                onLog("WARN: PulseAudio no creó $SOCKET_NAME (alive=${proc.isAlive}).")
                false
            }
        } catch (e: Exception) {
            onLog("WARN: Error iniciando PulseAudio: ${e.message}")
            stop()
            false
        }
    }

    fun getDiagStatus(): String {
        val alive = process?.isAlive == true
        return "alive=$alive sock=${socketFile.exists()}"
    }

    fun stop() {
        val proc = process
        process = null
        if (proc != null) {
            runCatching {
                proc.destroy()
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
            }
        }
        runCatching { socketFile.delete() }
    }
}
