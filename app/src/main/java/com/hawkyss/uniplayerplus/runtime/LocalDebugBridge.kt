package com.hawkyss.uniplayerplus.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servidor HTTP local en 127.0.0.1:17420 para inspección y control en tiempo real
 * desde el servidor MCP local (scripts/uniplayer_mcp.py) sin copiar logs manualmente.
 */
class LocalDebugBridge(
    private val port: Int = DEFAULT_PORT,
    private val sessionManager: GameSessionManager
) {
    companion object {
        const val DEFAULT_PORT = 17420
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                val ss = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
                serverSocket = ss
                while (running.get() && !ss.isClosed) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                running.set(false)
            }
        }, "UniPlayer-DebugBridge").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor.shutdownNow() }
    }

    private fun handleClient(socket: java.net.Socket) {
        socket.use { sock ->
            sock.soTimeout = 3000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
            }
            val parts = requestLine.split(' ')
            val fullPath = parts.getOrNull(1) ?: "/"
            val path = fullPath.substringBefore('?')
            val query = parseQuery(fullPath.substringAfter('?', ""))

            val (statusCode, bodyJson) = when (path) {
                "/health" -> 200 to JSONObject().put("ok", true).put("port", port)
                "/status" -> 200 to sessionManager.buildDebugStatusJson()
                "/logs" -> {
                    val tail = query["tail"]?.toIntOrNull()?.coerceIn(1, 1000) ?: 150
                    val allLogs = sessionManager.logs.value
                    val slice = if (allLogs.size > tail) allLogs.takeLast(tail) else allLogs
                    val arr = JSONArray()
                    slice.forEach { arr.put(it) }
                    200 to JSONObject()
                        .put("state", sessionManager.state.value.name)
                        .put("total", allLogs.size)
                        .put("lines", arr)
                }
                "/stop" -> {
                    sessionManager.stopSession()
                    200 to JSONObject().put("ok", true).put("state", sessionManager.state.value.name)
                }
                "/smoke" -> {
                    val exe = query["exe"]?.ifBlank { "winecfg" } ?: "winecfg"
                    val started = sessionManager.launchSmokeTestForLastSession(exe)
                    200 to JSONObject().put("ok", started).put("exe", exe)
                }
                "/input/click" -> {
                    val x = query["x"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
                    val y = query["y"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
                    val btn = query["button"] ?: "LEFT_CLICK"
                    sessionManager.sendMouseButton(btn, true, x, y)
                    Thread.sleep(40)
                    sessionManager.sendMouseButton(btn, false, x, y)
                    200 to JSONObject().put("ok", true).put("button", btn).put("x", x).put("y", y)
                }
                "/input/key" -> {
                    val key = query["key"] ?: "ENTER"
                    sessionManager.sendKeyEvent(key, true)
                    Thread.sleep(40)
                    sessionManager.sendKeyEvent(key, false)
                    200 to JSONObject().put("ok", true).put("key", key)
                }
                "/input/mode" -> {
                    val m = query["mode"]?.lowercase() ?: "direct"
                    val target = if (m.contains("touchpad") || m.contains("cursor")) {
                        PointerMode.TOUCHPAD_CURSOR
                    } else {
                        PointerMode.TOUCH_DIRECT
                    }
                    sessionManager.inputController.pointerMode = target
                    200 to JSONObject().put("ok", true).put("mode", target.name)
                }
                else -> 404 to JSONObject().put("error", "Not found: $path")
            }

            val payload = bodyJson.toString().toByteArray(Charsets.UTF_8)
            val statusText = if (statusCode == 200) "OK" else "Not Found"
            val headers = buildString {
                append("HTTP/1.1 $statusCode $statusText\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${payload.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            val out = sock.getOutputStream()
            out.write(headers)
            out.write(payload)
            out.flush()
        }
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val map = linkedMapOf<String, String>()
        qs.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }
}
