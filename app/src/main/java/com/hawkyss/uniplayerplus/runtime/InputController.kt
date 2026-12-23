package com.hawkyss.uniplayerplus.runtime

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot

enum class PointerMode(val label: String) {
    TOUCH_DIRECT("Táctil Directo"),
    TOUCHPAD_CURSOR("Touchpad (Linux Mint)")
}

interface X11InputSink {
    val screenWidth: Int
    val screenHeight: Int
    val pointerX: Int
    val pointerY: Int
    val preserveAspectRatio: Boolean

    fun setCursorVisible(visible: Boolean)
    fun movePointerAbsolute(x: Int, y: Int)
    fun movePointerRelative(dx: Float, dy: Float)
    fun mouseButton(button: Int, pressed: Boolean)
    fun mouseWheel(up: Boolean)
    fun keyEvent(x11Keycode: Int, pressed: Boolean)
}

/**
 * Controlador modular de entrada física (Táctil Directo, Touchpad estilo Linux Mint,
 * botones virtuales multitouch y teclado IME) conectado directamente a X11InputSink.
 */
class InputController(
    private val sinkProvider: () -> X11InputSink?,
    private val onLog: (String) -> Unit = {}
) {
    @Volatile
    var pointerMode: PointerMode = PointerMode.TOUCH_DIRECT
        set(value) {
            field = value
            sinkProvider()?.setCursorVisible(value == PointerMode.TOUCHPAD_CURSOR)
            onLog("[TOUCH-UI] Modo de puntero cambiado a: ${value.label}")
        }

    @Volatile
    var touchpadSensitivity: Float = 1.35f

    // Estado interno para TOUCH_DIRECT
    private val mainHandler = Handler(Looper.getMainLooper())
    private var directActivePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var directDownTimeMs: Long = 0L

    // Estado interno para TOUCHPAD_CURSOR (estilo Linux Mint)
    private var tpPrimaryId: Int = MotionEvent.INVALID_POINTER_ID
    private var tpLastX: Float = 0f
    private var tpLastY: Float = 0f
    private var tpDownX: Float = 0f
    private var tpDownY: Float = 0f
    private var tpDownTimeMs: Long = 0L
    private var tpMaxPointers: Int = 0
    private var tpMovedBeyondSlop: Boolean = false
    private var tpDraggingLeft: Boolean = false
    private var tpLastSingleTapUpMs: Long = 0L
    private var tpTwoFingerLastY: Float = 0f
    private var tpScrollAccumY: Float = 0f

    private var lastMoveLogMs: Long = 0L

    fun syncCursorVisibility() {
        sinkProvider()?.setCursorVisible(pointerMode == PointerMode.TOUCHPAD_CURSOR)
    }

    /**
     * Procesa eventos MotionEvent físicos recibidos directamente en el SurfaceView.
     */
    fun handleSurfaceTouch(event: MotionEvent, viewWidth: Int, viewHeight: Int): Boolean {
        val sink = sinkProvider() ?: return false
        if (viewWidth <= 0 || viewHeight <= 0) return false
        return when (pointerMode) {
            PointerMode.TOUCH_DIRECT -> handleDirectTouch(event, viewWidth, viewHeight, sink)
            PointerMode.TOUCHPAD_CURSOR -> handleTouchpadMotion(event, sink)
        }
    }

    private fun handleDirectTouch(
        event: MotionEvent,
        viewWidth: Int,
        viewHeight: Int,
        sink: X11InputSink
    ): Boolean {
        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex
        when (actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                directActivePointerId = event.getPointerId(0)
                directDownTimeMs = SystemClock.uptimeMillis()
                val (x11X, x11Y) = mapViewToX11(event.x, event.y, viewWidth, viewHeight, sink)
                logTouch("DOWN", event.rawX, event.rawY, x11X, x11Y, force = true)
                sink.movePointerAbsolute(x11X, x11Y)
                sink.mouseButton(1, true)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(directActivePointerId)
                if (idx >= 0) {
                    val (x11X, x11Y) = mapViewToX11(event.getX(idx), event.getY(idx), viewWidth, viewHeight, sink)
                    logTouch("MOVE", event.rawX, event.rawY, x11X, x11Y, force = false)
                    sink.movePointerAbsolute(x11X, x11Y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(actionIndex)
                if (liftedId == directActivePointerId) {
                    val (x11X, x11Y) = mapViewToX11(event.getX(actionIndex), event.getY(actionIndex), viewWidth, viewHeight, sink)
                    logTouch("UP", event.rawX, event.rawY, x11X, x11Y, force = true)
                    sink.movePointerAbsolute(x11X, x11Y)
                    sink.mouseButton(1, false)
                    directActivePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (directActivePointerId != MotionEvent.INVALID_POINTER_ID) {
                    val idx = event.findPointerIndex(directActivePointerId).takeIf { it >= 0 } ?: 0
                    val (x11X, x11Y) = mapViewToX11(event.getX(idx), event.getY(idx), viewWidth, viewHeight, sink)
                    val tag = if (actionMasked == MotionEvent.ACTION_CANCEL) "CANCEL" else "UP"
                    logTouch(tag, event.rawX, event.rawY, x11X, x11Y, force = true)
                    sink.movePointerAbsolute(x11X, x11Y)
                    val heldMs = SystemClock.uptimeMillis() - directDownTimeMs
                    val remaining = (MIN_CLICK_HOLD_MS - heldMs).coerceAtLeast(0L)
                    if (remaining > 0L) {
                        mainHandler.postDelayed({ sink.mouseButton(1, false) }, remaining)
                    } else {
                        sink.mouseButton(1, false)
                    }
                    directActivePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
        }
        return true
    }

    private fun handleTouchpadMotion(event: MotionEvent, sink: X11InputSink): Boolean {
        val now = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tpPrimaryId = event.getPointerId(0)
                tpDownX = event.x
                tpDownY = event.y
                tpLastX = event.x
                tpLastY = event.y
                tpDownTimeMs = now
                tpMaxPointers = 1
                tpMovedBeyondSlop = false
                tpScrollAccumY = 0f

                // Doble tap + mantener: inicia drag & drop con botón izquierdo
                if (now - tpLastSingleTapUpMs <= DOUBLE_TAP_HOLD_WINDOW_MS) {
                    tpDraggingLeft = true
                    tpLastSingleTapUpMs = 0L
                    sink.mouseButton(1, true)
                    logTouch("DRAG_START", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = true)
                } else {
                    tpDraggingLeft = false
                    logTouch("DOWN", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = true)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                tpMaxPointers = maxOf(tpMaxPointers, event.pointerCount)
                if (event.pointerCount == 2) {
                    tpTwoFingerLastY = (event.getY(0) + event.getY(1)) * 0.5f
                    tpScrollAccumY = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && !tpDraggingLeft) {
                    val avgY = (event.getY(0) + event.getY(1)) * 0.5f
                    val dy = avgY - tpTwoFingerLastY
                    tpTwoFingerLastY = avgY
                    tpScrollAccumY += dy
                    if (abs(tpScrollAccumY) >= TWO_FINGER_SCROLL_STEP_PX) {
                        tpMovedBeyondSlop = true
                        while (tpScrollAccumY >= TWO_FINGER_SCROLL_STEP_PX) {
                            sink.mouseWheel(up = false)
                            tpScrollAccumY -= TWO_FINGER_SCROLL_STEP_PX
                        }
                        while (tpScrollAccumY <= -TWO_FINGER_SCROLL_STEP_PX) {
                            sink.mouseWheel(up = true)
                            tpScrollAccumY += TWO_FINGER_SCROLL_STEP_PX
                        }
                        logTouch("WHEEL", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = false)
                    }
                } else {
                    val idx = event.findPointerIndex(tpPrimaryId)
                    if (idx >= 0) {
                        val cx = event.getX(idx)
                        val cy = event.getY(idx)
                        val dx = cx - tpLastX
                        val dy = cy - tpLastY
                        tpLastX = cx
                        tpLastY = cy

                        if (!tpMovedBeyondSlop && hypot((cx - tpDownX).toDouble(), (cy - tpDownY).toDouble()) > TAP_SLOP_PX) {
                            tpMovedBeyondSlop = true
                        }
                        if (abs(dx) > 0.1f || abs(dy) > 0.1f) {
                            val speed = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            val accel = 1.0f + (speed * 0.015f).coerceAtMost(1.2f)
                            val sens = touchpadSensitivity.coerceIn(0.4f, 3.5f)
                            sink.movePointerRelative(dx * sens * accel, dy * sens * accel)
                            logTouch("MOVE", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = false)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (liftedId == tpPrimaryId && event.pointerCount > 1) {
                    val nextIdx = if (event.actionIndex == 0) 1 else 0
                    tpPrimaryId = event.getPointerId(nextIdx)
                    tpLastX = event.getX(nextIdx)
                    tpLastY = event.getY(nextIdx)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val duration = now - tpDownTimeMs
                if (tpDraggingLeft) {
                    tpDraggingLeft = false
                    sink.mouseButton(1, false)
                    logTouch("DRAG_END", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = true)
                } else if (event.actionMasked == MotionEvent.ACTION_UP && !tpMovedBeyondSlop && duration <= TAP_MAX_DURATION_MS) {
                    if (tpMaxPointers >= 2) {
                        // 2 dedos tap rápido = clic derecho (pulso >= 80 ms para juegos a bajos FPS)
                        logTouch("2F_RIGHT_TAP", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = true)
                        sink.mouseButton(3, true)
                        mainHandler.postDelayed({ sink.mouseButton(3, false) }, MIN_CLICK_HOLD_MS)
                    } else {
                        // 1 dedo tap rápido = clic izquierdo (pulso >= 80 ms para juegos a bajos FPS)
                        tpLastSingleTapUpMs = now
                        logTouch("1F_LEFT_TAP", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = true)
                        sink.mouseButton(1, true)
                        mainHandler.postDelayed({ sink.mouseButton(1, false) }, MIN_CLICK_HOLD_MS)
                    }
                } else {
                    logTouch("UP", event.rawX, event.rawY, sink.pointerX, sink.pointerY, force = true)
                }
                tpPrimaryId = MotionEvent.INVALID_POINTER_ID
                tpMaxPointers = 0
            }
        }
        return true
    }

    /**
     * Botones virtuales multitouch: pressed=true en ACTION_DOWN, pressed=false en ACTION_UP/CANCEL.
     */
    fun dispatchVirtualControl(keyOrButton: String, pressed: Boolean) {
        val sink = sinkProvider() ?: return
        when (keyOrButton.uppercase()) {
            "LEFT_CLICK" -> sink.mouseButton(1, pressed)
            "MIDDLE_CLICK" -> sink.mouseButton(2, pressed)
            "RIGHT_CLICK" -> sink.mouseButton(3, pressed)
            else -> {
                val code = mapKeyNameToX11Keycode(keyOrButton)
                if (code > 0) {
                    sink.keyEvent(code, pressed)
                }
            }
        }
    }

    /**
     * Traduce caracteres Unicode y teclas especiales de Android IME a keycodes X11 reales.
     */
    fun dispatchCharacterTap(ch: Char) {
        val sink = sinkProvider() ?: return
        val needsShift = ch in 'A'..'Z' || ch in "!@#$%^&*()_+{}|:\"~<>?"
        val keyName = when (ch) {
            '\n', '\r' -> "ENTER"
            '\t' -> "TAB"
            ' ' -> "SPACE"
            '!' -> "1"; '@' -> "2"; '#' -> "3"; '$' -> "4"; '%' -> "5"
            '^' -> "6"; '&' -> "7"; '*' -> "8"; '(' -> "9"; ')' -> "0"
            '_' -> "-"; '+' -> "="; '{' -> "["; '}' -> "]"; '|' -> "\\"
            ':' -> ";"; '"' -> "'"; '~' -> "`"; '<' -> ","; '>' -> "."; '?' -> "/"
            else -> ch.uppercaseChar().toString()
        }
        val code = mapKeyNameToX11Keycode(keyName)
        if (code <= 0) return
        if (needsShift) sink.keyEvent(50, true) // Shift_L
        sink.keyEvent(code, true)
        sink.keyEvent(code, false)
        if (needsShift) sink.keyEvent(50, false)
    }

    fun dispatchAndroidKeyEvent(androidKeyCode: Int, pressed: Boolean): Boolean {
        val sink = sinkProvider() ?: return false
        val x11Code = mapAndroidKeyCodeToX11(androidKeyCode)
        if (x11Code <= 0) return false
        sink.keyEvent(x11Code, pressed)
        return true
    }

    private fun mapViewToX11(vx: Float, vy: Float, vw: Int, vh: Int, sink: X11InputSink): Pair<Int, Int> {
        val (left, top, drawW, drawH) = if (sink.preserveAspectRatio && vw > 0 && vh > 0) {
            val srcAspect = sink.screenWidth.toFloat() / sink.screenHeight.toFloat()
            val dstAspect = vw.toFloat() / vh.toFloat()
            if (dstAspect > srcAspect) {
                val w = vh * srcAspect
                arrayOf((vw - w) * 0.5f, 0f, w, vh.toFloat())
            } else {
                val h = vw / srcAspect
                arrayOf(0f, (vh - h) * 0.5f, vw.toFloat(), h)
            }
        } else {
            arrayOf(0f, 0f, vw.toFloat(), vh.toFloat())
        }
        val nx = ((vx - left) / drawW.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = ((vy - top) / drawH.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val x11X = (nx * (sink.screenWidth - 1)).toInt()
        val x11Y = (ny * (sink.screenHeight - 1)).toInt()
        return x11X to x11Y
    }

    private fun logTouch(action: String, rawX: Float, rawY: Float, x11X: Int, x11Y: Int, force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastMoveLogMs < 250L) return
        lastMoveLogMs = now
        onLog("[TOUCH-UI] action=$action raw=(${rawX.toInt()},${rawY.toInt()}) mode=${pointerMode.name} x11=($x11X,$x11Y)")
    }

    companion object {
        private const val TAP_SLOP_PX = 20.0
        private const val TAP_MAX_DURATION_MS = 240L
        private const val DOUBLE_TAP_HOLD_WINDOW_MS = 280L
        private const val MIN_CLICK_HOLD_MS = 85L
        private const val TWO_FINGER_SCROLL_STEP_PX = 36f

        fun mapKeyNameToX11Keycode(key: String): Int = when (key.uppercase()) {
            "ESC", "ESCAPE" -> 9
            "1" -> 10; "2" -> 11; "3" -> 12; "4" -> 13; "5" -> 14
            "6" -> 15; "7" -> 16; "8" -> 17; "9" -> 18; "0" -> 19
            "-" -> 20; "=" -> 21
            "BACKSPACE" -> 22
            "TAB" -> 23
            "Q" -> 24; "W" -> 25; "E" -> 26; "R" -> 27; "T" -> 28
            "Y" -> 29; "U" -> 30; "I" -> 31; "O" -> 32; "P" -> 33
            "[" -> 34; "]" -> 35
            "ENTER", "RETURN" -> 36
            "CTRL", "CONTROL" -> 37
            "A" -> 38; "S" -> 39; "D" -> 40; "F" -> 41; "G" -> 42
            "H" -> 43; "J" -> 44; "K" -> 45; "L" -> 46
            ";" -> 47; "'" -> 48; "`" -> 49
            "SHIFT" -> 50
            "\\" -> 51
            "Z" -> 52; "X" -> 53; "C" -> 54; "V" -> 55; "B" -> 56
            "N" -> 57; "M" -> 58
            "," -> 59; "." -> 60; "/" -> 61
            "ALT" -> 64
            "SPACE", " " -> 65
            "F1" -> 67; "F2" -> 68; "F3" -> 69; "F4" -> 70; "F5" -> 71
            "F6" -> 72; "F7" -> 73; "F8" -> 74; "F9" -> 75; "F10" -> 76
            "F11" -> 95; "F12" -> 96
            "HOME" -> 110; "UP" -> 111; "PAGE_UP" -> 112
            "LEFT" -> 113; "RIGHT" -> 114; "END" -> 115
            "DOWN" -> 116; "PAGE_DOWN" -> 117; "INSERT" -> 118; "DELETE" -> 119
            else -> 0
        }

        fun mapAndroidKeyCodeToX11(androidKeyCode: Int): Int = when (androidKeyCode) {
            KeyEvent.KEYCODE_ESCAPE -> 9
            KeyEvent.KEYCODE_DEL -> 22
            KeyEvent.KEYCODE_FORWARD_DEL -> 119
            KeyEvent.KEYCODE_TAB -> 23
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 36
            KeyEvent.KEYCODE_SPACE -> 65
            KeyEvent.KEYCODE_DPAD_UP -> 111
            KeyEvent.KEYCODE_DPAD_DOWN -> 116
            KeyEvent.KEYCODE_DPAD_LEFT -> 113
            KeyEvent.KEYCODE_DPAD_RIGHT -> 114
            KeyEvent.KEYCODE_MOVE_HOME -> 110
            KeyEvent.KEYCODE_MOVE_END -> 115
            KeyEvent.KEYCODE_PAGE_UP -> 112
            KeyEvent.KEYCODE_PAGE_DOWN -> 117
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> 37
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> 50
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> 64
            else -> 0
        }
    }
}
