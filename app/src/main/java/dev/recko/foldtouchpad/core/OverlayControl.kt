package dev.recko.foldtouchpad.core

import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 浮层触控板的三条对外动作：开 / 关 / 切换。
 *
 * 桌面快捷方式、快捷设置磁贴、Tasker / 三星「日常程序」全都汇聚到这一个入口，
 * 保证「无论从哪触发，行为一致」。
 *
 * 供外部调用（Tasker 等）的显式 Intent：
 * ```
 * action: dev.recko.foldtouchpad.action.TOGGLE   (或 START / STOP)
 * component: dev.recko.foldtouchpad/.ControlActivity
 * ```
 * 也可以直接对 .core.PointerOverlayService 发 START / STOP，效果一样。
 */
object OverlayControl {

    const val ACTION_START = "dev.recko.foldtouchpad.action.START"
    const val ACTION_STOP = "dev.recko.foldtouchpad.action.STOP"
    const val ACTION_TOGGLE = "dev.recko.foldtouchpad.action.TOGGLE"

    fun start(context: Context) {
        val intent = Intent(context, PointerOverlayService::class.java).apply {
            action = PointerOverlayService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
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
