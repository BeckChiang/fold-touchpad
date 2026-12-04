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
        val action = intent?.action ?: OverlayControl.ACTION_TOGGLE
        val result = OverlayControl.handle(this, action)
        Toast.makeText(this, "触控板：$result", Toast.LENGTH_SHORT).show()
        finishAndRemoveTask()
    }
}
