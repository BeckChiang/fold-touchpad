package dev.recko.foldtouchpad.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.recko.foldtouchpad.MainActivity

/**
 * 自动启停的看守者：只在「自动模式」开启时存在。
 *
 * 每 2 秒问一次「现在前台是哪个 App」，命中白名单就开浮层、离开白名单就关浮层。
 * 这是整个 App 里唯一的常驻后台组件，且必须由用户显式打开自动模式才启动。
 */
class AutoWatchService : Service() {

    companion object {
        const val CHANNEL_ID = "touchpad-auto"
        const val NOTIFICATION_ID = 7302
        const val ACTION_START = "dev.recko.foldtouchpad.action.AUTO_START"
        const val ACTION_STOP = "dev.recko.foldtouchpad.action.AUTO_STOP"
        private const val INTERVAL_MS = 2_000L

        @Volatile
        var isRunning = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, AutoWatchService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, AutoWatchService::class.java).apply { action = ACTION_STOP }
            )
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastTarget: String? = null

    private val tick = object : Runnable {
        override fun run() {
            poll()
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("等待目标 App…"))
        handler.postDelayed(tick, 500L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun poll() {
        if (!AutoSwitch.enabled(this)) {
            stopSelf()
            return
        }
        val target = AutoSwitch.foregroundPackage(this) ?: return
        if (target != lastTarget) {
            lastTarget = target
            val names = AutoSwitch.packages(this)
            val hit = target in names
            val status = if (hit) "命中 $target" else "离开白名单"
            notify(buildNotification("自动模式：$status"))
        }
        val want = AutoSwitch.shouldRunFor(this) ?: return
        val running = PointerOverlayService.isRunning.get()
        if (want && !running) {
            OverlayControl.start(this)
        } else if (!want && running) {
            OverlayControl.stop(this)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "自动启停", NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, AutoWatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("折叠触控板 · 自动模式")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "关闭自动模式", stop).build())
            .build()
    }

    private fun notify(notification: Notification) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification)
    }
}
