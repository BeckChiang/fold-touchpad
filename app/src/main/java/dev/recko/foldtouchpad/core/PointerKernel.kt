package dev.recko.foldtouchpad.core

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 指针内核（App 侧）。
 *
 * 职责：把触摸板上的原始位移，变成「干净、均匀、带加速」的指针事件流。
 *
 *  - **合帧**：触摸事件以屏幕刷新率（最高 120Hz 甚至更高）到达，注入端只按 [frameMs]
 *    一拍（默认 8ms ≈ 125Hz）取走最近一次累计位移，多次触摸合并成一次注入，
 *    避免 binder 往返把输入线程压垮。
 *  - **加速**：低速 1:1（精细定位），高速按 [gain] 放大（快速扫屏）。
 *  - **边界钳制**：坐标夹到 [0, w-1] × [0, h-1]；顶到边就丢弃该方向的多余位移，
 *    不做回弹，避免贴边抖动。
 *  - **状态机**：hover enter → hover move* → (down → move* → up)* → hover exit。
 *    注入绕过 InputReader，系统没有指针记录，这套状态必须由我们维持。
 *
 * 线程模型：触摸回调在 UI 线程 push，注入循环在独立的 HandlerThread 上跑，
 * 保证注入耗时不会拖慢触摸采样。
 */
