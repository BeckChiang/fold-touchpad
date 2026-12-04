package dev.recko.foldtouchpad.core

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method

/**
 * 注入内核。只允许在 Shizuku 的 UserService 进程（shell uid 2000）里调用。
 *
 * Android 17（API 37 / SM-F9760 实测）上 `InputManager.getInstance()` 已被删除，
 * 所以入口按三档降级解析：
 *   A. InputManagerGlobal.getInstance()   —— API 33+ 的真实实现，17 上唯一可用
 *   B. InputManager.getInstance()         —— API 31~36
 *   C. ServiceManager → IInputManager     —— 最后兜底，直接走 binder
 *
 * 全部走反射：shell 进程不受 hidden API 限制（实测 setButtonState 可反射）。
 */
object Injector {

    private val intType = Integer.TYPE
    private val floatType = java.lang.Float.TYPE

    @Volatile
    private var instance: Any? = null

    @Volatile
    private var injectMethod: Method? = null

    @Volatile
    private var setButtonStateMethod: Method? = null

    @Volatile
    private var setAxisValueMethod: Method? = null

    /** 实际命中的入口名，null 表示还没解析成功 */
    @Volatile
    var entryPoint: String? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Synchronized
    private fun resolve(): Boolean {
        if (injectMethod != null) return true

        // A. InputManagerGlobal（Android 13+）
        runCatching {
            val c = Class.forName("android.hardware.input.InputManagerGlobal")
            val inst = c.getDeclaredMethod("getInstance").also { it.isAccessible = true }.invoke(null)
            val m = c.getDeclaredMethod("injectInputEvent", InputEvent::class.java, intType)
                .also { it.isAccessible = true }
            if (inst != null) {
                instance = inst
                injectMethod = m
                entryPoint = "InputManagerGlobal"
            }
        }.onFailure { lastError = "A/InputManagerGlobal: ${it.javaClass.simpleName}: ${it.message}" }

        // B. InputManager.getInstance（API 31~36）
        if (injectMethod == null) {
            runCatching {
                val c = Class.forName("android.hardware.input.InputManager")
                val inst = c.getDeclaredMethod("getInstance").also { it.isAccessible = true }.invoke(null)
                val m = c.getDeclaredMethod("injectInputEvent", InputEvent::class.java, intType)
                    .also { it.isAccessible = true }
                if (inst != null) {
                    instance = inst
                    injectMethod = m
                    entryPoint = "InputManager"
                }
            }.onFailure { lastError = "B/InputManager: ${it.javaClass.simpleName}: ${it.message}" }
        }

        // C. ServiceManager → IInputManager（直接 binder）
        if (injectMethod == null) {
            runCatching {
                val sm = Class.forName("android.os.ServiceManager")
                val binder = sm.getDeclaredMethod("getService", String::class.java)
                    .also { it.isAccessible = true }.invoke(null, "input")
                val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
                val svc = stub.getDeclaredMethod("asInterface", Class.forName("android.os.IBinder"))
                    .also { it.isAccessible = true }.invoke(null, binder)
                if (svc != null) {
                    instance = svc
                    injectMethod = svc.javaClass.getMethod("injectInputEvent", InputEvent::class.java, intType)
                    entryPoint = "IInputManager"
                }
            }.onFailure { lastError = "C/IInputManager: ${it.javaClass.simpleName}: ${it.message}" }
        }

        if (injectMethod == null) return false

        setButtonStateMethod = runCatching {
            MotionEvent::class.java.getDeclaredMethod("setButtonState", intType).also { it.isAccessible = true }
        }.getOrNull()
        setAxisValueMethod = runCatching {
            MotionEvent::class.java.getDeclaredMethod("setAxisValue", intType, floatType).also { it.isAccessible = true }
        }.getOrNull()
        return true
    }

    fun describe(): String =
        "uid=${android.os.Process.myUid()} entry=${entryPoint ?: "未解析"} err=${lastError ?: "无"}"

    /** mode 0 = INJECT_INPUT_EVENT_MODE_ASYNC */
    private fun send(event: MotionEvent, mode: Int = 0): Boolean {
        event.source = InputDevice.SOURCE_MOUSE
        if (!resolve()) {
            event.recycle()
            return false
        }
        return try {
            (injectMethod!!.invoke(instance, event, mode) as? Boolean) ?: false
        } catch (t: Throwable) {
            lastError = "inject: ${t.javaClass.simpleName}: ${t.message}"
            false
        } finally {
            event.recycle()
        }
    }

    private fun obtain(action: Int, x: Float, y: Float, eventTime: Long, downTime: Long): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0).also {
            it.source = InputDevice.SOURCE_MOUSE
        }

    private fun MotionEvent.withButton(state: Int): MotionEvent {
        runCatching { setButtonStateMethod?.invoke(this, state) }
        return this
    }

    fun hoverMove(x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_HOVER_MOVE, x, y, now, now))
    }

    fun click(x: Float, y: Float): Boolean {
        if (!resolve()) return false
        val now = SystemClock.uptimeMillis()
        hoverMove(x, y)
        val downOk = send(obtain(MotionEvent.ACTION_DOWN, x, y, now, now).withButton(MotionEvent.BUTTON_PRIMARY))
        val upOk = send(obtain(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis(), now).withButton(0))
        return downOk && upOk
    }

    fun scroll(x: Float, y: Float, delta: Float): Boolean {
        val setter = setAxisValueMethod ?: run {
            if (!resolve()) return false
            setAxisValueMethod
        } ?: run {
            lastError = "MotionEvent#setAxisValue 不可用"
            return false
        }
        val now = SystemClock.uptimeMillis()
        val ev = obtain(MotionEvent.ACTION_SCROLL, x, y, now, now)
        return try {
            setter.invoke(ev, MotionEvent.AXIS_VSCROLL, delta)
            send(ev)
        } catch (t: Throwable) {
            lastError = "setAxisValue: ${t.javaClass.simpleName}: ${t.message}"
            ev.recycle()
            false
        }
    }
}
