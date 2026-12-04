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
    var inertia: Float = 0.6f, var deadZone: Float = 0.28f,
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
                deadZone = p.getFloat("v3_${key}_deadzone", d.deadZone),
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
                .putFloat("v3_${key}_deadzone", profile.deadZone)
                .putString("v2_${key}_cursor", profile.cursorStyleKey)
                .putString("v2_${key}_mode", profile.mode)
                .putBoolean("v2_${key}_right", profile.rightAligned)
                .apply()
        }

        // ---- 预设槽：同一块屏上存多套参数，随时切换（P5） ---------------------

        /**
         * 预设槽位数量。三套够用：标准、小一点贴边、手大用的大摇杆。
         * 槽位内容整份序列化成一行字符串，所以加减字段不用改键名。
         */
        const val SLOTS = 3

        fun slotLabel(slot: Int): String = "预设 ${slot + 1}"

        private fun slotKey(key: String, slot: Int) = "slot_${key}_$slot"

        /** 把当前参数存进某个槽位。 */
        fun saveSlot(context: Context, key: String, slot: Int, profile: PadProfile) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(slotKey(key, slot), encode(profile))
                .apply()
        }

        /** 读某个槽位；没存过返回 null。 */
        fun loadSlot(context: Context, key: String, slot: Int): PadProfile? {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(slotKey(key, slot), null) ?: return null
            return decode(raw)
        }

        fun hasSlot(context: Context, key: String, slot: Int): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(slotKey(key, slot))

        fun clearSlot(context: Context, key: String, slot: Int) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(slotKey(key, slot)).apply()
        }

        /** 一行 JSON 化的编码；字段少，手写比引依赖省事。 */
        private fun encode(p: PadProfile): String = listOf(
            p.heightRatio, p.widthRatio, p.bottomDp, p.scale, p.stripRatio,
            p.inertia, p.deadZone, p.cursorStyleKey, p.mode, p.rightAligned
        ).joinToString("|")

        private fun decode(raw: String): PadProfile? {
            val f = raw.split("|")
            if (f.size < 10) return null
            val d = PadProfile()
            return PadProfile(
                heightRatio = f[0].toFloatOrNull() ?: d.heightRatio,
                widthRatio = f[1].toFloatOrNull() ?: d.widthRatio,
                bottomDp = f[2].toIntOrNull() ?: d.bottomDp,
                scale = f[3].toFloatOrNull() ?: d.scale,
                stripRatio = f[4].toFloatOrNull() ?: d.stripRatio,
                inertia = f[5].toFloatOrNull() ?: d.inertia,
                deadZone = f[6].toFloatOrNull() ?: d.deadZone,
                cursorStyleKey = f[7].ifBlank { d.cursorStyleKey },
                mode = f[8].ifBlank { d.mode },
                rightAligned = f[9].toBooleanStrictOrNull() ?: d.rightAligned
            )
        }
    }
}
