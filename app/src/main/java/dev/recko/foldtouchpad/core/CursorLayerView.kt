package dev.recko.foldtouchpad.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * 自绘光标层。
 *
 * 为什么必须自绘：`injectInputEvent` 走的是「绕过 InputReader 直接投递给窗口」的通道，
 * 系统不会更新自己的指针位置，也不会画系统指针图标。所以屏幕上看不到任何箭头，
 * 必须由我们自己在浮层上画一个，位置跟 [PointerKernel] 的坐标保持同步。
 *
 * 这个 View 铺满全屏、`FLAG_NOT_TOUCHABLE`，只在 (x, y) 附近画一个 20dp 左右的图形。
 */
class CursorLayerView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val stroke = 1.6f * density
    private val size = 13f * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = Color.BLACK
    }

    private val arrow = Path()

    var cursorX: Float = -1000f
        private set
    var cursorY: Float = -1000f
        private set

    /** 拖拽中：在光标右下方补一个小方块，提示「当前按住的是鼠标左键」。 */
    var dragging: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidateCursor()
        }

    var style: CursorStyle = CursorStyle.ARROW
        set(value) {
            field = value
            invalidate()
        }

    /** 空闲淡化时用；1f = 完全不透明。只在真正变化时重绘（每帧都 invalidate 会拖慢主线程）。 */
    var contentAlpha: Float = 1f
        set(value) {
            val v = value.coerceIn(0.15f, 1f)
            if (v == field) return
            field = v
            invalidateCursor()
        }

    fun moveTo(x: Float, y: Float) {
        if (cursorX == x && cursorY == y) return
        val dirty = dirtyFor(cursorX, cursorY)
        cursorX = x
        cursorY = y
        invalidateCursor(dirty)
    }

    fun hide() {
        if (cursorX < -500f && cursorY < -500f) return
        cursorX = -1000f
        cursorY = -1000f
        invalidate()
    }

    /** 光标只占 ~20dp，重绘整屏 2256×2504 是纯浪费；只脏化旧位置和新位置的并集。 */
    private fun invalidateCursor(extra: android.graphics.Rect? = null) {
        val a = dirtyFor(cursorX, cursorY) ?: return
        if (extra != null) a.union(extra)
        invalidate(a.left, a.top, a.right, a.bottom)
    }

    private fun dirtyFor(x: Float, y: Float): android.graphics.Rect? {
        if (x < -500f || y < -500f) return null
        val pad = (size * 1.9f).toInt().coerceAtLeast(8)
        return android.graphics.Rect(
            (x - pad).toInt(), (y - pad).toInt(),
            (x + pad).toInt(), (y + pad).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        val x = cursorX
        val y = cursorY
        if (x < -500f || y < -500f) return

        val a = (255 * contentAlpha).toInt().coerceIn(0, 255)
        fill.alpha = a
        outline.alpha = a

        when (style) {
            CursorStyle.ARROW -> drawArrow(canvas, x, y)
            CursorStyle.DOT -> {
                val r = size * 0.42f
                canvas.drawCircle(x, y, r, fill)
                canvas.drawCircle(x, y, r, outline)
            }
            CursorStyle.CROSS -> {
                val arm = size * 1.1f
                canvas.drawLine(x - arm, y, x + arm, y, outline)
                canvas.drawLine(x, y - arm, x, y + arm, outline)
                canvas.drawCircle(x, y, size * 0.22f, fill)
                canvas.drawCircle(x, y, size * 0.22f, outline)
            }
            CursorStyle.RING -> {
                canvas.drawCircle(x, y, size * 0.75f, fill)
                canvas.drawCircle(x, y, size * 0.75f, outline)
                val inner = Paint(fill).apply { color = Color.BLACK; alpha = a }
                canvas.drawCircle(x, y, size * 0.3f, inner)
            }
        }

        if (dragging) {
            val bx = x + size * 1.5f
            val by = y + size * 1.5f
            val half = size * 0.45f
            fill.alpha = a
            canvas.drawRect(bx - half, by - half, bx + half, by + half, fill)
            canvas.drawRect(bx - half, by - half, bx + half, by + half, outline)
        }
    }

    private fun drawArrow(canvas: Canvas, x: Float, y: Float) {
        // 经典箭头，热点在左上角尖端：手指指向哪里，那里就是点击点。
        arrow.reset()
        arrow.moveTo(x, y)
        arrow.lineTo(x, y + size * 1.55f)
        arrow.lineTo(x + size * 0.42f, y + size * 1.12f)
        arrow.lineTo(x + size * 0.72f, y + size * 1.62f)
        arrow.lineTo(x + size * 0.95f, y + size * 1.5f)
        arrow.lineTo(x + size * 0.66f, y + size * 1.02f)
        arrow.lineTo(x + size * 1.1f, y + size * 0.98f)
        arrow.close()
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, outline)
    }
}
