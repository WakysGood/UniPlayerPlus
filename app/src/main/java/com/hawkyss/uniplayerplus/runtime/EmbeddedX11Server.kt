package com.hawkyss.uniplayerplus.runtime

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.SurfaceHolder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Servidor X11 embebido en Kotlin puro sobre TCP local (127.0.0.1:6000 -> DISPLAY=127.0.0.1:0).
 * Permite que Wine (winex11.drv) cree su ventana, reciba eventos de ratón/teclado y dibuje
 * directamente sobre el SurfaceView de GameSessionScreen sin depender de apps externas.
 */
class EmbeddedX11Server(
    val screenWidth: Int = 1280,
    val screenHeight: Int = 720,
    private val onLog: (String) -> Unit = {},
    private val onFirstFrame: () -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private val firstFrameFired = AtomicBoolean(false)
    private val frameDirty = AtomicBoolean(false)
    private val firstPutImageLogged = AtomicBoolean(false)
    private val totalRequests = java.util.concurrent.atomic.AtomicLong(0)
    private val putImageCount = java.util.concurrent.atomic.AtomicLong(0)
    private val recentOpcodes = java.util.concurrent.ConcurrentLinkedDeque<String>()
    private var serverSocket: ServerSocket? = null
    private val acceptExecutor = Executors.newSingleThreadExecutor()
    private val clientExecutor = Executors.newCachedThreadPool()
    private var renderScheduler: ScheduledExecutorService? = null
    private val clients = CopyOnWriteArrayList<ClientSession>()

    @Volatile
    private var surfaceHolder: SurfaceHolder? = null

    private val framebuffer: Bitmap = Bitmap.createBitmap(screenWidth, screenHeight, Bitmap.Config.ARGB_8888)
    private val fbCanvas = Canvas(framebuffer)
    private val fbLock = Any()

    private val rootWindowId = 0x00000020
    private val defaultVisualId = 0x00000021
    private val defaultColormapId = 0x00000022
    private val nextAtomId = AtomicInteger(100)
    private val nextClientSlot = AtomicInteger(1)
    private val atoms = ConcurrentHashMap<String, Int>()
    private val atomNames = ConcurrentHashMap<Int, String>()
    private val windows = ConcurrentHashMap<Int, XWindow>()
    private val pixmaps = ConcurrentHashMap<Int, Bitmap>()
    private val gcs = ConcurrentHashMap<Int, XGc>()

    @Volatile
    private var inputFocusWindow = rootWindowId

    @Volatile
    private var pointerX = screenWidth / 2

    @Volatile
    private var pointerY = screenHeight / 2

    var displayNumber: Int = 0
        private set

    val displayString: String
        get() = "127.0.0.1:$displayNumber"

    private data class XWindow(
        val id: Int,
        var parentId: Int,
        var x: Int,
        var y: Int,
        var width: Int,
        var height: Int,
        var mapped: Boolean = false,
        var overrideRedirect: Boolean = false,
        var eventMask: Int = 0,
        val properties: ConcurrentHashMap<Int, XProperty> = ConcurrentHashMap()
    )

    private data class XProperty(
        val type: Int,
        val format: Int,
        val data: ByteArray
    )

    private data class XGc(
        var foreground: Int = Color.WHITE,
        var background: Int = Color.BLACK
    )

    init {
        registerPredefinedAtoms()
        windows[rootWindowId] = XWindow(
            id = rootWindowId,
            parentId = 0,
            x = 0,
            y = 0,
            width = screenWidth,
            height = screenHeight,
            mapped = true
        )
        synchronized(fbLock) {
            fbCanvas.drawColor(Color.BLACK)
        }
    }

    fun getDiagStatus(): String {
        val bigWins = windows.values.filter { it.id != rootWindowId && (it.width >= 64 || it.height >= 64) }
            .joinToString(",") { "0x${it.id.toString(16)}(${it.width}x${it.height},m=${it.mapped},or=${it.overrideRedirect})" }
        val ops = recentOpcodes.toList().takeLast(12).joinToString(",")
        return "clients=${clients.size} reqs=${totalRequests.get()} putImg=${putImageCount.get()} wins=[$bigWins] lastOps=[$ops]"
    }

    fun attachSurfaceHolder(holder: SurfaceHolder?) {
        surfaceHolder = holder
        if (holder != null) {
            renderFramebufferToSurface()
        }
    }

    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val socket = ServerSocket(6000, 16, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            displayNumber = socket.localPort - 6000
            running.set(true)
            onLog("Servidor X11 embebido escuchando en DISPLAY=$displayString (${screenWidth}x${screenHeight}).")
            renderScheduler = Executors.newSingleThreadScheduledExecutor().also { scheduler ->
                scheduler.scheduleAtFixedRate({
                    if (running.get() && frameDirty.compareAndSet(true, false)) {
                        renderFramebufferToSurface()
                    }
                }, 16L, 16L, TimeUnit.MILLISECONDS)
            }
            acceptExecutor.execute {
                while (running.get()) {
                    try {
                        val client = socket.accept()
                        client.tcpNoDelay = true
                        val session = ClientSession(client)
                        clients.add(session)
                        clientExecutor.execute { session.run() }
                    } catch (_: Exception) {
                        if (!running.get()) break
                    }
                }
            }
            true
        } catch (e: Exception) {
            onLog("WARN: No se pudo iniciar servidor X11 en puerto 6000: ${e.message}")
            false
        }
    }

    fun stop() {
        running.set(false)
        runCatching { renderScheduler?.shutdownNow() }
        renderScheduler = null
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptExecutor.shutdownNow() }
        runCatching { clientExecutor.shutdownNow() }
        pixmaps.values.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
        pixmaps.clear()
        windows.clear()
        gcs.clear()
        synchronized(fbLock) {
            if (!framebuffer.isRecycled) {
                framebuffer.recycle()
            }
        }
    }

    fun sendPointerMove(normX: Float, normY: Float) {
        pointerX = (normX.coerceIn(0f, 1f) * screenWidth).toInt()
        pointerY = (normY.coerceIn(0f, 1f) * screenHeight).toInt()
        broadcastPointerEvent(opcode = 6, detail = 0)
    }

    fun sendMouseButton(button: String, pressed: Boolean, normX: Float, normY: Float) {
        pointerX = (normX.coerceIn(0f, 1f) * screenWidth).toInt()
        pointerY = (normY.coerceIn(0f, 1f) * screenHeight).toInt()
        val detail = when (button.uppercase()) {
            "RIGHT_CLICK" -> 3
            "MIDDLE_CLICK" -> 2
            else -> 1
        }
        broadcastPointerEvent(opcode = if (pressed) 4 else 5, detail = detail)
    }

    fun sendKeyEvent(key: String, pressed: Boolean) {
        val keycode = mapKeyToX11Keycode(key)
        if (keycode <= 0) return
        val targetWin = if (inputFocusWindow != 0) inputFocusWindow else rootWindowId
        clients.forEach { client ->
            client.sendKeyEvent(
                opcode = if (pressed) 2 else 3,
                keycode = keycode,
                windowId = targetWin,
                x = pointerX,
                y = pointerY
            )
        }
    }

    private fun broadcastPointerEvent(opcode: Int, detail: Int) {
        val targetWin = windows.values.lastOrNull { it.mapped && it.id != rootWindowId }?.id ?: rootWindowId
        clients.forEach { client ->
            client.sendPointerEvent(opcode, detail, targetWin, pointerX, pointerY)
        }
    }

    private fun renderFramebufferToSurface() {
        if (!running.get()) return
        val holder = surfaceHolder ?: return
        val surface = holder.surface ?: return
        if (!surface.isValid) return
        var canvas: Canvas? = null
        try {
            canvas = holder.lockCanvas()
            if (canvas != null) {
                synchronized(fbLock) {
                    if (!framebuffer.isRecycled) {
                        val dst = Rect(0, 0, canvas.width, canvas.height)
                        canvas.drawBitmap(framebuffer, null, dst, null)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            if (canvas != null) {
                runCatching { holder.unlockCanvasAndPost(canvas) }
            }
        }
    }

    fun getWindowSize(drawableId: Int): Pair<Int, Int>? {
        val win = windows[drawableId] ?: return null
        return if (win.width > 0 && win.height > 0) win.width to win.height else null
    }

    fun presentVirglFrame(drawableId: Int, rgba: java.nio.ByteBuffer, w: Int, h: Int) {
        if (!running.get() || w <= 0 || h <= 0) return
        val needed = w * h * 4
        if (rgba.remaining() < needed) return
        val win = windows[drawableId]
        val (wx, wy) = resolveWindowOrigin(win)
        val pixels = IntArray(w * h)
        // OpenGL origin is bottom-left; Android Canvas/Bitmap origin is top-left.
        val dup = rgba.duplicate()
        for (y in 0 until h) {
            val srcRow = (h - 1 - y) * w * 4
            val dstRow = y * w
            for (x in 0 until w) {
                val p = srcRow + x * 4
                val r = dup.get(p).toInt() and 0xFF
                val g = dup.get(p + 1).toInt() and 0xFF
                val b = dup.get(p + 2).toInt() and 0xFF
                pixels[dstRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        synchronized(fbLock) {
            if (framebuffer.isRecycled) return
            @Suppress("DEPRECATION")
            fbCanvas.drawBitmap(pixels, 0, w, wx.toFloat(), wy.toFloat(), w, h, true, null)
        }
        notifyFrameRendered(immediate = true)
    }

    private fun resolveWindowOrigin(win: XWindow?): Pair<Int, Int> {
        var ox = 0
        var oy = 0
        var cur = win
        var depth = 0
        while (cur != null && cur.id != rootWindowId && depth < 16) {
            ox += cur.x
            oy += cur.y
            cur = windows[cur.parentId]
            depth++
        }
        return ox to oy
    }

    private fun notifyFrameRendered(immediate: Boolean = false) {
        if (firstFrameFired.compareAndSet(false, true)) {
            onFirstFrame()
            renderFramebufferToSurface()
            return
        }
        if (immediate) {
            frameDirty.set(false)
            renderFramebufferToSurface()
        } else {
            frameDirty.set(true)
        }
    }

    private inner class ClientSession(private val socket: Socket) {
        private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        private val output: OutputStream = socket.getOutputStream()
        private val writeLock = Any()
        private val resourceIdBase = (nextClientSlot.getAndIncrement() and 0x1F) shl 21
        private var seq = 0
        private var traceAfterCreate = false

        fun close() {
            runCatching { socket.close() }
        }

        fun run() {
            try {
                // X11 Connection Setup
                val byteOrder = input.readByte().toInt() and 0xFF
                if (byteOrder != 'l'.code && byteOrder != 'B'.code) {
                    close()
                    return
                }
                val order = if (byteOrder == 'l'.code) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
                val setupRest = ByteArray(11)
                input.readFully(setupRest)
                val sb = ByteBuffer.wrap(setupRest).order(order)
                sb.get() // unused
                sb.short // major
                sb.short // minor
                val authNameLen = sb.short.toInt() and 0xFFFF
                val authDataLen = sb.short.toInt() and 0xFFFF
                sb.short // unused
                val padName = (4 - (authNameLen % 4)) % 4
                val padData = (4 - (authDataLen % 4)) % 4
                if (authNameLen + padName > 0) input.readFully(ByteArray(authNameLen + padName))
                if (authDataLen + padData > 0) input.readFully(ByteArray(authDataLen + padData))

                sendConnectionSetupSuccess(order)
                onLog("Cliente X11 conectado (${socket.inetAddress.hostAddress}).")

                while (running.get() && !socket.isClosed) {
                    val header = ByteArray(4)
                    input.readFully(header)
                    val opcode = header[0].toInt() and 0xFF
                    val dataByte = header[1].toInt() and 0xFF
                    val lengthWords = ByteBuffer.wrap(header, 2, 2).order(order).short.toInt() and 0xFFFF
                    val bodyLen = if (lengthWords == 0) {
                        // Extensión BIG-REQUESTS: los siguientes 4 bytes son la longitud real en palabras de 32 bits
                        val extLenBytes = ByteArray(4)
                        input.readFully(extLenBytes)
                        val bigLengthWords = ByteBuffer.wrap(extLenBytes).order(order).int
                        (bigLengthWords - 2).coerceAtLeast(0) * 4
                    } else {
                        (lengthWords - 1).coerceAtLeast(0) * 4
                    }
                    val body = ByteArray(bodyLen)
                    if (bodyLen > 0) input.readFully(body)
                    seq++
                    totalRequests.incrementAndGet()
                    recentOpcodes.addLast("$opcode")
                    while (recentOpcodes.size > 16) recentOpcodes.pollFirst()
                    handleRequest(opcode, dataByte, body, order)
                }
            } catch (e: Exception) {
                if (running.get() && e !is java.io.EOFException && e !is java.net.SocketException) {
                    onLog("X11 error en sesión cliente: ${e.javaClass.simpleName}: ${e.message}")
                }
            } finally {
                clients.remove(this)
                close()
            }
        }

        private fun sendConnectionSetupSuccess(order: ByteOrder) {
            val vendor = "UniPlayer+".toByteArray(Charsets.UTF_8)
            val vendorPad = (4 - (vendor.size % 4)) % 4
            // 1 format (32bpp), 1 screen, 1 depth (24), 1 visual
            val extraWords = 8 + (vendor.size + vendorPad) / 4 + 2 + 10 + 2 + 6
            val buf = ByteBuffer.allocate(8 + extraWords * 4).order(order)
            buf.put(1) // Success
            buf.put(0)
            buf.putShort(11) // major
            buf.putShort(0) // minor
            buf.putShort(extraWords.toShort())

            // Additional data (32 bytes)
            buf.putInt(1) // release
            buf.putInt(resourceIdBase) // resource-id-base único por cliente
            buf.putInt(0x001FFFFF) // resource-id-mask
            buf.putInt(256) // motion buffer size
            buf.putShort(vendor.size.toShort())
            buf.putShort(65535.toShort()) // max request len
            buf.put(1) // screens
            buf.put(1) // pixmap formats
            buf.put(0) // image byte order LSBFirst
            buf.put(0) // bitmap bit order LeastSignificant
            buf.put(32) // scanline unit
            buf.put(32) // scanline pad
            buf.put(8) // min keycode
            buf.put(255.toByte()) // max keycode
            buf.putInt(0) // unused

            buf.put(vendor)
            repeat(vendorPad) { buf.put(0) }

            // Pixmap format (8 bytes)
            buf.put(24) // depth
            buf.put(32) // bpp
            buf.put(32) // scanline pad
            buf.put(ByteArray(5))

            // Screen (40 bytes)
            buf.putInt(rootWindowId)
            buf.putInt(defaultColormapId)
            buf.putInt(Color.WHITE)
            buf.putInt(Color.BLACK)
            buf.putInt(0) // current input masks
            buf.putShort(screenWidth.toShort())
            buf.putShort(screenHeight.toShort())
            buf.putShort((screenWidth / 4).toShort()) // mm
            buf.putShort((screenHeight / 4).toShort()) // mm
            buf.putShort(1) // min maps
            buf.putShort(1) // max maps
            buf.putInt(defaultVisualId)
            buf.put(0) // backing stores
            buf.put(0) // save unders
            buf.put(24) // root depth
            buf.put(1) // allowed depths count

            // Depth (8 bytes)
            buf.put(24)
            buf.put(0)
            buf.putShort(1) // visuals
            buf.putInt(0)

            // VisualType (24 bytes)
            buf.putInt(defaultVisualId)
            buf.put(4) // TrueColor
            buf.put(8) // bits per rgb
            buf.putShort(256) // colormap entries
            buf.putInt(0x00FF0000)
            buf.putInt(0x0000FF00)
            buf.putInt(0x000000FF)
            buf.putInt(0)

            sendBytes(buf.array())
        }

        private fun handleRequest(opcode: Int, dataByte: Int, body: ByteArray, order: ByteOrder) {
            val bb = ByteBuffer.wrap(body).order(order)
            when (opcode) {
                1 -> { // CreateWindow
                    val wid = bb.int
                    val parent = bb.int
                    val x = bb.short.toInt()
                    val y = bb.short.toInt()
                    val w = bb.short.toInt() and 0xFFFF
                    val h = bb.short.toInt() and 0xFFFF
                    var eventMask = 0
                    var overrideRedirect = false
                    if (bb.remaining() >= 12) {
                        bb.short // border-width
                        bb.short // class
                        bb.int   // visual
                        val valueMask = bb.int
                        val parsed = parseWindowAttrValueList(valueMask, bb)
                        eventMask = parsed.first
                        overrideRedirect = parsed.second == true
                    }
                    windows[wid] = XWindow(
                        wid, parent, x, y,
                        w.coerceAtLeast(1), h.coerceAtLeast(1),
                        overrideRedirect = overrideRedirect,
                        eventMask = eventMask
                    )
                    if (w >= 64 && h >= 64) {
                        traceAfterCreate = true
                        onLog("X11 CreateWindow wid=0x${wid.toString(16)} ${w}x${h}")
                    }
                }
                2 -> { // ChangeWindowAttributes
                    val wid = bb.int
                    val valueMask = bb.int
                    val parsed = parseWindowAttrValueList(valueMask, bb)
                    if ((valueMask and 0x0800) != 0) {
                        windows[wid]?.eventMask = parsed.first
                    }
                    if (parsed.second != null) {
                        windows[wid]?.overrideRedirect = parsed.second == true
                    }
                }
                3 -> { // GetWindowAttributes
                    val wid = bb.int
                    val win = windows[wid]
                    val reply = ByteBuffer.allocate(44).order(order)
                    reply.put(1).put(0) // backing-store = NotUseful
                    reply.putShort(seq.toShort())
                    reply.putInt(3) // extra words (12 bytes -> total 44)
                    reply.putInt(defaultVisualId) // 8..11 visual
                    reply.putShort(1) // 12..13 InputOutput
                    reply.put(0).put(0) // 14..15 bit-gravity, win-gravity
                    reply.putInt(0) // 16..19 backing-planes
                    reply.putInt(0) // 20..23 backing-pixel
                    reply.put(0) // 24 save-under
                    reply.put(1) // 25 map-is-installed
                    reply.put(if (win?.mapped == true) 2 else 0) // 26 map-state (0=Unmapped, 2=Viewable)
                    reply.put(if (win?.overrideRedirect == true) 1 else 0) // 27 override-redirect
                    reply.putInt(defaultColormapId) // 28..31 colormap
                    reply.putInt(win?.eventMask ?: 0) // 32..35 all-event-masks
                    reply.putInt(win?.eventMask ?: 0) // 36..39 your-event-mask
                    reply.putShort(0).putShort(0) // 40..43 do-not-propagate-mask + pad
                    sendBytes(reply.array())
                }
                7 -> { // ReparentWindow
                    val wid = bb.int
                    val parent = bb.int
                    val x = bb.short.toInt()
                    val y = bb.short.toInt()
                    val win = windows[wid]
                    if (win != null) {
                        win.parentId = parent
                        win.x = x
                        win.y = y
                        notifyWindowOwnerAndSelf(wid) { it.sendReparentNotifyEvent(wid, parent, x, y) }
                    }
                }
                8 -> { // MapWindow
                    val wid = bb.int
                    val win = windows[wid]
                    win?.mapped = true
                    if (win != null && win.width >= 64 && win.height >= 64) {
                        inputFocusWindow = wid
                    }
                    onLog("X11 MapWindow wid=0x${wid.toString(16)} (${win?.width ?: 0}x${win?.height ?: 0})")
                    notifyWindowOwnerAndSelf(wid) { c ->
                        c.sendMapNotifyEvent(wid)
                        if (win != null) {
                            c.sendConfigureNotifyEvent(win)
                        }
                        c.sendExposeEvent(wid, win?.width ?: screenWidth, win?.height ?: screenHeight)
                        if (win != null && win.width >= 64 && win.height >= 64) {
                            c.sendFocusEvent(opcode = 9, wid = wid)
                        }
                    }
                }
                10 -> { // UnmapWindow
                    val wid = bb.int
                    windows[wid]?.mapped = false
                    notifyWindowOwnerAndSelf(wid) { it.sendUnmapNotifyEvent(wid) }
                }
                12 -> { // ConfigureWindow
                    val wid = bb.int
                    val mask = bb.short.toInt() and 0xFFFF
                    bb.short
                    val win = windows[wid] ?: return
                    val oldW = win.width
                    val oldH = win.height
                    if ((mask and 0x01) != 0 && bb.remaining() >= 4) win.x = bb.int
                    if ((mask and 0x02) != 0 && bb.remaining() >= 4) win.y = bb.int
                    if ((mask and 0x04) != 0 && bb.remaining() >= 4) win.width = bb.int.coerceAtLeast(1)
                    if ((mask and 0x08) != 0 && bb.remaining() >= 4) win.height = bb.int.coerceAtLeast(1)
                    if ((win.width != oldW || win.height != oldH) && win.width >= 64 && win.height >= 64) {
                        onLog("X11 ConfigureWindow wid=0x${wid.toString(16)} ${win.width}x${win.height} @(${win.x},${win.y})")
                    }
                    notifyWindowOwnerAndSelf(wid) { it.sendConfigureNotifyEvent(win) }
                }
                14 -> { // GetGeometry
                    val drawable = bb.int
                    val win = windows[drawable]
                    val pix = pixmaps[drawable]
                    val w = win?.width ?: pix?.width ?: screenWidth
                    val h = win?.height ?: pix?.height ?: screenHeight
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(24) // depth
                    reply.putShort(seq.toShort())
                    reply.putInt(0)
                    reply.putInt(rootWindowId)
                    reply.putShort((win?.x ?: 0).toShort())
                    reply.putShort((win?.y ?: 0).toShort())
                    reply.putShort(w.toShort())
                    reply.putShort(h.toShort())
                    reply.putShort(0) // border
                    reply.putShort(0)
                    sendBytes(reply.array())
                }
                15 -> { // QueryTree
                    val wid = bb.int
                    val children = windows.values.filter { it.parentId == wid }.map { it.id }
                    val reply = ByteBuffer.allocate(32 + children.size * 4).order(order)
                    reply.put(1).put(0)
                    reply.putShort(seq.toShort())
                    reply.putInt(children.size)
                    reply.putInt(rootWindowId)
                    reply.putInt(windows[wid]?.parentId ?: 0)
                    reply.putShort(children.size.toShort())
                    reply.put(ByteArray(14))
                    children.forEach { reply.putInt(it) }
                    sendBytes(reply.array())
                }
                16 -> { // InternAtom
                    val nameLen = bb.short.toInt() and 0xFFFF
                    bb.short
                    val nameBytes = ByteArray(nameLen)
                    if (nameLen > 0) bb.get(nameBytes)
                    val name = String(nameBytes, Charsets.UTF_8)
                    val atomId = if (dataByte != 0) {
                        atoms[name] ?: 0
                    } else {
                        atoms.getOrPut(name) {
                            val id = nextAtomId.incrementAndGet()
                            atomNames[id] = name
                            id
                        }
                    }
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0).putInt(atomId)
                    reply.put(ByteArray(20))
                    sendBytes(reply.array())
                }
                17 -> { // GetAtomName
                    val atomId = bb.int
                    val name = (atomNames[atomId] ?: "").toByteArray(Charsets.UTF_8)
                    val pad = (4 - (name.size % 4)) % 4
                    val reply = ByteBuffer.allocate(32 + name.size + pad).order(order)
                    reply.put(1).put(0).putShort(seq.toShort())
                    reply.putInt((name.size + pad) / 4)
                    reply.putShort(name.size.toShort())
                    reply.put(ByteArray(22))
                    reply.put(name)
                    repeat(pad) { reply.put(0) }
                    sendBytes(reply.array())
                }
                18 -> { // ChangeProperty
                    val wid = bb.int
                    val prop = bb.int
                    val type = bb.int
                    val format = bb.get().toInt() and 0xFF
                    bb.get(); bb.short
                    val numUnits = bb.int
                    val byteCount = numUnits * (format / 8).coerceAtLeast(1)
                    val data = ByteArray(byteCount.coerceAtMost(bb.remaining()))
                    bb.get(data)
                    val win = windows[wid]
                    win?.properties?.put(prop, XProperty(type, format, data))
                    val propName = atomNames[prop]
                    if ((prop == 39 || propName == "_NET_WM_NAME") && data.isNotEmpty()) {
                        val title = String(data, Charsets.UTF_8).trim('\u0000', ' ')
                        if (title.isNotBlank()) {
                            onLog("X11 título ventana wid=0x${wid.toString(16)}: \"$title\"")
                        }
                    }
                    if (win != null && (win.eventMask and 0x00400000) != 0) {
                        sendPropertyNotifyEvent(wid, prop, state = 0)
                    }
                }
                19 -> { // DeleteProperty
                    val wid = bb.int
                    val prop = bb.int
                    val win = windows[wid]
                    win?.properties?.remove(prop)
                    if (win != null && (win.eventMask and 0x00400000) != 0) {
                        sendPropertyNotifyEvent(wid, prop, state = 1)
                    }
                }
                20 -> { // GetProperty
                    val wid = bb.int
                    val prop = bb.int
                    bb.int; bb.int; bb.int
                    val p = windows[wid]?.properties?.get(prop)
                    val data = p?.data ?: ByteArray(0)
                    val pad = (4 - (data.size % 4)) % 4
                    val reply = ByteBuffer.allocate(32 + data.size + pad).order(order)
                    reply.put(1).put((p?.format ?: 0).toByte())
                    reply.putShort(seq.toShort())
                    reply.putInt((data.size + pad) / 4)
                    reply.putInt(p?.type ?: 0)
                    reply.putInt(0)
                    val unitCount = if ((p?.format ?: 8) >= 8) data.size / ((p?.format ?: 8) / 8) else 0
                    reply.putInt(unitCount)
                    reply.put(ByteArray(12))
                    reply.put(data)
                    repeat(pad) { reply.put(0) }
                    sendBytes(reply.array())
                }
                21 -> { // ListProperties
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0).putShort(0)
                    reply.put(ByteArray(22))
                    sendBytes(reply.array())
                }
                23 -> { // GetSelectionOwner
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0).putInt(0)
                    reply.put(ByteArray(20))
                    sendBytes(reply.array())
                }
                26, 31 -> { // GrabPointer / GrabKeyboard
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                39 -> { // GetMotionEvents
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putInt(0) // nEvents = 0
                    reply.put(ByteArray(20))
                    sendBytes(reply.array())
                }
                40 -> { // TranslateCoordinates
                    val srcWid = bb.int
                    val dstWid = bb.int
                    val sx = bb.short.toInt()
                    val sy = bb.short.toInt()
                    val srcWin = windows[srcWid]
                    val dstWin = windows[dstWid]
                    val dx = (srcWin?.x ?: 0) + sx - (dstWin?.x ?: 0)
                    val dy = (srcWin?.y ?: 0) + sy - (dstWin?.y ?: 0)
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(1).putShort(seq.toShort()).putInt(0)
                    reply.putInt(0)
                    reply.putShort(dx.toShort()).putShort(dy.toShort())
                    reply.put(ByteArray(16))
                    sendBytes(reply.array())
                }
                44 -> { // QueryKeymap
                    val reply = ByteBuffer.allocate(40).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(2)
                    reply.put(ByteArray(32))
                    sendBytes(reply.array())
                }
                47 -> { // QueryFont
                    val reply = ByteBuffer.allocate(60).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(7)
                    reply.put(ByteArray(52))
                    sendBytes(reply.array())
                }
                48 -> { // QueryTextExtents
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                49 -> { // ListFonts
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putShort(0) // nFonts = 0
                    reply.put(ByteArray(22))
                    sendBytes(reply.array())
                }
                50 -> { // ListFontsWithInfo
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                52 -> { // GetFontPath
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putShort(0)
                    reply.put(ByteArray(22))
                    sendBytes(reply.array())
                }
                38 -> { // QueryPointer
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(1) // same-screen = true
                    reply.putShort(seq.toShort()).putInt(0)
                    reply.putInt(rootWindowId)
                    reply.putInt(inputFocusWindow)
                    reply.putShort(pointerX.toShort())
                    reply.putShort(pointerY.toShort())
                    reply.putShort(pointerX.toShort())
                    reply.putShort(pointerY.toShort())
                    reply.putShort(0) // mask
                    reply.putShort(0)
                    sendBytes(reply.array())
                }
                42 -> { // SetInputFocus
                    val wid = bb.int
                    if (wid != 0 && wid != 1) {
                        inputFocusWindow = wid
                        if (wid != rootWindowId) {
                            notifyWindowOwnerAndSelf(wid) { it.sendFocusEvent(opcode = 9, wid = wid) }
                        }
                    }
                }
                43 -> { // GetInputFocus
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(1).putShort(seq.toShort()).putInt(0)
                    // Devolver rootWindowId evita que X11DRV_ClipCursor entre en bucle de
                    // WM_WINE_CLIPCURSOR (0x80001ff0) + GetInputFocus cuando winContext coincide.
                    reply.putInt(rootWindowId)
                    reply.put(ByteArray(20))
                    sendBytes(reply.array())
                }
                53 -> { // CreatePixmap
                    val pid = bb.int
                    bb.int
                    val w = (bb.short.toInt() and 0xFFFF).coerceAtLeast(1)
                    val h = (bb.short.toInt() and 0xFFFF).coerceAtLeast(1)
                    pixmaps[pid] = Bitmap.createBitmap(w.coerceAtMost(2048), h.coerceAtMost(2048), Bitmap.Config.ARGB_8888)
                }
                54 -> { // FreePixmap
                    pixmaps.remove(bb.int)
                }
                55 -> { // CreateGC
                    val gcId = bb.int
                    bb.int // drawable
                    val gc = XGc()
                    if (bb.remaining() >= 4) {
                        applyGcValueList(gc, bb.int, bb)
                    }
                    gcs[gcId] = gc
                }
                56 -> { // ChangeGC
                    val gcId = bb.int
                    val gc = gcs.getOrPut(gcId) { XGc() }
                    if (bb.remaining() >= 4) {
                        applyGcValueList(gc, bb.int, bb)
                    }
                }
                60 -> { // FreeGC
                    gcs.remove(bb.int)
                }
                61 -> { // ClearArea
                    val wid = bb.int
                    val x = bb.short.toInt()
                    val y = bb.short.toInt()
                    val w = bb.short.toInt() and 0xFFFF
                    val h = bb.short.toInt() and 0xFFFF
                    val win = windows[wid]
                    val (wx, wy) = resolveWindowOrigin(win)
                    val rw = if (w == 0) (win?.width ?: screenWidth) - x else w
                    val rh = if (h == 0) (win?.height ?: screenHeight) - y else h
                    if (rw > 0 && rh > 0) {
                        val paint = Paint().apply { color = Color.BLACK }
                        synchronized(fbLock) {
                            fbCanvas.drawRect(
                                (wx + x).toFloat(),
                                (wy + y).toFloat(),
                                (wx + x + rw).toFloat(),
                                (wy + y + rh).toFloat(),
                                paint
                            )
                        }
                        notifyFrameRendered()
                    }
                }
                62 -> { // CopyArea
                    val srcDrawable = bb.int
                    val dstDrawable = bb.int
                    bb.int // gc
                    val srcX = bb.short.toInt()
                    val srcY = bb.short.toInt()
                    val dstX = bb.short.toInt()
                    val dstY = bb.short.toInt()
                    val w = bb.short.toInt() and 0xFFFF
                    val h = bb.short.toInt() and 0xFFFF
                    val srcBmp = pixmaps[srcDrawable]
                    val dstBmp = pixmaps[dstDrawable]
                    if (srcBmp != null && w > 0 && h > 0) {
                        val srcRect = Rect(srcX, srcY, srcX + w, srcY + h)
                        if (dstBmp != null) {
                            val dstRect = Rect(dstX, dstY, dstX + w, dstY + h)
                            Canvas(dstBmp).drawBitmap(srcBmp, srcRect, dstRect, null)
                        } else {
                            val (wx, wy) = resolveWindowOrigin(windows[dstDrawable])
                            val ox = wx + dstX
                            val oy = wy + dstY
                            val dstRect = Rect(ox, oy, ox + w, oy + h)
                            synchronized(fbLock) {
                                fbCanvas.drawBitmap(srcBmp, srcRect, dstRect, null)
                            }
                            notifyFrameRendered()
                        }
                    }
                }
                70 -> { // PolyFillRectangle
                    val drawable = bb.int
                    val gcId = bb.int
                    val gc = gcs[gcId]
                    val paint = Paint().apply { color = gc?.foreground ?: Color.BLACK }
                    val (ox, oy) = resolveWindowOrigin(windows[drawable])
                    synchronized(fbLock) {
                        while (bb.remaining() >= 8) {
                            val rx = bb.short.toInt() + ox
                            val ry = bb.short.toInt() + oy
                            val rw = bb.short.toInt() and 0xFFFF
                            val rh = bb.short.toInt() and 0xFFFF
                            fbCanvas.drawRect(rx.toFloat(), ry.toFloat(), (rx + rw).toFloat(), (ry + rh).toFloat(), paint)
                        }
                    }
                    notifyFrameRendered()
                }
                72 -> { // PutImage
                    putImageCount.incrementAndGet()
                    val drawable = bb.int
                    bb.int // gc
                    val w = bb.short.toInt() and 0xFFFF
                    val h = bb.short.toInt() and 0xFFFF
                    val dstX = bb.short.toInt()
                    val dstY = bb.short.toInt()
                    val leftPad = bb.get().toInt() and 0xFF
                    val depth = bb.get().toInt() and 0xFF
                    bb.short
                    val needed = w * h * 4
                    if (dataByte == 2 && (depth == 24 || depth == 32) && w > 0 && h > 0 && bb.remaining() >= needed) {
                        val baseOffset = bb.position()
                        val pixels = IntArray(w * h)
                        var idx = baseOffset
                        for (i in pixels.indices) {
                            val b = body[idx].toInt() and 0xFF
                            val g = body[idx + 1].toInt() and 0xFF
                            val r = body[idx + 2].toInt() and 0xFF
                            idx += 4
                            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                        val targetBmp = pixmaps[drawable]
                        if (targetBmp != null) {
                            val c = Canvas(targetBmp)
                            c.drawBitmap(pixels, 0, w, dstX.toFloat(), dstY.toFloat(), w, h, true, null)
                        } else {
                            val win = windows[drawable]
                            val (wx, wy) = resolveWindowOrigin(win)
                            val ox = wx + dstX
                            val oy = wy + dstY
                            synchronized(fbLock) {
                                fbCanvas.drawBitmap(pixels, 0, w, ox.toFloat(), oy.toFloat(), w, h, true, null)
                            }
                            if (firstPutImageLogged.compareAndSet(false, true)) {
                                onLog("X11 primer PutImage recibido (${w}x${h} en $ox,$oy) -> mostrando video.")
                            }
                            if ((w >= 64 && h >= 64) || (w >= 256 && h >= 16)) {
                                notifyFrameRendered()
                            } else {
                                frameDirty.set(true)
                            }
                        }
                    } else if (firstPutImageLogged.compareAndSet(false, true)) {
                        onLog("WARN X11 PutImage omitido (${w}x${h} fmt=$dataByte depth=$depth pad=$leftPad bytes=${bb.remaining()} < $needed drawable=0x${drawable.toString(16)})")
                    }
                }
                73 -> { // GetImage
                    val drawable = bb.int
                    val x = bb.short.toInt()
                    val y = bb.short.toInt()
                    val w = (bb.short.toInt() and 0xFFFF).coerceIn(1, screenWidth)
                    val h = (bb.short.toInt() and 0xFFFF).coerceIn(1, screenHeight)
                    bb.int // plane-mask
                    val byteCount = w * h * 4
                    val reply = ByteBuffer.allocate(32 + byteCount).order(order)
                    reply.put(1).put(24) // depth = 24
                    reply.putShort(seq.toShort())
                    reply.putInt(byteCount / 4)
                    reply.putInt(defaultVisualId)
                    reply.put(ByteArray(20))
                    val pixels = IntArray(w * h)
                    val srcBmp = pixmaps[drawable]
                    if (srcBmp != null) {
                        val cw = w.coerceAtMost((srcBmp.width - x).coerceAtLeast(0))
                        val ch = h.coerceAtMost((srcBmp.height - y).coerceAtLeast(0))
                        if (cw > 0 && ch > 0 && x >= 0 && y >= 0) {
                            runCatching { srcBmp.getPixels(pixels, 0, w, x, y, cw, ch) }
                        }
                    } else {
                        val (wx, wy) = resolveWindowOrigin(windows[drawable])
                        val sx = (wx + x).coerceAtLeast(0)
                        val sy = (wy + y).coerceAtLeast(0)
                        val cw = w.coerceAtMost((screenWidth - sx).coerceAtLeast(0))
                        val ch = h.coerceAtMost((screenHeight - sy).coerceAtLeast(0))
                        if (cw > 0 && ch > 0) {
                            synchronized(fbLock) {
                                runCatching { framebuffer.getPixels(pixels, 0, w, sx, sy, cw, ch) }
                            }
                        }
                    }
                    for (px in pixels) {
                        reply.put((px and 0xFF).toByte())
                        reply.put(((px shr 8) and 0xFF).toByte())
                        reply.put(((px shr 16) and 0xFF).toByte())
                        reply.put(0)
                    }
                    sendBytes(reply.array())
                }
                83 -> { // ListInstalledColormaps
                    val reply = ByteBuffer.allocate(36).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(1)
                    reply.putShort(1) // n = 1
                    reply.put(ByteArray(22))
                    reply.putInt(defaultColormapId)
                    sendBytes(reply.array())
                }
                84 -> { // AllocColor
                    bb.int // cmap
                    val r = bb.short.toInt() and 0xFFFF
                    val g = bb.short.toInt() and 0xFFFF
                    val b = bb.short.toInt() and 0xFFFF
                    val pixel = ((r shr 8) shl 16) or ((g shr 8) shl 8) or (b shr 8)
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putShort(r.toShort()).putShort(g.toShort()).putShort(b.toShort()).putShort(0)
                    reply.putInt(pixel)
                    reply.put(ByteArray(12))
                    sendBytes(reply.array())
                }
                85 -> { // AllocNamedColor
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putInt(0x00FFFFFF)
                    reply.putShort(-1).putShort(-1).putShort(-1)
                    reply.putShort(-1).putShort(-1).putShort(-1)
                    reply.put(ByteArray(8))
                    sendBytes(reply.array())
                }
                86, 87 -> { // AllocColorCells / AllocColorPlanes
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                91 -> { // QueryColors
                    bb.int // cmap
                    val count = (bb.remaining() / 4).coerceAtLeast(0)
                    val reply = ByteBuffer.allocate(32 + count * 8).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(count * 2)
                    reply.putShort(count.toShort())
                    reply.put(ByteArray(22))
                    repeat(count) {
                        reply.putShort(0).putShort(0).putShort(0).putShort(0)
                    }
                    sendBytes(reply.array())
                }
                92 -> { // LookupColor
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putShort(-1).putShort(-1).putShort(-1)
                    reply.putShort(-1).putShort(-1).putShort(-1)
                    reply.put(ByteArray(12))
                    sendBytes(reply.array())
                }
                97 -> { // QueryBestSize
                    bb.int // drawable
                    val w = if (bb.remaining() >= 2) bb.short else 32
                    val h = if (bb.remaining() >= 2) bb.short else 32
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putShort(w).putShort(h)
                    reply.put(ByteArray(20))
                    sendBytes(reply.array())
                }
                98 -> { // QueryExtension
                    val nameLen = if (bb.remaining() >= 2) bb.short.toInt() and 0xFFFF else 0
                    if (bb.remaining() >= 2) bb.short
                    val nameBytes = ByteArray(nameLen.coerceAtMost(bb.remaining()))
                    if (nameBytes.isNotEmpty()) bb.get(nameBytes)
                    val extName = String(nameBytes, Charsets.UTF_8)
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    if (extName == "BIG-REQUESTS") {
                        reply.put(1) // present = true
                        reply.put(128.toByte()) // major-opcode
                        reply.put(0) // first-event
                        reply.put(0) // first-error
                        reply.put(ByteArray(20))
                    } else {
                        reply.put(0) // present = false (fuerza XPutImage sin DRI3/SHM)
                        reply.put(ByteArray(23))
                    }
                    sendBytes(reply.array())
                }
                99 -> { // ListExtensions
                    val extName = "BIG-REQUESTS".toByteArray(Charsets.UTF_8)
                    val payloadLen = 1 + extName.size
                    val pad = (4 - (payloadLen % 4)) % 4
                    val reply = ByteBuffer.allocate(32 + payloadLen + pad).order(order)
                    reply.put(1).put(1) // n = 1 extensión
                    reply.putShort(seq.toShort())
                    reply.putInt((payloadLen + pad) / 4)
                    reply.put(ByteArray(24))
                    reply.put(extName.size.toByte())
                    reply.put(extName)
                    repeat(pad) { reply.put(0) }
                    sendBytes(reply.array())
                }
                101 -> { // GetKeyboardMapping
                    if (bb.remaining() >= 1) bb.get() // first-keycode
                    val count = if (bb.remaining() >= 1) (bb.get().toInt() and 0xFF).coerceAtLeast(1) else 1
                    val symsPerCode = 2
                    val reply = ByteBuffer.allocate(32 + count * symsPerCode * 4).order(order)
                    reply.put(1).put(symsPerCode.toByte()).putShort(seq.toShort())
                    reply.putInt(count * symsPerCode)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                103 -> { // GetKeyboardControl
                    val reply = ByteBuffer.allocate(52).order(order)
                    reply.put(1).put(1).putShort(seq.toShort()).putInt(5)
                    reply.put(ByteArray(44))
                    sendBytes(reply.array())
                }
                106 -> { // GetPointerControl
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putShort(1).putShort(1).putShort(1)
                    reply.put(ByteArray(18))
                    sendBytes(reply.array())
                }
                108 -> { // GetScreenSaver
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                116 -> { // SetPointerMapping
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                117 -> { // GetPointerMapping
                    val map = byteArrayOf(1, 2, 3)
                    val reply = ByteBuffer.allocate(36).order(order)
                    reply.put(1).put(map.size.toByte()).putShort(seq.toShort()).putInt(1)
                    reply.put(ByteArray(24))
                    reply.put(map).put(0)
                    sendBytes(reply.array())
                }
                118 -> { // SetModifierMapping
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.put(ByteArray(24))
                    sendBytes(reply.array())
                }
                119 -> { // GetModifierMapping
                    val reply = ByteBuffer.allocate(32 + 16).order(order)
                    reply.put(1).put(2).putShort(seq.toShort()).putInt(4)
                    reply.put(ByteArray(24))
                    reply.put(ByteArray(16))
                    sendBytes(reply.array())
                }
                128 -> { // BIG-REQUESTS: BigReqEnable
                    val reply = ByteBuffer.allocate(32).order(order)
                    reply.put(1).put(0).putShort(seq.toShort()).putInt(0)
                    reply.putInt(4194303) // max request length in 4-byte units (~16 MB)
                    reply.put(ByteArray(20))
                    sendBytes(reply.array())
                }
                else -> {
                    // Registrar solo opcodes no manejados (excluyendo los silenciosos comunes como ChangeWindowAttributes/Bell/etc.)
                    if (opcode !in setOf(4, 22, 27, 28, 33, 34, 41, 45, 46, 51, 57, 58, 59, 64, 65, 66, 67, 74, 75, 76, 78, 79, 80, 102, 104, 105, 107, 127)) {
                        onLog("X11 unhandled op=$opcode len=${body.size / 4 + 1}")
                    }
                }
            }
        }

        private fun parseWindowAttrValueList(valueMask: Int, bb: ByteBuffer): Pair<Int, Boolean?> {
            var mask = 0
            var overrideRedirect: Boolean? = null
            for (bit in 0 until 15) {
                val flag = 1 shl bit
                if ((valueMask and flag) != 0) {
                    if (bb.remaining() < 4) break
                    val value = bb.int
                    if (flag == 0x0200) { // CWOverrideRedirect
                        overrideRedirect = (value != 0)
                    } else if (flag == 0x0800) { // CWEventMask
                        mask = value
                    }
                }
            }
            return mask to overrideRedirect
        }

        private fun applyGcValueList(gc: XGc, valueMask: Int, bb: ByteBuffer) {
            for (bit in 0 until 23) {
                val flag = 1 shl bit
                if ((valueMask and flag) != 0) {
                    if (bb.remaining() < 4) break
                    val value = bb.int
                    if (flag == 0x04) { // GCForeground
                        gc.foreground = (0xFF shl 24) or (value and 0x00FFFFFF)
                    } else if (flag == 0x08) { // GCBackground
                        gc.background = (0xFF shl 24) or (value and 0x00FFFFFF)
                    }
                }
            }
        }

        private fun notifyWindowOwnerAndSelf(wid: Int, action: (ClientSession) -> Unit) {
            action(this)
            val ownerBase = wid and 0xFFE00000.toInt()
            if (ownerBase != 0 && ownerBase != resourceIdBase) {
                clients.firstOrNull { it.resourceIdBase == ownerBase }?.let { action(it) }
            }
        }

        private fun sendPropertyNotifyEvent(wid: Int, atom: Int, state: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(28) // PropertyNotify
            ev.put(0)
            ev.putShort(seq.toShort())
            ev.putInt(wid)
            ev.putInt(atom)
            ev.putInt((System.currentTimeMillis() and 0x7FFFFFFFL).toInt())
            ev.put(state.toByte()) // 0=NewValue, 1=Deleted
            ev.put(ByteArray(15))
            sendBytes(ev.array())
        }

        private fun sendReparentNotifyEvent(wid: Int, parent: Int, x: Int, y: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(21) // ReparentNotify
            ev.put(0)
            ev.putShort(seq.toShort())
            ev.putInt(wid) // event
            ev.putInt(wid) // window
            ev.putInt(parent) // parent
            ev.putShort(x.toShort())
            ev.putShort(y.toShort())
            ev.put(0) // override-redirect
            ev.put(ByteArray(11))
            sendBytes(ev.array())
        }

        private fun sendUnmapNotifyEvent(wid: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(18) // UnmapNotify
            ev.put(0)
            ev.putShort(seq.toShort())
            ev.putInt(wid) // event
            ev.putInt(wid) // window
            ev.put(0) // from-configure
            ev.put(ByteArray(19))
            sendBytes(ev.array())
        }

        private fun sendFocusEvent(opcode: Int, wid: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(opcode.toByte()) // 9=FocusIn, 10=FocusOut
            ev.put(0) // detail = NotifyAncestor
            ev.putShort(seq.toShort())
            ev.putInt(wid)
            ev.put(0) // mode = NotifyNormal
            ev.put(ByteArray(23))
            sendBytes(ev.array())
        }

        private fun sendMapNotifyEvent(wid: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(19) // MapNotify
            ev.put(0)
            ev.putShort(seq.toShort())
            ev.putInt(wid) // event
            ev.putInt(wid) // window
            ev.put(0) // override-redirect
            ev.put(ByteArray(19))
            sendBytes(ev.array())
        }

        private fun sendConfigureNotifyEvent(win: XWindow) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(22) // ConfigureNotify
            ev.put(0)
            ev.putShort(seq.toShort())
            ev.putInt(win.id) // event
            ev.putInt(win.id) // window
            ev.putInt(0) // above-sibling
            ev.putShort(win.x.toShort())
            ev.putShort(win.y.toShort())
            ev.putShort(win.width.toShort())
            ev.putShort(win.height.toShort())
            ev.putShort(0) // border-width
            ev.put(0) // override-redirect
            ev.put(ByteArray(5))
            sendBytes(ev.array())
        }

        private fun sendExposeEvent(wid: Int, w: Int, h: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(12) // Expose
            ev.put(0)
            ev.putShort(seq.toShort())
            ev.putInt(wid)
            ev.putShort(0).putShort(0)
            ev.putShort(w.toShort()).putShort(h.toShort())
            ev.putShort(0).putShort(0)
            ev.put(ByteArray(12))
            sendBytes(ev.array())
        }

        fun sendPointerEvent(opcode: Int, detail: Int, windowId: Int, x: Int, y: Int) {
            val ev = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            ev.put(opcode.toByte())
            ev.put(detail.toByte())
            ev.putShort(seq.toShort())
            ev.putInt((System.currentTimeMillis() and 0x7FFFFFFFL).toInt())
            ev.putInt(rootWindowId)
            ev.putInt(windowId)
            ev.putInt(0)
            ev.putShort(x.toShort()).putShort(y.toShort())
            ev.putShort(x.toShort()).putShort(y.toShort())
            ev.putShort(0)
            ev.put(1)
            ev.put(0)
            sendBytes(ev.array())
        }

        fun sendKeyEvent(opcode: Int, keycode: Int, windowId: Int, x: Int, y: Int) {
            sendPointerEvent(opcode, keycode, windowId, x, y)
        }

        private fun sendBytes(bytes: ByteArray) {
            synchronized(writeLock) {
                runCatching {
                    output.write(bytes)
                    output.flush()
                }
            }
        }
    }

    private fun registerPredefinedAtoms() {
        val names = listOf(
            "NONE", "PRIMARY", "SECONDARY", "ARC", "ATOM", "BITMAP", "CARDINAL",
            "COLORMAP", "CURSOR", "CUT_BUFFER0", "CUT_BUFFER1", "CUT_BUFFER2",
            "CUT_BUFFER3", "CUT_BUFFER4", "CUT_BUFFER5", "CUT_BUFFER6", "CUT_BUFFER7",
            "DRAWABLE", "FONT", "INTEGER", "PIXMAP", "POINT", "RECTANGLE",
            "RESOURCE_MANAGER", "RGB_COLOR_MAP", "RGB_BEST_MAP", "RGB_BLUE_MAP",
            "RGB_DEFAULT_MAP", "RGB_GRAY_MAP", "RGB_GREEN_MAP", "RGB_RED_MAP",
            "STRING", "VISUALID", "WINDOW", "WM_COMMAND", "WM_HINTS",
            "WM_CLIENT_MACHINE", "WM_ICON_NAME", "WM_ICON_SIZE", "WM_NAME",
            "WM_NORMAL_HINTS", "WM_SIZE_HINTS", "WM_ZOOM_HINTS", "MIN_SPACE",
            "NORM_SPACE", "MAX_SPACE", "END_SPACE", "SUPERSCRIPT_X", "SUPERSCRIPT_Y",
            "SUBSCRIPT_X", "SUBSCRIPT_Y", "UNDERLINE_POSITION", "UNDERLINE_THICKNESS",
            "STRIKEOUT_ASCENT", "STRIKEOUT_DESCENT", "ITALIC_ANGLE", "X_HEIGHT",
            "QUAD_WIDTH", "WEIGHT", "POINT_SIZE", "RESOLUTION", "COPYRIGHT",
            "NOTICE", "FONT_NAME", "FAMILY_NAME", "FULL_NAME", "CAP_HEIGHT",
            "WM_CLASS", "WM_TRANSIENT_FOR"
        )
        names.forEachIndexed { idx, name ->
            if (idx > 0) {
                atoms[name] = idx
                atomNames[idx] = name
            }
        }
    }

    private fun mapKeyToX11Keycode(key: String): Int = when (key.uppercase()) {
        "ESC" -> 9
        "ENTER" -> 36
        "CTRL" -> 37
        "SHIFT" -> 50
        "ALT" -> 64
        "SPACE" -> 65
        "BACKSPACE" -> 22
        "TAB" -> 23
        "UP" -> 111
        "DOWN" -> 116
        "LEFT" -> 113
        "RIGHT" -> 114
        "Z" -> 52
        "X" -> 53
        "C" -> 54
        "A" -> 38
        "S" -> 39
        "D" -> 40
        "W" -> 25
        else -> 0
    }
}
