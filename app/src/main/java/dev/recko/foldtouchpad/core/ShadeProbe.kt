package dev.recko.foldtouchpad.core

/**
 * 通知栏展开探测。
 *
 * 为什么需要：`TYPE_APPLICATION_OVERLAY` 的 z 序比 `NotificationShade` 还高，
 * 所以通知栏拉下来时我们的板子会浮在它上面并吃掉那一片的手势（用户反馈「通知栏展开后手势冲突」）。
 * App 主进程读不到窗口栈，只能由 shell 侧（UserService）跑一次 dumpsys 判断。
 *
 * 实测一次 `dumpsys window windows` 约 30ms，1 秒一次可接受；解析规则见下。
 */
object ShadeProbe {

    @Volatile
    private var lastResult = false

    fun isExpanded(): Boolean {
        val text = run("dumpsys window windows") ?: return lastResult
        val result = parse(text)
        lastResult = result
        return result
    }

    /**
     * 在 `Window{… u0 NotificationShade}` 这一块里找 `isOnScreen=true`。
     * 收起时该块存在但 `isOnScreen=false`、`mViewVisibility=0x4`。
     */
    fun parse(dump: String): Boolean {
        val lines = dump.lineSequence()
        var inBlock = false
        var depth = 0
        for (line in lines) {
            if (!inBlock && line.contains("NotificationShade}") && line.contains("Window{")) {
                inBlock = true
                depth = 0
                continue
            }
            if (inBlock) {
                if (line.contains("isOnScreen=true")) return true
                if (line.contains("isOnScreen=false")) return false
                depth++
                // 只看块内前 40 行，避免跑到下一个窗口去
                if (depth > 40) inBlock = false
            }
        }
        return false
    }

    private fun run(command: String): String? = try {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        text
    } catch (e: Exception) {
        null
    }
}
