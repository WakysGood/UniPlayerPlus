package com.hawkyss.uniplayerplus.runtime

import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.Surface
import android.view.SurfaceHolder
import com.termux.x11.CmdEntryPoint
import com.termux.x11.LorieView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Servidor X11 nativo en C (Termux:X11 / libXlorie.so) con soporte completo para
 * DRI3, MIT-SHM, Present, RANDR, XFIXES y XInput2.
 * Usado exclusivamente por RuntimeBackend.BIONIC_NATIVE para renderizar directamente
 * desde libvulkan_wrapper.so (Mali-G57 MC2 Vulkan 1.3) sin PRoot ni Vortek.
 */
class LorieX11Server(
    override val screenWidth: Int = 480,
    override val screenHeight: Int = 854,
    private val tmpDir: File,
    private val onLog: (String) -> Unit = {},
    private val onFirstFrame: () -> Unit = {}
) : X11InputSink {

    companion object {
        private val startLock = Any()
        @Volatile
        private var isServerStarted: Boolean = false
        private var sharedEntryPoint: CmdEntryPoint? = null
        private var sharedView: LorieView? = null
        private var sharedLorieCtx: Long = 0L
        // Hilo dedicado con su propio ALooper/Choreographer para NUNCA bloquear el UI MainLooper de Android.
        private val lorieThread = android.os.HandlerThread("LorieX11Thread").apply { start() }
        private val lorieHandler = Handler(lorieThread.looper)
    }

    private val running = AtomicBoolean(false)
    private val firstFrameFired = AtomicBoolean(false)
    private val inputEventsCount = AtomicLong(0)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var entryPoint: CmdEntryPoint? = null
    private var lorieViewStub: LorieView? = null
    private var lorieCtx: Long = 0L

    @Volatile
    private var attachedSurface: Surface? = null
    @Volatile
    private var attachedWidth: Int = 0
    @Volatile
    private var attachedHeight: Int = 0

    @Volatile
    override var pointerX: Int = screenWidth / 2
        private set

    @Volatile
    override var pointerY: Int = screenHeight / 2
        private set

    @Volatile
    private var pointerXF: Float = (screenWidth / 2).toFloat()

    @Volatile
    private var pointerYF: Float = (screenHeight / 2).toFloat()

    @Volatile
    override var preserveAspectRatio: Boolean = false

    val displayString: String = ":0"

    fun getDiagStatus(): String {
        val connected = runCatching { CmdEntryPoint.connected() }.getOrDefault(false)
        val viewConn = if (lorieCtx != 0L) runCatching { LorieView.connected(lorieCtx) }.getOrDefault(false) else false
        return "backend=libXlorie(${screenWidth}x${screenHeight}) serverConn=$connected viewConn=$viewConn ctx=0x${java.lang.Long.toHexString(lorieCtx)} inputs=${inputEventsCount.get()}"
    }

    fun start(): Boolean {
        synchronized(startLock) {
            if (isServerStarted && sharedEntryPoint != null) {
                entryPoint = sharedEntryPoint
                lorieViewStub = sharedView
                lorieCtx = sharedLorieCtx
                val applyReuse: () -> Unit = {
                    if (lorieCtx != 0L) {
                        runCatching {
                            val vw = if (attachedWidth > 0) attachedWidth else screenWidth
                            val vh = if (attachedHeight > 0) attachedHeight else screenHeight
                            LorieView.setViewport(lorieCtx, 0, 0, vw, vh, screenWidth, screenHeight, 0)
                            LorieView.sendWindowChange(lorieCtx, screenWidth, screenHeight, 60, "DISPLAY=:0")
                        }
                    }
                    attachedSurface?.let { surf ->
                        if (surf.isValid) {
                            android.util.Log.i("LorieX11Server", "reuse windowChanged ${attachedWidth}x${attachedHeight} -> fb ${screenWidth}x${screenHeight}")
                            runCatching { CmdEntryPoint.windowChanged(surf) }
                        }
                    }
                }
                if (Looper.myLooper() == lorieThread.looper) {
                    applyReuse()
                } else {
                    lorieHandler.post { applyReuse() }
                }
                running.set(true)
                onLog("Reutilizando servidor libXlorie activo en DISPLAY=$displayString (${screenWidth}x${screenHeight}).")
                mainHandler.postDelayed({ notifyFirstFrameIfReady() }, 400L)
                return true
            }
            if (running.get()) return true
            return try {
                // Preparar directorio de sockets X11 compartido con Proton/Wine Bionic
                val x11UnixDir = File(tmpDir, ".X11-unix")
                x11UnixDir.mkdirs()
                runCatching { File(x11UnixDir, "X0").delete() }
                runCatching { File(tmpDir, ".X0-lock").delete() }
                runCatching { Os.chmod(tmpDir.absolutePath, 511) }
                runCatching { Os.chmod(x11UnixDir.absolutePath, 511) }
                runCatching { Os.setenv("TMPDIR", tmpDir.absolutePath, true) }
                runCatching { Os.setenv("XDG_RUNTIME_DIR", tmpDir.absolutePath, true) }
                val xkbDir = File(tmpDir.parentFile, "usr/share/X11/xkb")
                if (xkbDir.isDirectory) {
                    runCatching { Os.setenv("XKB_CONFIG_ROOT", xkbDir.absolutePath, true) }
                    onLog("XKB_CONFIG_ROOT=${xkbDir.absolutePath}")
                }
                runCatching { Os.setenv("TERMUX_X11_DEBUG", "1", true) }

                System.loadLibrary("Xlorie")
                val ep = CmdEntryPoint()
                entryPoint = ep

                // DRI3, MIT-SHM y Present están habilitados por defecto en libXlorie.so.
                // No pasar "-screen 0 ..." porque Xlorie no reconoce esa bandera y aborta con false.
                val xlorieArgs = arrayOf(
                    ":0",
                    "-ac"
                )
                // libXlorie.so llama a AChoreographer y ALooper_addFd, ambos requieren MainLooper.
                val initBlock: () -> Boolean = {
                    if (!ep.start(xlorieArgs)) {
                        onLog("ERROR libXlorie: CmdEntryPoint.start() devolvió false.")
                        false
                    } else {
                        val view = LorieView()
                        lorieViewStub = view
                        val ctx = runCatching { view.nativeInit() }.getOrDefault(0L)
                        lorieCtx = ctx
                        if (ctx != 0L) {
                            val pfd = runCatching { ep.getXConnection() }.getOrNull()
                            if (pfd != null) {
                                val fd = pfd.detachFd()
                                runCatching { view.connect(ctx, fd) }
                            }
                            runCatching {
                                val vw = if (attachedWidth > 0) attachedWidth else screenWidth
                                val vh = if (attachedHeight > 0) attachedHeight else screenHeight
                                LorieView.setViewport(ctx, 0, 0, vw, vh, screenWidth, screenHeight, 0)
                                LorieView.sendWindowChange(ctx, screenWidth, screenHeight, 60, "DISPLAY=:0")
                            }
                        }
                        sharedEntryPoint = ep
                        sharedView = view
                        sharedLorieCtx = ctx
                        isServerStarted = true
                        true
                    }
                }
                val started = if (Looper.myLooper() == lorieThread.looper) {
                    initBlock()
                } else {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var result = false
                    var err: Throwable? = null
                    lorieHandler.post {
                        try {
                            result = initBlock()
                        } catch (t: Throwable) {
                            err = t
                        } finally {
                            latch.countDown()
                        }
                    }
                    latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    err?.let { throw it }
                    result
                }
                if (!started) {
                    return false
                }

                attachedSurface?.let { surf ->
                    if (surf.isValid) {
                        runCatching { CmdEntryPoint.windowChanged(surf) }
                    }
                }

                running.set(true)
                onLog("Servidor libXlorie (DRI3 + MIT-SHM + Present) iniciado en DISPLAY=$displayString (${screenWidth}x${screenHeight}).")
                // Confirmar primer frame en cuanto la superficie esté conectada (evita que GameLoadingScreen quede bloqueada)
                mainHandler.postDelayed({ notifyFirstFrameIfReady() }, 1200L)
                true
            } catch (e: Throwable) {
                onLog("ERROR libXlorie al iniciar: ${e.javaClass.simpleName}: ${e.message}")
                false
            }
        }
    }

    fun attachSurfaceHolder(holder: SurfaceHolder?, explicitWidth: Int = 0, explicitHeight: Int = 0) {
        val surface = holder?.surface
        attachedSurface = surface
        val frame = holder?.surfaceFrame
        val vw = when {
            explicitWidth > 0 -> explicitWidth
            frame != null && frame.width() > 0 -> frame.width()
            else -> screenWidth
        }
        val vh = when {
            explicitHeight > 0 -> explicitHeight
            frame != null && frame.height() > 0 -> frame.height()
            else -> screenHeight
        }
        attachedWidth = vw
        attachedHeight = vh
        if (!running.get()) return
        val applyBlock = {
            runCatching {
                if (surface != null && surface.isValid) {
                    android.util.Log.i("LorieX11Server", "re-attach windowChanged ${vw}x${vh} -> fb ${screenWidth}x${screenHeight}")
                    CmdEntryPoint.windowChanged(surface)
                    if (lorieCtx != 0L) {
                        LorieView.setViewport(lorieCtx, 0, 0, vw, vh, screenWidth, screenHeight, 0)
                        LorieView.sendWindowChange(lorieCtx, screenWidth, screenHeight, 60, "DISPLAY=:0")
                    }
                    mainHandler.postDelayed({ notifyFirstFrameIfReady() }, 400L)
                } else {
                    CmdEntryPoint.windowChanged(null)
                }
            }
        }
        if (Looper.myLooper() == lorieThread.looper) {
            applyBlock()
        } else {
            lorieHandler.post { applyBlock() }
        }
    }

    fun notifyFirstFrameIfReady() {
        if (firstFrameFired.compareAndSet(false, true)) {
            onFirstFrame()
        }
    }

    fun stop() {
        running.set(false)
        // NO llamamos CmdEntryPoint.windowChanged(null) aquí porque si se reinicia la sesión
        // (p.ej. /smoke?exe=winecfg) la misma Surface sigue viva y evitaría rendererSetWindow 0x0 0 0.
        // surfaceDestroyed ya se encarga de pasar null cuando la Surface realmente muere.
        entryPoint = null
        lorieViewStub = null
        lorieCtx = 0L
    }

    override fun setCursorVisible(visible: Boolean) {
        // libXlorie renderiza su propio cursor X11 nativo
    }

    override fun movePointerAbsolute(x: Int, y: Int) {
        val cx = x.coerceIn(0, screenWidth - 1)
        val cy = y.coerceIn(0, screenHeight - 1)
        pointerXF = cx.toFloat()
        pointerYF = cy.toFloat()
        pointerX = cx
        pointerY = cy
        if (lorieCtx != 0L) {
            inputEventsCount.incrementAndGet()
            runCatching { LorieView.sendMouseEvent(lorieCtx, cx.toFloat(), cy.toFloat(), 0, false, false) }
        }
    }

    override fun movePointerRelative(dx: Float, dy: Float) {
        pointerXF = (pointerXF + dx).coerceIn(0f, (screenWidth - 1).toFloat())
        pointerYF = (pointerYF + dy).coerceIn(0f, (screenHeight - 1).toFloat())
        pointerX = pointerXF.toInt()
        pointerY = pointerYF.toInt()
        if (lorieCtx != 0L) {
            inputEventsCount.incrementAndGet()
            runCatching { LorieView.sendMouseEvent(lorieCtx, dx, dy, 0, false, true) }
        }
    }

    override fun mouseButton(button: Int, pressed: Boolean) {
        if (lorieCtx != 0L) {
            inputEventsCount.incrementAndGet()
            // Lorie: 1=left, 2=middle, 3=right
            runCatching { LorieView.sendMouseEvent(lorieCtx, pointerXF, pointerYF, button, pressed, false) }
        }
    }

    override fun mouseWheel(up: Boolean) {
        if (lorieCtx != 0L) {
            inputEventsCount.incrementAndGet()
            val btn = if (up) 4 else 5
            runCatching {
                LorieView.sendMouseEvent(lorieCtx, 0f, if (up) -120f else 120f, btn, true, false)
            }
        }
    }

    override fun keyEvent(x11Keycode: Int, pressed: Boolean) {
        if (lorieCtx != 0L && x11Keycode > 0) {
            inputEventsCount.incrementAndGet()
            // Lorie acepta evdev scanCode = x11Keycode - 8
            val evdevScan = (x11Keycode - 8).coerceAtLeast(1)
            runCatching { LorieView.sendKeyEvent(lorieCtx, evdevScan, 0, pressed) }
        }
    }
}
