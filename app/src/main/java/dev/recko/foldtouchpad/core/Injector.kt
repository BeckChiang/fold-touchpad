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
 *
 * P1 的约定：事件是有状态的。注入绕过 InputReader，系统没有指针记录，
 * 所以 downTime 必须由我们自己维持（[dragDownTime]），hover 也必须显式 enter/exit。
 */
object Injector {

    private val intType = Integer.TYPE
    private val floatType = java.lang.Float.TYPE

    @Volatile
    private var instance: Any? = null

    @Volatile
    private var injectMethod: Method? = null

    /** injectInputEventToTarget(InputEvent, mode, uid)：直接投给指定 App，绕开自己的覆盖窗 */
    private var targetMethod: Method? = null

    private var targetInstance: Any? = null

    /** 目标 App 的 uid；<=0 表示走普通 injectInputEvent */
    @Volatile private var targetUid = -1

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

    /** 当前拖拽手势的 downTime；0 表示没有按下的手势 */
    @Volatile
    private var dragDownTime = 0L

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
                targetMethod = runCatching {
                    c.getDeclaredMethod("injectInputEventToTarget", InputEvent::class.java, intType, intType)
                        .also { it.isAccessible = true }
                }.getOrNull()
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
                    targetMethod = runCatching {
                        svc.javaClass.getMethod(
                            "injectInputEventToTarget", InputEvent::class.java, intType, intType
                        )
                    }.getOrNull()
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

        resolveTarget()
        return true
    }

    fun describe(): String =
        "uid=${android.os.Process.myUid()} entry=${entryPoint ?: "未解析"} err=${lastError ?: "无"}"

    /** 指定注入目标 App（uid）。>0 时优先走 injectInputEventToTarget，事件不经过我们的覆盖窗。 */
    fun setTargetUid(uid: Int) {
        targetUid = uid
    }

    fun supportsTarget(): Boolean {
        if (!resolve()) return false
        return targetMethod != null
    }

    /**
     * 找 injectInputEventToTarget(InputEvent, mode, targetUid)。
     * 注意：InputManagerGlobal 上没有这个方法，真正的实现在 IInputManager 的 binder proxy 上，
     * 所以必须单独拿一份 proxy 实例来调用，不能复用 injectInputEvent 的实例。
     */
    @Synchronized
    private fun resolveTarget() {
        if (targetMethod != null) return
        runCatching {
            val m = instance!!.javaClass.getMethod("injectInputEventToTarget", InputEvent::class.java, intType, intType)
            targetInstance = instance
            targetMethod = m
        }.onFailure {
            runCatching {
                val sm = Class.forName("android.os.ServiceManager")
                val binder = sm.getDeclaredMethod("getService", String::class.java)
                    .also { it.isAccessible = true }.invoke(null, "input")
                val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
                val svc = stub.getDeclaredMethod("asInterface", Class.forName("android.os.IBinder"))
                    .also { it.isAccessible = true }.invoke(null, binder)
                val m = svc!!.javaClass.getMethod(
                    "injectInputEventToTarget", InputEvent::class.java, intType, intType
                )
                targetInstance = svc
                targetMethod = m
            }.onFailure { lastError = "target: ${it.javaClass.simpleName}: ${it.message}" }
        }
    }

    /** mode 0 = INJECT_INPUT_EVENT_MODE_ASYNC */
    private fun send(event: MotionEvent, mode: Int = 0): Boolean {
        event.source = InputDevice.SOURCE_MOUSE
        if (!resolve()) {
            event.recycle()
            return false
        }
        return try {
            val target = targetUid
            val tm = targetMethod
            if (target > 0 && tm != null) {
                (tm.invoke(targetInstance, event, mode, target) as? Boolean) ?: false
            } else {
                (injectMethod!!.invoke(instance, event, mode) as? Boolean) ?: false
            }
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

    // ---------------- 指针生命周期 ----------------

    fun hoverEnter(x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_HOVER_ENTER, x, y, now, now))
    }

    fun hoverMove(x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_HOVER_MOVE, x, y, now, now))
    }

    fun rightClick(x: Float, y: Float): Boolean {
        if (!resolve()) return false
        val now = SystemClock.uptimeMillis()
        val down = obtain(MotionEvent.ACTION_DOWN, x, y, now, now).withButton(MotionEvent.BUTTON_SECONDARY)
        val up = obtain(MotionEvent.ACTION_UP, x, y, now, now)
        return send(down) and send(up)
    }

    fun hoverExit(x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_HOVER_EXIT, x, y, now, now))
    }

    fun pointerDown(x: Float, y: Float): Boolean {
        if (!resolve()) return false
        val now = SystemClock.uptimeMillis()
        dragDownTime = now
        return send(obtain(MotionEvent.ACTION_DOWN, x, y, now, now).withButton(MotionEvent.BUTTON_PRIMARY))
    }

    fun pointerMove(x: Float, y: Float): Boolean {
        if (dragDownTime == 0L) return false
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_MOVE, x, y, now, dragDownTime).withButton(MotionEvent.BUTTON_PRIMARY))
    }

    fun pointerUp(x: Float, y: Float): Boolean {
        val downTime = if (dragDownTime == 0L) SystemClock.uptimeMillis() else dragDownTime
        dragDownTime = 0L
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_UP, x, y, now, downTime).withButton(0))
    }

    fun pointerCancel(x: Float, y: Float): Boolean {
        val downTime = if (dragDownTime == 0L) SystemClock.uptimeMillis() else dragDownTime
        dragDownTime = 0L
        val now = SystemClock.uptimeMillis()
        return send(obtain(MotionEvent.ACTION_CANCEL, x, y, now, downTime))
    }

    fun click(x: Float, y: Float): Boolean {
        if (!resolve()) return false
        hoverEnter(x, y)
        val now = SystemClock.uptimeMillis()
        dragDownTime = now
        val downOk = send(obtain(MotionEvent.ACTION_DOWN, x, y, now, now).withButton(MotionEvent.BUTTON_PRIMARY))
        dragDownTime = 0L
        val upOk = send(obtain(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis(), now).withButton(0))
        return downOk && upOk
    }

    fun wheel(x: Float, y: Float, vDelta: Float, hDelta: Float): Boolean {
        if (!resolve()) return false
        val now = SystemClock.uptimeMillis()
        // 用 PointerCoords 直接带轴值构造滚动事件：setAxisValue 是 hidden API，
        // 而 PointerCoords.setAxisValue 是公开 API，任何版本都稳。
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
            if (vDelta != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, vDelta)
            if (hDelta != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, hDelta)
        })
        return try {
            val ev = MotionEvent.obtain(
                now, now, MotionEvent.ACTION_SCROLL, 1, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
            )
            send(ev)
        } catch (t: Throwable) {
            lastError = "wheel: ${t.javaClass.simpleName}: ${t.message}"
            false
        }
    }

    fun scroll(x: Float, y: Float, delta: Float): Boolean = wheel(x, y, delta, 0f)
}
