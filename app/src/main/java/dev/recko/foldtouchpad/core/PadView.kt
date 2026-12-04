package dev.recko.foldtouchpad.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * 虚拟触控板捕获层：手指触摸都落在这里，不产生任何真实触摸事件到下层 App。
 *
 * 手势 → 指针动作的映射（与笔记本触控板对齐）：
 * - 单指滑动 → 光标相对移动（[PointerKernel.pushDelta]，含加速曲线）
 * - 单指轻点 → 在光标位置单击
 * - 单指长按不动（450ms）→ 进入拖拽，之后滑动 = 按住拖动，抬手结束
 * - 双指上下滑 → 滚轮
 * - 双指轻点 → 在光标位置右键
 *
 * 触控板右下角画一条「已进入拖拽」的提示，剩余区域只做边框，尽量不挡内容。
 */
class PadView(context: Context) : View(context) {

    interface Listener {
        fun onDelta(dx: Float, dy: Float)
        fun onTap()
        fun onDragStart()
        fun onDragEnd()
        fun onScroll(vertical: Float)
        fun onSecondaryClick()
    }

    var listener: Listener? = null

    /** 触控板位移放大倍数：板上 1dp → 屏幕上多少 dp。屏幕比板大很多，必须放大才跟得上手。 */
    var scale: Float = 2.4f

    private val density = resources.displayMetrics.density
    private val slop = 8f * density
    private val longPressMs = 450L
    private val tapTimeoutMs = 320L
    private val scrollStep = 42f * density
    private val doubleTapTimeoutMs = 260L

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(38, 255, 255, 255)
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(110, 255, 255, 255)
    }
    private val dragBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.argb(200, 90, 200, 255)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 255, 255, 255)
        textSize = 10f * density
    }
    private val rect = RectF()

    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = 0f
    private var dragging = false
    private var pointerCountNow = 0
    private var scrollAccum = 0f
    private var scrollY = 0f
    private var twoFinger = false

    private val longPress = Runnable {
        if (!dragging && moved < slop) {
            dragging = true
            listener?.onDragStart()
            invalidate()
        }
    }

    init {
        isFocusable = false
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(1f, 1f, width - 1f, height - 1f)
        val r = 18f * density
        canvas.drawRoundRect(rect, r, r, bg)
        canvas.drawRoundRect(rect, r, r, if (dragging) dragBorder else border)
        val label = when {
            dragging -> "拖拽中 · 松手结束"
            pointerCountNow >= 2 -> "双指滚动 / 双指轻点=右键"
            else -> "滑动移动 · 轻点点击 · 长按拖拽"
        }
        canvas.drawText(label, 14f * density, height - 12f * density, hintPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerCountNow = 1
                twoFinger = false
                downTime = SystemClock.uptimeMillis()
                downX = event.x
                downY = event.y
                lastX = downX
                lastY = downY
                moved = 0f
                scrollAccum = 0f
                postDelayed(longPress, longPressMs)
                invalidate()
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                pointerCountNow = event.pointerCount
                if (event.pointerCount >= 2) {
                    twoFinger = true
                    dragging = false
                    removeCallbacks(longPress)
                    scrollY = event.getY(0)
                    scrollAccum = 0f
                    invalidate()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (twoFinger) {
                    val y = event.getY(0)
                    scrollAccum += scrollY - y
                    scrollY = y
                    while (scrollAccum >= scrollStep) {
                        listener?.onScroll(1f)
                        scrollAccum -= scrollStep
                    }
                    while (scrollAccum <= -scrollStep) {
                        listener?.onScroll(-1f)
                        scrollAccum += scrollStep
                    }
                    invalidate()
                } else {
                    val x = event.x
                    val y = event.y
                    val dx = x - lastX
                    val dy = y - lastY
                    lastX = x
                    lastY = y
                    moved += Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (moved > slop) removeCallbacks(longPress)
                    if (dx != 0f || dy != 0f) {
                        listener?.onDelta(dx * scale, dy * scale)
                    }
                    invalidate()
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                pointerCountNow = event.pointerCount - 1
                if (pointerCountNow <= 1 && twoFinger) {
                    val elapsed = SystemClock.uptimeMillis() - downTime
                    if (elapsed < doubleTapTimeoutMs && Math.abs(scrollAccum) < scrollStep * 0.4f) {
                        listener?.onSecondaryClick()
                    }
                    twoFinger = false
                    lastX = event.getX(0)
                    lastY = event.getY(0)
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP -> {
                pointerCountNow = 0
                removeCallbacks(longPress)
                val elapsed = SystemClock.uptimeMillis() - downTime
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd()
                } else if (!twoFinger && elapsed < tapTimeoutMs && moved < slop) {
                    listener?.onTap()
                }
                twoFinger = false
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                pointerCountNow = 0
                removeCallbacks(longPress)
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd()
                }
                twoFinger = false
                invalidate()
            }
        }
        return true
    }
}
