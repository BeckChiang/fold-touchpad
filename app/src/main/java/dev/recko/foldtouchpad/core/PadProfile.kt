package dev.recko.foldtouchpad.core

import android.content.Context

/**
 * 一套触控板参数。内外屏各存一份，折叠展开时按屏宽自动切换。
 *
 * 单独拆出来的原因：内屏 2256x2504、外屏 1080x2520，同一组比例在两种屏上观感差很多，
 * 用户要求「可以分开设置」。
 */
data class PadProfile(
    var heightRatio: Float = 0.24f,
    var widthRatio: Float = 0.72f,
    var bottomDp: Int = 96,
    var scale: Float = 2.4f,
    var stripRatio: Float = 0.24f,
    /** 滚动惯性倍率。0 = 抬手即停。 */
    var inertia: Float = 0.6f,
    var cursorStyleKey: String = CursorStyle.ARROW.key
) {
    fun cursorStyle(): CursorStyle = CursorStyle.entries.firstOrNull { it.key == cursorStyleKey }
        ?: CursorStyle.ARROW

    companion object {
        private const val PREFS = "touchpad_profiles"

        /** 内屏够宽（>=1600px）就认作内屏，外屏 1080px 落在另一档。 */
        fun keyForScreenWidth(widthPx: Int): String = if (widthPx >= 1600) "inner" else "outer"

        fun labelFor(key: String): String = if (key == "inner") "内屏" else "外屏"

        fun load(context: Context, key: String): PadProfile {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = PadProfile()
            return PadProfile(
                heightRatio = p.getFloat("${key}_height", d.heightRatio),
                widthRatio = p.getFloat("${key}_width", d.widthRatio),
                bottomDp = p.getInt("${key}_bottom", d.bottomDp),
                scale = p.getFloat("${key}_scale", d.scale),
                stripRatio = p.getFloat("${key}_strip", d.stripRatio),
                inertia = p.getFloat("${key}_inertia", d.inertia),
                cursorStyleKey = p.getString("${key}_cursor", d.cursorStyleKey) ?: d.cursorStyleKey
            )
        }

        fun save(context: Context, key: String, profile: PadProfile) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putFloat("${key}_height", profile.heightRatio)
                .putFloat("${key}_width", profile.widthRatio)
                .putInt("${key}_bottom", profile.bottomDp)
                .putFloat("${key}_scale", profile.scale)
                .putFloat("${key}_strip", profile.stripRatio)
                .putFloat("${key}_inertia", profile.inertia)
                .putString("${key}_cursor", profile.cursorStyleKey)
                .apply()
        }
    }
}
