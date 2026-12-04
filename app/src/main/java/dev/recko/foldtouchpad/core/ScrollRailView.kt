package dev.recko.foldtouchpad.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.InputDevice
import android.view.MotionEvent
import android.util.Log
import android.view.View

/**
 * 摇杆模式下的滚动条：贴在摇杆左边的一条细竖条。
 *
 * 为什么不复用触控板的滚动带：摇杆本身只有 168dp 见方，塞不下「主区 + 滚动带」两套语义；
 * 单独一条窄轨既省地方，也不会和推杆抢手指。
 *
 * 语义与触控板滚动带一致：手指上下拖 = 滚轮，累计位移超过阈值才发一格，抬手交给惯性。
 */
@SuppressLint("ViewConstructor")
class ScrollRailView(context: Context) : View(context) {

    interface Listener {
        /** 手指在本帧移动的像素位移（向上为负）。 */
        fun onRailScroll(dy: Float)
        fun onRailStop()
    }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(52, 12, 14, 20)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = Color.argb(140, 255, 255, 255)
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(170, 255, 255, 255)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 9f * density
        color = Color.argb(190, 255, 255, 255)
        textAlign = Paint.Align.CENTER
    }

    private var lastY = 0f
    private var active = false
    private var fade = 1f

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = 2f * density
        val r = w / 2f
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, r, r, trackPaint)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, r, r, borderPaint)

        // 旋钮位置跟着最近一次手势走，静止时停在中间
        val knobH = h * 0.22f
        val top = (h - knobH) / 2f + thumbOffset
        canvas.drawRoundRect(inset + 2f * density, top, w - inset - 2f * density, top + knobH,
            r - 1.5f * density, r - 1.5f * density, thumbPaint)

        textPaint.alpha = (170 * fade).toInt().coerceIn(0, 255)
        canvas.drawText("滚", w / 2f, h - 6f * density, textPaint)
    }

    private var thumbOffset = 0f
    private var movedTotal = 0f

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active = true
                movedTotal = 0f
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!active) return true
                val dy = event.y - lastY
                lastY = event.y
                movedTotal += dy
                // 旋钮跟着走，纯视觉反馈，最多贴到两端
                val limit = (height - height * 0.22f) / 2f - 4f * density
                thumbOffset = (thumbOffset + dy).coerceIn(-limit, limit)
                listener?.onRailScroll(dy)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = false
                listener?.onRailStop()
                // 松手后旋钮缓回中间
                thumbOffset *= 0.35f
                invalidate()
                return true
            }
        }
        return true
    }
}