class PointerKernel(
    private val backend: Backend,
    private val screenSize: () -> IntArray,
) {

    interface Backend {
        fun hoverEnter(x: Float, y: Float): Boolean
        fun hoverMove(x: Float, y: Float): Boolean
        fun hoverExit(x: Float, y: Float): Boolean
        fun down(x: Float, y: Float): Boolean
        fun move(x: Float, y: Float): Boolean
        fun up(x: Float, y: Float): Boolean
        fun cancel(x: Float, y: Float): Boolean
        fun click(x: Float, y: Float): Boolean
        fun wheel(x: Float, y: Float, v: Float, h: Float): Boolean
        fun rightClick(x: Float, y: Float): Boolean
    }

    // ---------------- 可调参数 ----------------

    /** 是否开启指针加速 */
    @Volatile
    var accelEnabled: Boolean = true

    /** 高速时的最大放大倍数（1.0 = 关闭） */
    @Volatile
    var gain: Float = 1.8f

    /** 达到最大放大所需的单帧位移（像素） */
    @Volatile
    var accelSaturationPx: Float = 14f

    /** 注入节拍，毫秒 */
    @Volatile
    var frameMs: Long = 8L

    // ---------------- 指针状态 ----------------

    @Volatile
    var x: Float = 0f
        private set

    @Volatile
    var y: Float = 0f
        private set

    @Volatile
    var dragging: Boolean = false
        private set

    @Volatile
    var hoverActive: Boolean = false
        private set

    @Volatile
    var running: Boolean = false
        private set

    // ---------------- 统计 ----------------

    @Volatile
    var injectedCount: Long = 0L
        private set

    @Volatile
    var coalescedCount: Long = 0L
        private set

    @Volatile
    var droppedAtEdge: Long = 0L
        private set

    @Volatile
    var lastCostUs: Long = 0L
        private set

    @Volatile
    var maxCostUs: Long = 0L
        private set

    @Volatile
    var lastError: String? = null
        private set

    // ---------------- 内部 ----------------

    private val lock = Any()
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var pushedSinceFrame = 0

    private val thread = HandlerThread("pointer-kernel").apply { start() }
    private val handler = Handler(thread.looper)

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            pump()
            handler.postDelayed(this, frameMs)
        }
    }

    /** 触摸板区域尺寸，用于把「板上的相对位移」换算成屏幕像素；null = 1:1 直通 */
    @Volatile
    var padToScreen: Float = 1f

    fun start(initialX: Float = screenW() / 2f, initialY: Float = screenH() / 2f) {
        if (running) return
        x = initialX.coerceIn(0f, screenW() - 1f)
        y = initialY.coerceIn(0f, screenH() - 1f)
        resetStats()
        running = true
        handler.post(tick)
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(tick)
        runCatching {
            if (dragging) backend.cancel(x, y)
            if (hoverActive) backend.hoverExit(x, y)
        }
        dragging = false
        hoverActive = false
    }

    fun release() {
        stop()
        thread.quitSafely()
    }

    // ---------------- 由触摸板回调 ----------------

    /** 触摸板上的相对位移（像素），可以是负数 */
    fun pushDelta(dx: Float, dy: Float) {
        if (!running) return
        synchronized(lock) {
            pendingDx += dx * padToScreen
            pendingDy += dy * padToScreen
            pushedSinceFrame++
        }
    }

    /** 长按进入拖拽：立即在当前位置按下主键 */
    fun beginDrag() {
        if (!running || dragging) return
        dragging = true
        handler.post {
            val ok = backend.down(x, y)
            if (!ok) lastError = "pointerDown 被拒绝"
        }
    }

    /** 摇杆长按用：按一次切换拖拽状态，返回切换后的值。 */
    fun togglingDrag(): Boolean {
        if (dragging) endDrag() else beginDrag()
        return dragging
    }

    fun endDrag() {
        if (!running || !dragging) return
        dragging = false
        handler.post {
            if (!backend.up(x, y)) lastError = "pointerUp 被拒绝"
        }
    }

    /** 在指针当前位置单击 */
    fun tap() {
        if (!running) return
        handler.post {
            if (!backend.click(x, y)) lastError = "click 被拒绝"
        }
    }

    /** 滚轮；v 正=内容向下（手指向下） */
    fun wheel(v: Float, h: Float = 0f) {
        if (!running) return
        handler.post {
            val he = if (!hovered) backend.hoverEnter(x, y) else true
            val ok = backend.wheel(x, y, v, h)
            hovered = he && ok
            if (!ok) lastError = "wheel 被拒绝"
        }
    }

    /** 指针是否已经被目标窗口「看见」。注入的滚动/悬停必须先有 hover，否则系统不知道该投给谁。 */
    @Volatile
    var hovered: Boolean = false
        private set

    fun dropHover() {
        hovered = false
    }

    /** 右键单击，落在当前光标位置（当前版本未绑定手势）。 */
    fun rightClick(): Boolean {
        if (!running) return false
        val ok = backend.rightClick(x, y)
        if (!ok) lastError = "rightClick 失败"
        hoverActive = true
        return ok
    }

    fun center() {
        x = screenW() / 2f
        y = screenH() / 2f
        if (hoverActive) handler.post { backend.hoverMove(x, y) }
    }

    /** 把指针直接搬到绝对坐标（调试/对准目标用），会立刻发一次 hover 让系统指针跟上 */
    fun moveTo(targetX: Float, targetY: Float) {
        x = targetX.coerceIn(0f, screenW() - 1f)
        y = targetY.coerceIn(0f, screenH() - 1f)
        if (!running) return
        handler.post {
            if (!hoverActive) hoverActive = backend.hoverEnter(x, y)
            backend.hoverMove(x, y)
        }
    }

    fun resetStats() {
        injectedCount = 0
        coalescedCount = 0
        droppedAtEdge = 0
        lastCostUs = 0
        maxCostUs = 0
        lastError = null
    }

    fun stats(): String =
        "坐标 (${x.toInt()}, ${y.toInt()})  注入 $injectedCount 次  合帧 $coalescedCount 次  " +
            "贴边丢弃 $droppedAtEdge  最近 ${lastCostUs}us  峰值 ${maxCostUs}us" +
            (lastError?.let { "  错误: $it" } ?: "")

    // ---------------- 注入循环 ----------------

    private fun pump() {
        val dx: Float
        val dy: Float
        val pushed: Int
        synchronized(lock) {
            dx = pendingDx
            dy = pendingDy
            pushed = pushedSinceFrame
            pendingDx = 0f
            pendingDy = 0f
            pushedSinceFrame = 0
        }
        if (pushed > 2) coalescedCount += (pushed - 1).toLong()
        if (abs(dx) < 0.05f && abs(dy) < 0.05f) return

        val factor = if (accelEnabled) accelFactor(dx, dy) else 1f
        var nx = x + dx * factor
        var ny = y + dy * factor

        val w = screenW() - 1f
        val h = screenH() - 1f
        if (nx < 0f || nx > w) {
            droppedAtEdge++
            nx = nx.coerceIn(0f, w)
        }
        if (ny < 0f || ny > h) {
            droppedAtEdge++
            ny = ny.coerceIn(0f, h)
        }
        x = nx
        y = ny

        val started = SystemClock.elapsedRealtimeNanos()
        val ok = injectAt(nx, ny)
        val costUs = (SystemClock.elapsedRealtimeNanos() - started) / 1000
        lastCostUs = costUs
        if (costUs > maxCostUs) maxCostUs = costUs
        if (ok) injectedCount++
    }

    private fun injectAt(nx: Float, ny: Float): Boolean {
        if (dragging) {
            hovered = true
            return backend.move(nx, ny)
        }
        val ok = if (!hoverActive) {
            hoverActive = backend.hoverEnter(nx, ny)
            hoverActive && backend.hoverMove(nx, ny)
        } else {
            backend.hoverMove(nx, ny)
        }
        if (ok) hovered = true
        return ok
    }

    /** 速度自适应放大：慢速 1:1，快速接近 1 + gain */
    private fun accelFactor(dx: Float, dy: Float): Float {
        val distance = hypot(dx, dy)
        if (distance <= 0f) return 1f
        val t = (distance / accelSaturationPx).coerceIn(0f, 1f)
        return 1f + gain * t
    }

    private fun screenW(): Int = screenSize()[0].coerceAtLeast(1)
    private fun screenH(): Int = screenSize()[1].coerceAtLeast(1)
}
