package dev.recko.foldtouchpad.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * 摇杆模式：只有一个圆，拖着里面的小圆点推光标，遮挡面积远小于整块触控板。
 *
 * 手感设计（按真机反馈调过三轮）：
 * - **跟手**：除了按推杆程度给速度，还把「旋钮相对上一帧的位移」直接加到光标上
 *   （[Listener.onKnobMove]），所以手指一动光标立刻动，不会先等速度累积。
 * - **长按 = 按住拖动**，和触控板一致：长按 450ms 后进入拖拽，手指抬起才结束；
 *   拖拽期间旋钮和光标都变样式，不再用「长按切换模式」那种开关式交互。
 * - **死区 28%**：轻点、长按都不会误触发移动。
 */
@SuppressLint("ViewConstructor")
class JoystickView(context: Context) : View(context) {

    interface Listener {
        /** vx/vy 归一化到 -1..1（死区外重映射）。 */
        fun onVelocity(vx: Float, vy: Float)
        /** 旋钮相对上一帧的像素位移，用来做「跟手」的直接位移。 */
        fun onKnobMove(dx: Float, dy: Float)
        /** 松手 / 取消 / 进死区。 */
        fun onStop()
        fun onTap()
        /** 长按到时间：开始按住拖动。 */
        fun onJoyDragStart()
        /** 手指抬起：结束拖动。 */
        fun onJoyDragEnd()
    }

    var listener: Listener? = null

    private val knobRatio = 0.34f
    /** 需要超过这个比例才认为在推；可由控制台调节（默认 28%）。 */
    var deadZone: Float = 0.28f
    /** 推多远算推到底。 */
    private val travel = 0.9f
    private val longPressMs = 450L
    private val touchSlop = 12f * resources.displayMetrics.density

    /** 手指位移超过这个像素数才允许推动光标，避免轻点时抖一下就跑。 */
    private val moveGatePx = 16f * resources.displayMetrics.density

    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        if (!moving && downTime != 0L) {
            dragging = true
            invalidate()
            listener?.onJoyDragStart()
        }
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * resources.displayMetrics.density
        color = Color.argb(150, 255, 255, 255)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(46, 12, 14, 20)
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 255, 255, 255)
    }
    private val knobRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        color = Color.argb(190, 20, 22, 28)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(170, 255, 255, 255)
    }

    private var knobX = 0f
    private var knobY = 0f
    private var lastKnobX = 0f
    private var lastKnobY = 0f
    private var downTime = 0L
    private var moving = false
    private var dragging = false
    /** 本次按下是否落在中间圆点上：空白区域按下只吞掉事件，不移动、不点击。 */
    private var grabbed = false

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f - 3f
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        if (dragging) {
            // 拖拽态：外圈变橙，提示「现在在拖内容」
            ringPaint.color = Color.argb(210, 255, 140, 90)
            canvas.drawCircle(cx, cy, radius, ringPaint)
            ringPaint.color = Color.argb(150, 255, 255, 255)
            knobPaint.color = Color.argb(235, 255, 150, 100)
        } else {
            knobPaint.color = Color.argb(210, 255, 255, 255)
        }
        canvas.drawCircle(cx + knobX, cy + knobY, radius * knobRatio, knobPaint)
        canvas.drawCircle(cx + knobX, cy + knobY, radius * knobRatio, knobRingPaint)
        if (dragging) {
            // 拖拽时中心画一个小方块，表示「按住了」
            val s = radius * 0.16f
            canvas.drawRect(cx - s, cy - s, cx + s, cy + s, arrowPaint)
        } else {
            drawChevron(canvas, cx, cy - radius * 0.6f, true)
            drawChevron(canvas, cx, cy + radius * 0.6f, false)
        }
    }

    private fun drawChevron(canvas: Canvas, x: Float, y: Float, up: Boolean) {
        val s = 5f * resources.displayMetrics.density
        val path = Path().apply {
            moveTo(x - s, if (up) y + s else y - s)
            lineTo(x, if (up) y - s * 0.4f else y + s * 0.4f)
            lineTo(x + s, if (up) y + s else y - s)
            close()
        }
        canvas.drawPath(path, arrowPaint)
    }

    fun resetKnob() {
        knobX = 0f
        knobY = 0f
        lastKnobX = 0f
        lastKnobY = 0f
        dragging = false
        invalidate()
    }

    fun setDragging(value: Boolean) {
        if (dragging == value) return
        dragging = value
        invalidate()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 只有按在中间圆点（含一点容差）上才算抓住；按在空白处什么都不做，
                // 免得瞄准时手指擦到边缘就把光标推走。
                val grabRadius = radius * knobRatio * 1.45f + 6f * resources.displayMetrics.density
                grabbed = hypot(event.x - cx, event.y - cy) <= grabRadius
                if (!grabbed) {
                    downTime = 0L
                    return true
                }
                downTime = System.currentTimeMillis()
                moving = false
                knobX = 0f
                knobY = 0f
                lastKnobX = 0f
                lastKnobY = 0f
                handler.postDelayed(longPressRunnable, longPressMs)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!grabbed) return true
                val dx = event.x - cx
                val dy = event.y - cy
                if (hypot(dx, dy) > touchSlop) {
                    moving = true
                    handler.removeCallbacks(longPressRunnable)
                }
                update(dx, dy, radius)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val held = System.currentTimeMillis() - downTime
                handler.removeCallbacks(longPressRunnable)
                if (grabbed && !moving && !dragging && held < longPressMs) {
                    listener?.onTap()
                }
                if (grabbed && dragging) listener?.onJoyDragEnd()
                grabbed = false
                downTime = 0L
                knobX = 0f
                knobY = 0f
                lastKnobX = 0f
                lastKnobY = 0f
                moving = false
                dragging = false
                listener?.onStop()
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (grabbed && dragging) listener?.onJoyDragEnd()
                grabbed = false
                downTime = 0L
                knobX = 0f
                knobY = 0f
                lastKnobX = 0f
                lastKnobY = 0f
                moving = false
                dragging = false
                listener?.onStop()
                invalidate()
                return true
            }
        }
        return false
    }

    private fun update(dx: Float, dy: Float, radius: Float) {
        val limit = radius * travel
        val len = hypot(dx, dy)
        if (len > limit && len > 0f) {
            knobX = dx / len * limit
            knobY = dy / len * limit
        } else {
            knobX = dx
            knobY = dy
        }
        val movedX = knobX - lastKnobX
        val movedY = knobY - lastKnobY
        lastKnobX = knobX
        lastKnobY = knobY
        invalidate()

        val nx = knobX / limit
        val ny = knobY / limit
        val mag = hypot(nx, ny)
        if (mag < deadZone) {
            // 死区内既不给速度也不给直接位移，否则轻点/长按都会带着光标跑
            listener?.onStop()
            return
        }
        if (hypot(knobX, knobY) <= moveGatePx) {
            // 再补一道像素闸门：死区比例在大摇杆上换算出来的像素可能偏小
            listener?.onStop()
            return
        }
        // 跟手：死区外的即时位移直接加到光标上
        if (movedX != 0f || movedY != 0f) listener?.onKnobMove(movedX, movedY)
        val scaled = (mag - deadZone) / (1f - deadZone)
        val k = scaled / mag
        listener?.onVelocity(nx * k, ny * k)
    }
}
