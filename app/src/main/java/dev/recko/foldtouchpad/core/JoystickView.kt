package dev.recko.foldtouchpad.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 摇杆模式：只有一个圆，拖着里面的小圆点推光标，遮挡面积远小于整块触控板。
 *
 * 与触控板的区别：触控板是「位移映射位移」，摇杆是「位移映射速度」——
 * 推得越远光标跑得越快，松手立刻停（惯性只作用在滚动上，不作用在光标上）。
 */
@SuppressLint("ViewConstructor")
class JoystickView(context: Context) : View(context) {

    interface Listener {
        /** vx/vy 归一化到 -1..1。 */
        fun onVelocity(vx: Float, vy: Float)
        fun onStop()
        fun onTap()
        /** 长按进入/退出拖拽，返回当前是否在拖拽。 */
        fun onDragToggle(): Boolean
    }

    var listener: Listener? = null
    /** 圆环内外径的比例。 */
    private val knobRatio = 0.34f
    /** 需要超过这个比例才认为在推。 */
    private val deadZone = 0.12f
    /** 推多远算推到底。 */
    private val travel = 0.72f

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
    private var downTime = 0L
    private var moving = false
    private var dragging = false
    private val touchSlop = 10f * resources.displayMetrics.density

    init {
        // 板子自己不该把注入的鼠标事件再吃一遍。
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f - 3f
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        canvas.drawCircle(cx + knobX, cy + knobY, radius * knobRatio, knobPaint)
        canvas.drawCircle(cx + knobX, cy + knobY, radius * knobRatio, knobRingPaint)
        if (dragging) {
            val r = radius * 0.5f
            arrowPaint.color = Color.argb(200, 255, 120, 90)
            canvas.drawCircle(cx, cy, r, arrowPaint)
        } else {
            drawChevron(canvas, cx, cy - radius * 0.55f, true)
            drawChevron(canvas, cx, cy + radius * 0.55f, false)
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
        dragging = false
        invalidate()
    }

    fun setDragging(value: Boolean) {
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
                downTime = System.currentTimeMillis()
                moving = false
                update(event.x - cx, event.y - cy, radius)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - cx
                val dy = event.y - cy
                if (hypot(dx, dy) > touchSlop) moving = true
                update(dx, dy, radius)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val held = System.currentTimeMillis() - downTime
                if (!moving && held < 400) {
                    listener?.onTap()
                } else if (!moving && held >= 400) {
                    dragging = listener?.onDragToggle() ?: false
                }
                knobX = 0f
                knobY = 0f
                moving = false
                listener?.onStop()
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                knobX = 0f
                knobY = 0f
                moving = false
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
        invalidate()
        val nx = knobX / limit
        val ny = knobY / limit
        val mag = hypot(nx, ny)
        if (mag < deadZone) {
            listener?.onStop()
            return
        }
        // 死区外重新映射到 0..1，避免手指刚离开中心就猛跳。
        val scaled = (mag - deadZone) / (1f - deadZone)
        val k = scaled / mag
        listener?.onVelocity(nx * k, ny * k)
    }
}
