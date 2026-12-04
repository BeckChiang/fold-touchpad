package dev.recko.foldtouchpad.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 虚拟触控板捕获层：手指触摸都落在这里，不产生任何真实触摸事件到下层 App。
 *
 * 分两个区域（**全部单指手势**）：
 *
 * | 区域 | 手势 | 行为 |
 * |---|---|---|
 * | 主区（左侧 ~76%） | 单指滑动 | 光标相对移动（[PointerKernel.pushDelta]，含加速曲线） |
 * | | 单指轻点 | 在光标位置单击 |
 * | | 单指长按 450ms 不动 | 进入拖拽，之后滑动 = 按住拖动 |
 * | 右侧滚动带 | 单指上下滑 | 滚动页面（不经光标，直接发滚轮事件） |
 *
 * 滚动带独立出来的原因：早期把「双指滑动」当滚轮，方向容易判错、与拖拽互相干扰；
 * 单指 + 固定区域可以让「滑动即滚动」稳定可预期。
 *
 * 另外两条性能约束（光标进到板子上时曾出现卡顿，根因即此）：
 * 1. ACTION_MOVE 里**不 invalidate**——板子只在状态切换（进入拖拽/离开拖拽）时重绘；
 * 2. 注入回来的 `SOURCE_MOUSE` 事件一律丢弃，避免自己的光标事件打回自己的板子形成回路。
 */
class PadView(context: Context) : View(context) {

    interface Listener {
        fun onDelta(dx: Float, dy: Float)
        fun onTap()
        fun onDragStart()
        fun onDragEnd()

        /** 原始像素位移，正数 = 手指向下。由服务层决定每多少像素发一格滚轮。 */
        fun onScroll(dy: Float)
    }

    var listener: Listener? = null

    /** 触控板位移放大倍数：板上 1px → 屏幕上多少 px。 */
    var scale: Float = 2.4f

    /** 右侧滚动带宽度占整块板的比例。 */
    var stripRatio: Float = 0.24f

    private val density = resources.displayMetrics.density
    private val slop = 8f * density
    private val longPressMs = 450L
    private val tapTimeoutMs = 320L

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(56, 24, 26, 32)
    }
    private val stripBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(34, 255, 255, 255)
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(150, 255, 255, 255)
    }
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(60, 255, 255, 255)
    }
    private val dragBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.argb(200, 90, 200, 255)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 255, 255, 255)
        textSize = 10f * density
        setShadowLayer(3f, 0f, 1f, Color.argb(160, 0, 0, 0))
    }
    private val stripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 255, 255)
        textSize = 9.5f * density
        textAlign = Paint.Align.CENTER
        setShadowLayer(3f, 0f, 1f, Color.argb(160, 0, 0, 0))
    }

    private val rect = RectF()
    private val stripRect = RectF()

    private enum class Zone { MAIN, STRIP }

    private var zone = Zone.MAIN
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var moved = 0f
    private var dySum = 0f
    private var dragging = false

    private val longPress = Runnable {
        if (!dragging && moved < slop && zone == Zone.MAIN) {
            dragging = true
            listener?.onDragStart()
            invalidate()
        }
    }

    init {
        isFocusable = false
        isClickable = true
    }

    // ---------------- 绘制 ----------------

    override fun onDraw(canvas: Canvas) {
        val r = 18f * density
        rect.set(1f, 1f, width - 1f, height - 1f)
        canvas.drawRoundRect(rect, r, r, bg)

        val stripLeft = width * (1f - stripRatio)
        stripRect.set(stripLeft, 1f, width - 1f, height - 1f)
        // 滚动带：右侧圆角矩形，与主区共用外框
        canvas.save()
        val clipPath = android.graphics.Path().apply {
            addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        }
        canvas.clipPath(clipPath)
        canvas.drawRect(stripRect, stripBg)
        canvas.drawLine(stripLeft, 6f * density, stripLeft, height - 6f * density, divider)
        canvas.restore()

        canvas.drawRoundRect(rect, r, r, if (dragging) dragBorder else border)

        val mainLabel = if (dragging) "拖拽中 · 松手结束" else "滑动移动 · 轻点点击 · 长按拖拽"
        canvas.drawText(mainLabel, 14f * density, height - 12f * density, hintPaint)

        val cx = (stripLeft + width) / 2f
        canvas.drawText("滚", cx, height / 2f - 2f * density, stripPaint)
        canvas.drawText("动", cx, height / 2f + 12f * density, stripPaint)
    }

    // ---------------- 事件 ----------------

    /** 注入回来的鼠标事件不要打回自己：既不是手指，也会和光标刷新抢主线程。 */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                zone = if (event.x >= width * (1f - stripRatio)) Zone.STRIP else Zone.MAIN
                android.util.Log.i("FTP", "pad down zone=$zone x=${event.x.toInt()} y=${event.y.toInt()} w=$width")
                downTime = SystemClock.uptimeMillis()
                lastX = event.x
                lastY = event.y
                moved = 0f
                dySum = 0f
                invalidate()
                if (zone == Zone.MAIN) {
                    postDelayed(longPress, longPressMs)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val x = event.x
                val y = event.y
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y

                if (zone == Zone.STRIP) {
                    // 手指在滚动带上时绝不注入：注入滚轮事件会让系统取消正在进行的触摸序列
                    dySum += dy
                } else {
                    moved += hypot(dx, dy)
                    if (moved > slop) removeCallbacks(longPress)
                    if (dx != 0f || dy != 0f) listener?.onDelta(dx * scale, dy * scale)
                }
                // 这里刻意不 invalidate：移动中重绘整块板子会把主线程拖慢，光标就掉帧
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (zone == Zone.STRIP) {
                    android.util.Log.i("FTP", "strip 手势 dyTotal=${dySum.toInt()}")
                    if (dySum != 0f) listener?.onScroll(dySum)
                }
                val elapsed = SystemClock.uptimeMillis() - downTime
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd()
                } else if (zone == Zone.MAIN && elapsed < tapTimeoutMs && moved < slop) {
                    listener?.onTap()
                }
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                android.util.Log.i("FTP", "pad CANCEL zone=$zone dySum=${dySum.toInt()}")
                removeCallbacks(longPress)
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd()
                }
                invalidate()
            }

            // 双指及以上一律忽略：本版只做单指手势
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> {
                removeCallbacks(longPress)
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd()
                    invalidate()
                }
                moved += slop * 2f // 视为已移动，抬手不再触发轻点
            }
        }
        return true
    }

    private fun hypot(dx: Float, dy: Float): Float = hypot(dx.toDouble(), dy.toDouble()).toFloat()

    /** 供调试/日志用。 */
    fun zoneName(): String = if (zone == Zone.STRIP) "滚动带" else "主区"
}
