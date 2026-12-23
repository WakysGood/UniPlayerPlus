package com.winlator.renderer

import androidx.annotation.Keep
import java.nio.ByteBuffer

/**
 * Wrapper JNI sobre libwinlator.so para reservar y mapear AHardwareBuffer
 * compartidos entre Vortek (Vulkan nativo en Mali) y EmbeddedX11Server.
 *
 * El nombre de paquete, clase y métodos coinciden con los símbolos JNI en libwinlator.so.
 */
@Keep
class GPUImage(val width: Short, val height: Short) {
    @Volatile
    var stride: Short = width
        private set

    @Volatile
    var nativeHandle: Int = 0
        private set

    var hardwareBufferPtr: Long = 0L
        private set

    private var mappedBuffer: ByteBuffer? = null

    init {
        if (nativeLoaded && width > 0 && height > 0) {
            hardwareBufferPtr = createHardwareBuffer(width, height, true, false)
        }
    }

    @Keep
    private fun setStride(stride: Short) {
        this.stride = stride
    }

    @Keep
    private fun setNativeHandle(nativeHandle: Int) {
        this.nativeHandle = nativeHandle
    }

    fun lockPixels(): ByteBuffer? {
        if (hardwareBufferPtr == 0L) return null
        val existing = mappedBuffer
        if (existing != null) return existing
        val buf = lockHardwareBuffer(hardwareBufferPtr)
        mappedBuffer = buf
        return buf
    }

    fun destroy() {
        val ptr = hardwareBufferPtr
        if (ptr != 0L) {
            val wasLocked = mappedBuffer != null
            mappedBuffer = null
            hardwareBufferPtr = 0L
            runCatching { destroyHardwareBuffer(ptr, wasLocked) }
        }
    }

    private external fun createHardwareBuffer(
        width: Short,
        height: Short,
        cpuAccess: Boolean,
        useHALPixelFormatBGRA8888: Boolean
    ): Long

    private external fun destroyHardwareBuffer(hardwareBufferPtr: Long, locked: Boolean)

    private external fun lockHardwareBuffer(hardwareBufferPtr: Long): ByteBuffer?

    companion object {
        private val nativeLoaded: Boolean by lazy {
            runCatching {
                System.loadLibrary("winlator")
                true
            }.getOrDefault(false)
        }
    }
}
