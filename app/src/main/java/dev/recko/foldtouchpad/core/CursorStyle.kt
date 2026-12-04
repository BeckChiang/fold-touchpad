package dev.recko.foldtouchpad.core

import android.content.Context

/**
 * 光标样式。都是「白色主体 + 黑色外描边」的双层画法：
 * 无论下面是白底、黑图还是彩色照片，光标轮廓都能保持可见。
 */
enum class CursorStyle(val key: String, val label: String) {
    ARROW("arrow", "箭头（默认）"),
    DOT("dot", "圆点"),
    CROSS("cross", "十字准星"),
    RING("ring", "空心圆环"),
    ;

    companion object {
        private const val PREFS = "touchpad"
        private const val KEY = "cursor_style"

        fun load(context: Context): CursorStyle {
            val key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.key == key } ?: ARROW
        }

        fun save(context: Context, style: CursorStyle) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, style.key).apply()
        }
    }
}
