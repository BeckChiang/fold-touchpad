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
    /** 滚动带占板宽的比例（收窄到 16%）。 */
    var stripRatio: Float = 0.16f,
    /** 滚动惯性倍率。0 = 抬手即停。 */
    var inertia: Float = 0.6f, var deadZone: Float = 0.15f,
    var cursorStyleKey: String = CursorStyle.ARROW.key,
    /** 操作模式：joystick（摇杆，默认） / trackpad（触控板）。 */
    var mode: String = MODE_JOYSTICK,
    /** 右手布局：整块板贴在右下角；false 时水平居中。 */
    var rightAligned: Boolean = true
) {
    val isJoystick: Boolean get() = mode == MODE_JOYSTICK

    fun cursorStyle(): CursorStyle = CursorStyle.entries.firstOrNull { it.key == cursorStyleKey }
        ?: CursorStyle.ARROW

    companion object {
        const val MODE_JOYSTICK = "joystick"
        const val MODE_TRACKPAD = "trackpad"
        private const val PREFS = "touchpad_profiles"

        /** 内屏够宽（>=1600px）就认作内屏，外屏 1080px 落在另一档。 */
        fun keyForScreenWidth(widthPx: Int): String = if (widthPx >= 1600) "inner" else "outer"

        fun labelFor(key: String): String = if (key == "inner") "内屏" else "外屏"

        fun load(context: Context, key: String): PadProfile {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = PadProfile()
            return PadProfile(
                heightRatio = p.getFloat("v2_${key}_height", d.heightRatio),
                widthRatio = p.getFloat("v2_${key}_width", d.widthRatio),
                bottomDp = p.getInt("v2_${key}_bottom", d.bottomDp),
                scale = p.getFloat("v2_${key}_scale", d.scale),
                stripRatio = p.getFloat("v2_${key}_strip", d.stripRatio),
                inertia = p.getFloat("v2_${key}_inertia", d.inertia),
                deadZone = p.getFloat("v2_${key}_deadzone", d.deadZone),
                cursorStyleKey = p.getString("v2_${key}_cursor", d.cursorStyleKey) ?: d.cursorStyleKey,
                mode = p.getString("v2_${key}_mode", d.mode) ?: d.mode,
                rightAligned = p.getBoolean("v2_${key}_right", d.rightAligned)
            )
        }

        fun save(context: Context, key: String, profile: PadProfile) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putFloat("v2_${key}_height", profile.heightRatio)
                .putFloat("v2_${key}_width", profile.widthRatio)
                .putInt("v2_${key}_bottom", profile.bottomDp)
                .putFloat("v2_${key}_scale", profile.scale)
                .putFloat("v2_${key}_strip", profile.stripRatio)
                .putFloat("v2_${key}_inertia", profile.inertia)
                .putFloat("v2_${key}_deadzone", profile.deadZone)
                .putString("v2_${key}_cursor", profile.cursorStyleKey)
                .putString("v2_${key}_mode", profile.mode)
                .putBoolean("v2_${key}_right", profile.rightAligned)
                .apply()
        }
    }
}
