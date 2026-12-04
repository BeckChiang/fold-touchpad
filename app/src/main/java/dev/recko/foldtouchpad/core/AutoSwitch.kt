package dev.recko.foldtouchpad.core

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/**
 * 「指定 App 自动启停」的判定逻辑。
 *
 * 前台包名用 [UsageStatsManager.queryEvents] 取 —— 相比每秒 `dumpsys` 一次（约 200ms CPU）
 * 或轮询 ActivityManager，这个方案几乎不耗电，代价是用户要在系统设置里给一次「使用情况访问」。
 */
object AutoSwitch {

    private const val PREFS = "touchpad_auto"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PACKAGES = "packages"

    /** 系统 UI / 桌面永远不弹（否则一划通知栏就冒出一块板）。 */
    private val ALWAYS_EXCLUDED = setOf(
        "com.android.systemui",
        "com.samsung.android.app.aodservice",
        "com.sec.android.app.launcher",
        "com.android.launcher3",
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** 黑名单：这些 App 里不弹触控板；其它一律弹。 */
    fun packages(context: Context): Set<String> = try {
        prefs(context).getStringSet(KEY_PACKAGES, emptySet())?.toSet() ?: emptySet()
    } catch (e: ClassCastException) {
        // 早先版本或手写配置可能存成单个字符串，容错读一次。
        val single = prefs(context).all[KEY_PACKAGES] as? String
        if (single.isNullOrEmpty()) emptySet() else setOf(single)
    }

    fun setPackages(context: Context, value: Set<String>) {
        prefs(context).edit().putStringSet(KEY_PACKAGES, value).apply()
    }

    /** 系统设置 → 特殊应用权限 → 使用情况访问。 */
    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** 最近 20 秒内最后一个切到前台的包名。 */
    fun foregroundPackage(context: Context): String? {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return null
        val now = System.currentTimeMillis()
        val events = manager.queryEvents(now - 20_000L, now) ?: return null
        var last: String? = null
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                last = event.packageName
            }
        }
        return last
    }

    /**
     * 黑名单语义：默认所有 App 都弹，只排除名单里的。
     * 自己、系统 UI（通知栏/最近任务）永远排除。
     */
    fun shouldRunFor(context: Context): Boolean? {
        val target = foregroundPackage(context) ?: return null
        if (target == context.packageName) return null
        if (target in ALWAYS_EXCLUDED) return false
        return target !in packages(context)
    }
}
