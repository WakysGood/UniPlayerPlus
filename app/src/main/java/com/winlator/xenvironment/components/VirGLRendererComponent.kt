package com.winlator.xenvironment.components

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.opengl.GLES30
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.annotation.Keep
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servidor VirGL nativo embebido sobre socket Unix (/tmp/.virgl_server) respaldado por
 * libvirglrenderer.so (aceleración GPU OpenGL ES 3.x/EGL universal para Mali, Adreno, Exynos, Tensor).
 *
 * El nombre de paquete y clase coincide exactamente con los símbolos JNI exportados por libvirglrenderer.so.
 */
@Keep
class VirGLRendererComponent(
    private val socketFile: File,
    private val onLog: (String) -> Unit = {},
    private val resolveWindowSize: (Int) -> Pair<Int, Int>? = { null },
    private val onFlushFrame: (Int, ByteBuffer, Int, Int) -> Unit = { _, _, _, _ -> }
) {
    private data class ActiveClient(
        val fd: Int,
        val pfd: ParcelFileDescriptor,
        val clientPtr: Long
    )

    private val running = AtomicBoolean(false)
    private val firstFlushLogged = AtomicBoolean(false)
    private val flushCount = java.util.concurrent.atomic.AtomicLong(0)
    private val totalRequests = java.util.concurrent.atomic.AtomicLong(0)
    private val inHandleRequest = AtomicBoolean(false)
    private val handleRequestStartMs = java.util.concurrent.atomic.AtomicLong(0)
    private val activeClientCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val pendingAccepts = ConcurrentLinkedQueue<ParcelFileDescriptor>()
    private val deadFds = ConcurrentHashMap.newKeySet<Int>()
    private var readbackBuffer: ByteBuffer? = null
    private val prevFboArr = IntArray(1)
    private val prevAlignArr = IntArray(1)
    private val prevPackBufArr = IntArray(1)
    private val prevRowLenArr = IntArray(1)
    private val prevSkipPixArr = IntArray(1)
    private val prevSkipRowsArr = IntArray(1)
    private val prevReadBufArr = IntArray(1)

    private var boundSocket: LocalSocket? = null
    private var serverSocket: LocalServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerThread: Thread? = null

    private external fun handleNewConnection(fd: Int): Long
    private external fun handleRequest(clientPtr: Long)
    private external fun destroyClient(clientPtr: Long)
    private external fun destroyRenderer(clientPtr: Long)
    private external fun getCurrentEGLContextPtr(): Long

    fun getDiagStatus(): String {
        val stuckMs = if (inHandleRequest.get()) {
            (System.currentTimeMillis() - handleRequestStartMs.get()).coerceAtLeast(0L)
        } else 0L
        return "clients=${activeClientCount.get()} reqs=${totalRequests.get()} flushes=${flushCount.get()} inCall=${inHandleRequest.get()}(${stuckMs}ms)"
    }

    @Keep
    fun killConnection(fd: Int) {
        deadFds.add(fd)
    }

    @Keep
    fun flushFrontbuffer(drawableId: Int, framebuffer: Int) {
        val isFirst = firstFlushLogged.compareAndSet(false, true)
        if (framebuffer <= 0) {
            if (isFirst) {
                onLog("VirGL flushFrontbuffer drawable=0x${drawableId.toString(16)} fbo=$framebuffer (ignorado: fbo<=0)")
            }
            return
        }
        try {
            val (w, h) = resolveWindowSize(drawableId) ?: (1280 to 720)
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return

            val needed = w * h * 4
            var buf = readbackBuffer
            if (buf == null || buf.capacity() < needed) {
                buf = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
                readbackBuffer = buf
            }
            buf.clear()

            GLES30.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, prevFboArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_PACK_ALIGNMENT, prevAlignArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_PIXEL_PACK_BUFFER_BINDING, prevPackBufArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_PACK_ROW_LENGTH, prevRowLenArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_PACK_SKIP_PIXELS, prevSkipPixArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_PACK_SKIP_ROWS, prevSkipRowsArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_READ_BUFFER, prevReadBufArr, 0)

            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, framebuffer)
            GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
            val fboStatus = GLES30.glCheckFramebufferStatus(GLES30.GL_READ_FRAMEBUFFER)
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            val glErr = GLES30.glGetError()

            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, prevAlignArr[0].coerceAtLeast(1))
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, prevRowLenArr[0])
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, prevSkipPixArr[0])
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, prevSkipRowsArr[0])
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, prevPackBufArr[0])
            if (prevReadBufArr[0] != 0) {
                GLES30.glReadBuffer(prevReadBufArr[0])
            }
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, prevFboArr[0])

            val n = flushCount.incrementAndGet()
            if (n <= 10 || n % 60L == 0L) {
                var nonZero = 0
                var maxC = 0
                val step = ((w * h) / 64).coerceAtLeast(1)
                var px = 0
                while (px < w * h) {
                    val idx = px * 4
                    val r0 = buf.get(idx).toInt() and 0xFF
                    val g0 = buf.get(idx + 1).toInt() and 0xFF
                    val b0 = buf.get(idx + 2).toInt() and 0xFF
                    val m = maxOf(r0, g0, b0)
                    if (m > 0) nonZero++
                    if (m > maxC) maxC = m
                    px += step
                }
                val mid = ((h / 2) * w + (w / 2)) * 4
                val r = buf.get(mid).toInt() and 0xFF
                val g = buf.get(mid + 1).toInt() and 0xFF
                val b = buf.get(mid + 2).toInt() and 0xFF
                val a = buf.get(mid + 3).toInt() and 0xFF
                onLog("VirGL flush #$n drawable=0x${drawableId.toString(16)} fbo=$framebuffer ${w}x${h} status=0x${fboStatus.toString(16)} err=0x${glErr.toString(16)} center=($r,$g,$b,$a) nonZero=$nonZero max=$maxC")
            }
            if (fboStatus == GLES30.GL_FRAMEBUFFER_COMPLETE && glErr == GLES30.GL_NO_ERROR) {
                buf.position(0)
                buf.limit(needed)
                onFlushFrame(drawableId, buf, w, h)
            }
        } catch (e: Throwable) {
            if (isFirst) {
                onLog("ERROR VirGL flushFrontbuffer: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    fun start(): Boolean {
        if (running.get()) return true
        if (!nativeLoaded) {
            onLog("WARN: No se pudo cargar libvirglrenderer.so ($nativeLoadError).")
            return false
        }

        return try {
            socketFile.parentFile?.mkdirs()
            runCatching { Os.remove(socketFile.absolutePath) }
            runCatching { socketFile.delete() }

            val sock = LocalSocket(LocalSocket.SOCKET_STREAM)
            sock.bind(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            runCatching { Os.chmod(socketFile.absolutePath, 438) } // 0666
            val server = LocalServerSocket(sock.fileDescriptor)

            boundSocket = sock
            serverSocket = server
            running.set(true)

            workerThread = Thread({ runWorkerLoop() }, "UniPlayer-VirGL-EGL").apply {
                isDaemon = true
                start()
            }
            acceptThread = Thread({ runAcceptLoop(server) }, "UniPlayer-VirGL-Accept").apply {
                isDaemon = true
                start()
            }

            onLog("Servidor VirGL GPU (OpenGL ES nativo) escuchando en ${socketFile.name}.")
            true
        } catch (e: Throwable) {
            onLog("WARN: No se pudo iniciar servidor VirGL GPU: ${e.javaClass.simpleName}: ${e.message}")
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        runCatching { boundSocket?.close() }
        serverSocket = null
        boundSocket = null
        acceptThread?.interrupt()
        workerThread?.interrupt()
        runCatching { workerThread?.join(500L) }
        runCatching { acceptThread?.join(200L) }
        acceptThread = null
        workerThread = null
        while (true) {
            val pfd = pendingAccepts.poll() ?: break
            runCatching { pfd.close() }
        }
        runCatching { Os.remove(socketFile.absolutePath) }
        runCatching { socketFile.delete() }
    }

    private fun runAcceptLoop(server: LocalServerSocket) {
        while (running.get()) {
            try {
                val client = server.accept() ?: continue
                val pfd = ParcelFileDescriptor.dup(client.fileDescriptor)
                runCatching { client.close() }
                pendingAccepts.add(pfd)
                onLog("Cliente VirGL GPU conectado (fd=${pfd.fd}).")
            } catch (e: Throwable) {
                if (running.get()) {
                    onLog("VirGL accept finalizado: ${e.message}")
                }
                break
            }
        }
    }

    private fun runWorkerLoop() {
        val activeClients = LinkedHashMap<Int, ActiveClient>()
        try {
            while (running.get()) {
                // 1) Registrar clientes nuevos en el hilo único de EGL/VirGL
                while (true) {
                    val pfd = pendingAccepts.poll() ?: break
                    val fd = pfd.fd
                    val ptr = try {
                        handleNewConnection(fd)
                    } catch (e: Throwable) {
                        onLog("ERROR VirGL handleNewConnection(fd=$fd): ${e.message}")
                        0L
                    }
                    if (ptr != 0L) {
                        activeClients[fd] = ActiveClient(fd, pfd, ptr)
                        activeClientCount.set(activeClients.size)
                    } else {
                        runCatching { pfd.close() }
                    }
                }

                if (activeClients.isEmpty()) {
                    try {
                        Thread.sleep(10)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                val snapshot = activeClients.values.toList()
                val pollFds = Array(snapshot.size) { idx ->
                    StructPollfd().apply {
                        fd = snapshot[idx].pfd.fileDescriptor
                        events = OsConstants.POLLIN.toShort()
                    }
                }

                val ready = try {
                    Os.poll(pollFds, 16)
                } catch (_: Throwable) {
                    0
                }

                if (ready > 0) {
                    for (i in snapshot.indices) {
                        val revents = pollFds[i].revents.toInt()
                        if (revents == 0) continue
                        val client = snapshot[i]
                        if ((revents and OsConstants.POLLIN) != 0) {
                            try {
                                handleRequestStartMs.set(System.currentTimeMillis())
                                inHandleRequest.set(true)
                                handleRequest(client.clientPtr)
                                totalRequests.incrementAndGet()
                            } catch (e: Throwable) {
                                onLog("ERROR VirGL handleRequest(fd=${client.fd}): ${e.message}")
                                deadFds.add(client.fd)
                            } finally {
                                inHandleRequest.set(false)
                            }
                        } else if ((revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)) != 0) {
                            deadFds.add(client.fd)
                        }
                    }
                }

                if (deadFds.isNotEmpty()) {
                    val toRemove = deadFds.toList()
                    deadFds.clear()
                    for (fd in toRemove) {
                        val removed = activeClients.remove(fd) ?: continue
                        activeClientCount.set(activeClients.size)
                        onLog("Cliente VirGL GPU desconectado (fd=$fd).")
                        runCatching { destroyClient(removed.clientPtr) }
                        runCatching { removed.pfd.close() }
                    }
                }
            }
        } finally {
            activeClients.values.forEach { client ->
                runCatching { destroyClient(client.clientPtr) }
                runCatching { client.pfd.close() }
            }
            activeClients.clear()
        }
    }

    companion object {
        @Volatile
        private var nativeLoadError: String? = null

        private val nativeLoaded: Boolean by lazy {
            try {
                System.loadLibrary("winlator")
                System.loadLibrary("virglrenderer")
                true
            } catch (e: Throwable) {
                nativeLoadError = "${e.javaClass.simpleName}: ${e.message}"
                false
            }
        }
    }
}
