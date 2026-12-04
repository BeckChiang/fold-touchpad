package dev.recko.foldtouchpad.core

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.recko.foldtouchpad.ControlActivity

/**
 * 浮层触控板的三条对外动作：开 / 关 / 切换。
 *
 * 桌面快捷方式、快捷设置磁贴、Tasker / 三星「日常程序」全都汇聚到这一个入口，
 * 保证「无论从哪触发，行为一致」。
 *
 * 供外部调用（Tasker 等）的**推荐**是广播（不进任务栈，不把用户 App 挤到后台）：
 * ```
 * action: dev.recko.foldtouchpad.action.TOGGLE   (或 START / STOP)
 * component: dev.recko.foldtouchpad/.ControlReceiver
 * ```
 * 旧的无界面 Activity 入口 `.ControlActivity` 仍然可用（桌面长按快捷方式走它）。
 */
object OverlayControl {

    const val ACTION_START = "dev.recko.foldtouchpad.action.START"
    const val ACTION_STOP = "dev.recko.foldtouchpad.action.STOP"
    const val ACTION_TOGGLE = "dev.recko.foldtouchpad.action.TOGGLE"

    /**
     * 启动浮层。
     *
     * Android 12+ 禁止后台应用拉起前台服务（`ForegroundServiceStartNotAllowedException`），
     * 而 Tasker 发广播时我们通常就在后台，所以这里必须兜底：
     * 失败就拉起无界面的 [ControlActivity]（它有可见窗口，前台起服务合法，起完立刻结束）。
     */
    fun start(context: Context) {
        val intent = Intent(context, PointerOverlayService::class.java).apply {
            action = PointerOverlayService.ACTION_START
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: RuntimeException) {
            // ForegroundServiceStartNotAllowedException 是 API 31+ 才有的子类，按父类兜住，
            // 顺带覆盖个别 ROM 抛出的 IllegalStateException。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                // 首选：借 shell uid 起服务（不碰任务栈，用户 App 不会被挤到后台）
                val viaShell = ShizukuShell.exec(
                    context,
                    "am start-foreground-service -n " +
                        "${context.packageName}/${PointerOverlayService::class.java.name} " +
                        "-a ${PointerOverlayService.ACTION_START}",
                )
                if (!viaShell) launchControlActivity(context, PointerOverlayService.ACTION_START)
            } else {
                // 其它运行时异常（比如服务类找不到）直接抛出，让调用方能看见
                if (!launchControlActivity(context, PointerOverlayService.ACTION_START)) throw e
            }
        }
    }

    private fun launchControlActivity(context: Context, action: String): Boolean = try {
        context.startActivity(
            Intent(context, ControlActivity::class.java).apply {
                this.action = action
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        true
    } catch (e: RuntimeException) {
        false
    }

    fun stop(context: Context) {
        context.startService(
            Intent(context, PointerOverlayService::class.java).apply {
                action = PointerOverlayService.ACTION_STOP
            }
        )
    }

    fun toggle(context: Context) {
        if (PointerOverlayService.isRunning.get()) stop(context) else start(context)
    }

    /** 分派一条 action，返回给人看的动作名。 */
    fun handle(context: Context, action: String?): String = when (action) {
        ACTION_START -> {
            start(context)
            "已启动"
        }

        ACTION_STOP -> {
            stop(context)
            "已停止"
        }

        else -> {
            toggle(context)
            if (PointerOverlayService.isRunning.get()) "已启动" else "已停止"
        }
    }
}
