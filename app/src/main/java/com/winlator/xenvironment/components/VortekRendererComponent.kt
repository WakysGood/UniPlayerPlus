package com.winlator.xenvironment.components

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.annotation.Keep
import com.winlator.renderer.GPUImage
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Servidor Vortek Vulkan embebido sobre socket Unix (/tmp/.vortek/V0) respaldado por
 * libvortekrenderer.so. Permite que DXVK 1.10.3 ejecute Vulkan nativo directamente en GPUs Mali.
 */
@Keep
class VortekRendererComponent(
    private val nativeLibDir: String,
    private val socketFile: File,
    private val onLog: (String) -> Unit = {},
    private val resolveWindowSize: (Int) -> Pair<Int, Int>? = { null },
    private val onPresentFrame: (Int, ByteBuffer, Int, Int, Int) -> Unit = { _, _, _, _, _ -> }
) {
    @Keep
    class Options {
        @JvmField var vkMaxVersion: Int = (1 shl 22) or (1 shl 12) or 0 // Vulkan 1.1.0 (seguro para Mali-G57 + DXVK 1.10.3)
        @JvmField var maxDeviceMemory: Short = 2048
        @JvmField var imageCacheSize: Short = 256
        @JvmField var maxFramerate: Short = 60
        @JvmField var resourceMemoryType: Byte = 0
        @JvmField var presentMode: Byte = 1
        @JvmField var asyncPipelineCreation: Boolean = true
        @JvmField var exposedDeviceExtensions: Array<String>? = null
        @JvmField var libvulkanPath: String? = null
    }

    private val options = Options()
    private val running = AtomicBoolean(false)
    private val activeClients = AtomicInteger(0)
    private val presentCount = AtomicLong(0)
    private val extraReqCount = AtomicLong(0)
    private val extraReqTotalUs = AtomicLong(0)
    private val windowImages = ConcurrentHashMap<Int, GPUImage>()

    private var boundSocket: LocalSocket? = null
    private var serverSocket: LocalServerSocket? = null
    private var acceptThread: Thread? = null

    private external fun initVulkanWrapper(nativeLibDir: String, libvulkanPath: String?)
    private external fun createVkContext(clientFd: Int, options: Options): Long
    private external fun destroyVkContext(contextPtr: Long)
    private external fun handleExtraDataRequest(contextPtr: Long, requestId: Int, requestLength: Int): Boolean

    fun getDiagStatus(): String {
        val presents = presentCount.get()
        val reqs = extraReqCount.get()
        val totalMs = extraReqTotalUs.get().toDouble() / 1000.0
        val reqsPerFrame = if (presents > 0L) String.format(java.util.Locale.US, "%.1f", reqs.toDouble() / presents) else "0.0"
        val msPerFrame = if (presents > 0L) String.format(java.util.Locale.US, "%.2f", totalMs / presents) else "0.00"
        return "clients=${activeClients.get()} presents=$presents images=${windowImages.size} extraReqs=$reqs reqsPerFrame=$reqsPerFrame ipcMsPerFrame=$msPerFrame"
    }

    @Keep
    fun getWindowWidth(windowId: Int): Short {
        val w = resolveWindowSize(windowId)?.first ?: 1280
        return w.coerceIn(1, 4096).toShort()
    }

    @Keep
    fun getWindowHeight(windowId: Int): Short {
        val h = resolveWindowSize(windowId)?.second ?: 720
        return h.coerceIn(1, 4096).toShort()
    }

    @Keep
    fun getWindowHardwareBuffer(windowId: Int, forceCreate: Boolean): Long {
        val (w, h) = resolveWindowSize(windowId) ?: (1280 to 720)
        val sw = w.coerceIn(1, 4096).toShort()
        val sh = h.coerceIn(1, 4096).toShort()
        val existing = windowImages[windowId]
        if (existing != null && !forceCreate && existing.width == sw && existing.height == sh && existing.hardwareBufferPtr != 0L) {
            return existing.hardwareBufferPtr
        }
        existing?.destroy()
        val img = GPUImage(sw, sh)
        if (img.hardwareBufferPtr == 0L) {
            onLog("ERROR Vortek: GPUImage.createHardwareBuffer(${sw}x${sh}) falló para wid=0x${windowId.toString(16)}")
            return 0L
        }
        windowImages[windowId] = img
        onLog("Vortek AHardwareBuffer creado para wid=0x${windowId.toString(16)} (${sw}x${sh}, stride=${img.stride})")
        return img.hardwareBufferPtr
    }

    @Keep
    fun updateWindowContent(windowId: Int) {
        val img = windowImages[windowId] ?: return
        val buf = img.lockPixels() ?: return
        val w = img.width.toInt()
        val h = img.height.toInt()
        val stride = img.stride.toInt().coerceAtLeast(w)
        presentCount.incrementAndGet()
        onPresentFrame(windowId, buf, w, h, stride)
    }

    fun start(): Boolean {
        if (running.get()) return true
        if (!nativeLoaded) {
            onLog("WARN: No se pudo cargar libvortekrenderer.so ($nativeLoadError).")
            return false
        }
        return try {
            initVulkanWrapper(nativeLibDir, options.libvulkanPath)

            val parentDir = socketFile.parentFile
            if (parentDir != null) {
                parentDir.mkdirs()
                runCatching { Os.chmod(parentDir.absolutePath, 511) } // 0777
            }
            runCatching { Os.remove(socketFile.absolutePath) }
            runCatching { socketFile.delete() }

            val sock = LocalSocket(LocalSocket.SOCKET_STREAM)
            sock.bind(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            runCatching { Os.chmod(socketFile.absolutePath, 438) } // 0666
            val server = LocalServerSocket(sock.fileDescriptor)

            boundSocket = sock
            serverSocket = server
            running.set(true)

            acceptThread = Thread({ runAcceptLoop(server) }, "UniPlayer-Vortek-Accept").apply {
                isDaemon = true
                start()
            }
            onLog(
                "Servidor Vortek Vulkan escuchando en ${socketFile.parentFile?.name}/${socketFile.name} " +
                    "(vkMax=1.1.0, maxMem=${options.maxDeviceMemory}MB, imgCache=${options.imageCacheSize}MB, resMemType=${options.resourceMemoryType})."
            )
            true
        } catch (e: Throwable) {
            onLog("WARN: No se pudo iniciar servidor Vortek Vulkan: ${e.javaClass.simpleName}: ${e.message}")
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
        runCatching { acceptThread?.join(400L) }
        acceptThread = null
        windowImages.values.forEach { runCatching { it.destroy() } }
        windowImages.clear()
        runCatching { Os.remove(socketFile.absolutePath) }
        runCatching { socketFile.delete() }
    }

    private fun runAcceptLoop(server: LocalServerSocket) {
        while (running.get()) {
            try {
                val client = server.accept() ?: continue
                val pfd = ParcelFileDescriptor.dup(client.fileDescriptor)
                runCatching { client.close() }
                Thread({ handleClient(pfd) }, "UniPlayer-Vortek-Client-${pfd.fd}").apply {
                    isDaemon = true
                    start()
                }
            } catch (e: Throwable) {
                if (running.get()) {
                    onLog("Vortek accept finalizado: ${e.message}")
                }
                break
            }
        }
    }

    private fun handleClient(pfd: ParcelFileDescriptor) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        val fd = pfd.fd
        activeClients.incrementAndGet()
        onLog("Cliente Vortek Vulkan conectado (fd=$fd).")
        var contextPtr = 0L
        val header = ByteArray(8)
        val fis = FileInputStream(pfd.fileDescriptor)
        val pollArr = arrayOf(
            StructPollfd().apply {
                this.fd = pfd.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
        )
        try {
            while (running.get()) {
                val ready = try {
                    Os.poll(pollArr, 50)
                } catch (_: Throwable) {
                    break
                }
                if (ready == 0) continue
                val revents = pollArr[0].revents.toInt()
                if ((revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)) != 0 &&
                    (revents and OsConstants.POLLIN) == 0
                ) {
                    break
                }
                var read = 0
                while (read < 8) {
                    val n = fis.read(header, read, 8 - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < 8) break

                val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val requestCode = bb.int
                val requestLength = bb.int
                if (requestCode == 1) {
                    val fdValid = pfd.fileDescriptor.valid()
                    val fdStatErrno = try {
                        Os.fstat(pfd.fileDescriptor)
                        0
                    } catch (e: android.system.ErrnoException) {
                        e.errno
                    }
                    if (!fdValid || fdStatErrno != 0) {
                        onLog("ERROR Vortek: fd=$fd cerrado/inválido antes de createVkContext (fdValid=$fdValid, errno=$fdStatErrno).")
                        break
                    }
                    contextPtr = createVkContext(fd, options)
                    if (contextPtr == 0L) {
                        val postErrno = try {
                            Os.fstat(pfd.fileDescriptor)
                            0
                        } catch (e: android.system.ErrnoException) {
                            e.errno
                        }
                        onLog(
                            "ERROR Vortek: createVkContext(fd=$fd) falló (ret=0, fdValid=${pfd.fileDescriptor.valid()}, " +
                                "fstatErrno=$postErrno, vkMax=0x${options.vkMaxVersion.toString(16)}, maxMem=${options.maxDeviceMemory}, " +
                                "imgCache=${options.imageCacheSize}, resMemType=${options.resourceMemoryType})."
                        )
                        break
                    }
                    onLog("Vortek contexto Vulkan creado (fd=$fd, ptr=0x${java.lang.Long.toHexString(contextPtr)}).")
                } else if (requestCode > 32767 && (requestCode ushr 16) == 2) {
                    if (contextPtr == 0L) break
                    val requestId = requestCode and 0xFFFF
                    val t0 = android.os.SystemClock.elapsedRealtimeNanos()
                    val ok = handleExtraDataRequest(contextPtr, requestId, requestLength)
                    val dtUs = (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1000L
                    extraReqCount.incrementAndGet()
                    extraReqTotalUs.addAndGet(dtUs)
                    if (!ok) {
                        onLog("ERROR Vortek: handleExtraDataRequest(id=$requestId, len=$requestLength) falló.")
                        break
                    }
                }
            }
        } catch (e: Throwable) {
            if (running.get()) {
                onLog("Vortek cliente fd=$fd cerrado: ${e.message}")
            }
        } finally {
            if (contextPtr != 0L) {
                runCatching { destroyVkContext(contextPtr) }
            }
            runCatching { fis.close() }
            runCatching { pfd.close() }
            activeClients.decrementAndGet()
            onLog("Cliente Vortek Vulkan desconectado (fd=$fd).")
        }
    }

    companion object {
        @Volatile
        private var nativeLoadError: String? = null

        private val nativeLoaded: Boolean by lazy {
            try {
                System.loadLibrary("winlator")
                System.loadLibrary("vortekrenderer")
                true
            } catch (e: Throwable) {
                nativeLoadError = "${e.javaClass.simpleName}: ${e.message}"
                false
            }
        }
    }
}
