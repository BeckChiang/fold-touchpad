package dev.recko.foldtouchpad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.recko.foldtouchpad.core.OverlayControl

/**
 * 外部调用（Tasker / 三星 Routines / 自己的快捷方式）的**无界面**入口。
 *
 * 为什么不复用 [ControlActivity]：拉起 Activity 会把我们的任务栈顶到前面，
 * 把用户正在用的 App 挤到后台，观感上就像「开了触控板，别的程序被关了」。
 * 广播不进任务栈，所以 Tasker 这类自动化走这里。
 *
 * Tasker：杂项 → 发送广播，action 填下面三个之一即可。
 */
class ControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in setOf(
                OverlayControl.ACTION_START,
                OverlayControl.ACTION_STOP,
                OverlayControl.ACTION_TOGGLE,
            )
        ) return
        try {
            OverlayControl.handle(context, action)
        } catch (e: RuntimeException) {
            android.util.Log.w("FTP", "广播处理失败: ${e.javaClass.simpleName}", e)
        }
    }
}
