package dev.recko.foldtouchpad.core

import android.content.Context
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent

/**
 * 注入内核。只允许在 Shizuku 的 UserService 进程（shell uid 2000）里调用。
 *
 * shell 持有 INJECT_EVENTS，所以这里可以走 @hide 的
 * InputManager#injectInputEvent(InputEvent, int)，把 SOURCE_MOUSE 事件直接
 * 塞进 InputDispatcher —— App 侧看到的就是一只真鼠标，hover / 拖拽 / 滚轮全都有。
 */
object Injector {

    private val intType: Class<*> = Integer.TYPE
    private val floatType: Class<*> = java.lang.Float.TYPE

    private val injectMethod by lazy {
        InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, intType)
    }
    private val setButtonStateMethod by lazy {
        runCatching { MotionEvent::class.java.getMethod("setButtonState", intType) }.getOrNull()
    }
    private val setAxisValueMethod by lazy {
        runCatching {
            MotionEvent::class.java.getMethod("setAxisValue", intType, floatType)
        }.getOrNull()
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    var lastError: String? = null
        private set

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    private fun inputManager(): InputManager? =
        appContext?.getSystemService(InputManager::class.java)

    /** mode 0 = INJECT_INPUT_EVENT_MODE_ASYNC */
    private fun send(event: MotionEvent, mode: Int = 0): Boolean {
        event.source = InputDevice.SOURCE_MOUSE
        return try {
            val im = inputManager() ?: run {
                lastError = "InputManager 为空"
                return false
            }
            val ok = injectMethod.invoke(im, event, mode) as? Boolean ?: false
            if (!ok) lastError = "injectInputEvent 返回 false"
            ok
        } catch (t: Throwable) {
            lastError = t.toString()
            false
        } finally {
            event.recycle()
        }
    }

    private fun obtain(action: Int, x: Float, y: Float, eventTime: Long, downTime: Long): MotionEvent {
        val ev = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        ev.source = InputDevice.SOURCE_MOUSE
        return ev
    }

    private fun MotionEvent.withButton(buttonState: Int): MotionEvent {
        setButtonStateMethod?.invoke(this, buttonState)
        return this
    }

    fun hoverMove(x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_HOVER_MOVE, x, y, now, now))
    }

    fun click(x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        hoverMove(x, y)
        val down = obtain(MotionEvent.ACTION_DOWN, x, y, now, now)
            .withButton(MotionEvent.BUTTON_PRIMARY)
        val downOk = send(down)
        val up = obtain(MotionEvent.ACTION_UP, x, y, now + 40, now)
            .withButton(0)
        val upOk = send(up)
        return downOk && upOk
    }

    fun scroll(x: Float, y: Float, delta: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        val ev = obtain(MotionEvent.ACTION_SCROLL, x, y, now, now)
        val setter = setAxisValueMethod
        if (setter == null) {
            ev.recycle()
            lastError = "MotionEvent#setAxisValue 不可用"
            return false
        }
        try {
            setter.invoke(ev, MotionEvent.AXIS_VSCROLL, delta)
        } catch (t: Throwable) {
            ev.recycle()
            lastError = t.toString()
            return false
        }
        return send(ev)
    }
}
