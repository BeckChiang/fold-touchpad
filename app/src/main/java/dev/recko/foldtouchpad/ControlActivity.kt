package dev.recko.foldtouchpad

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import dev.recko.foldtouchpad.core.OverlayControl

/**
 * 只做动作、不显示界面的 Activity。
 *
 * 存在的理由：桌面快捷方式、Tasker、三星「日常程序」都只能通过 Intent 触发，
 * 而 Intent 需要一个可导出的组件承接。窗口是透明的、且不进最近任务，用户感觉不到它。
 *
 * ```
 * am start -a dev.recko.foldtouchpad.action.TOGGLE -n dev.recko.foldtouchpad/.ControlActivity
 * ```
 */
class ControlActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.util.Log.i(
            "FTP",
            "ControlActivity 被拉起 action=${intent?.action} flags=${intent?.flags} " +
                "cmp=${intent?.component?.flattenToShortString()} referrer=${referrer}"
        )
        // Theme.NoDisplay 要求在任何绘制之前结束，否则会抛 IllegalStateException；
        // 同时这样它不会抢走当前 App 的前台，避免「一开关就把正在用的软件关掉」的观感。
        finishAndRemoveTask()
        val action = intent?.action ?: OverlayControl.ACTION_TOGGLE
        val result = OverlayControl.handle(applicationContext, action)
        Toast.makeText(applicationContext, "触控板：$result", Toast.LENGTH_SHORT).show()
    }
}
