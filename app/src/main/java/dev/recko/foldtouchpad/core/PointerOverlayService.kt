package dev.recko.foldtouchpad.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import dev.recko.foldtouchpad.BuildConfig
import dev.recko.foldtouchpad.P2Activity
import rikka.shizuku.Shizuku
import rikka.shizuku.Shizuku.UserServiceArgs
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * P2 浮层服务：把注入内核接到「真触控板浮层」上。
 *
 * 两层窗口叠在其他 App 之上：
 * 1. 触发层 [PadView]（可触摸）——手指在这里滑动，事件被吃掉，不会漏给下层。
 * 2. 光标层 [CursorLayerView]（`FLAG_NOT_TOUCHABLE`）——只负责画光标，全屏铺。
 *
 * 注入本身仍然发生在 Shizuku UserService（shell uid 2000），本服务只算坐标、发 binder 指令。
 * 触摸区位置/尺寸/透明度用 [Extra] 传进来，方便后续做预设。
 */
class PointerOverlayService : Service(), PadView.Listener {

    companion object {
        private const val TAG = "FTP"
        private const val CHANNEL_ID = "touchpad"
        private const val NOTIF_ID = 0x7E01

        const val ACTION_START = "dev.recko.foldtouchpad.action.START"
        const val ACTION_STOP = "dev.recko.foldtouchpad.action.STOP"

        /** 触控板宽度占屏宽比例。 */
        const val EXTRA_WIDTH_RATIO = "width_ratio"

        /** 触控板高度占屏高比例。 */
        const val EXTRA_HEIGHT_RATIO = "height_ratio"

        /** 触控板离屏幕底部的距离（dp）。 */
        const val EXTRA_BOTTOM_DP = "bottom_dp"

        /** 触控板放大倍数。 */
        const val EXTRA_SCALE = "scale"

        val isRunning = java.util.concurrent.atomic.AtomicBoolean(false)
        private var instance: PointerOverlayService? = null

        fun statusText(): String = instance?.describe() ?: "浮层未运行"
    }

    private lateinit var windowManager: WindowManager
    private var padView: PadView? = null
    private var cursorView: CursorLayerView? = null
    private var padParams: WindowManager.LayoutParams? = null

    /** 触控板在屏幕上的实际矩形，用于判断「注入点是否会被自己的板子吃掉」 */
    private val padRect = Rect()

    /** 主线程 handler：改窗口 flags 必须回主线程 */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 让位计数：>0 表示当前板子处于 FLAG_NOT_TOUCHABLE 状态 */
    @Volatile
    private var padBypassCount = 0
    /** 当前屏参数（内屏/外屏各一份，启动时按屏宽取）。 */
    private var profile = PadProfile()
    private var profileKey = "inner"

    private var injector: ITouchInjector? = null
    private var bound = false
    private lateinit var kernel: PointerKernel

    private val ui = Handler(Looper.getMainLooper())
    private var idleAlpha = 1f
    private var lastActivityAt = 0L

    private val userServiceArgs: UserServiceArgs by lazy {
        UserServiceArgs(ComponentName(this, TouchInjectorService::class.java))
            .daemon(false)
            .processNameSuffix("inject")
            .debuggable(BuildConfig.DEBUG)
            .version(4)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { ITouchInjector.Stub.asInterface(it) }
            injector = stub
            bound = stub != null
            val uid = runCatching { stub?.ping() }.getOrDefault(-1)
            log("UserService 已连接，远端 uid=$uid")
            if (uid != 2000) log("警告：uid 不是 2000，注入会失败")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            injector = null
            bound = false
            kernel.stop()
            log("UserService 已断开，内核已停")
        }
    }

    private val binderDead = Shizuku.OnBinderDeadListener {
        injector = null
        bound = false
        kernel.stop()
        log("Shizuku binder 断开")
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { log("Shizuku binder 就绪") }

    fun describe(): String =
        if (!isRunning.get()) "浮层未运行"
        else "浮层运行 · uid=${if (bound) 2000 else "未连接"} · ${kernel.stats()}"

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = windowManager.currentWindowMetrics.bounds
        kernel = PointerKernel(
            backend = InjectorBackend(),
            screenSize = { intArrayOf(metrics.width(), metrics.height()) },
        )
        Shizuku.addBinderReceivedListener(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIF_ID, buildNotification())

        if (!Settings.canDrawOverlays(this)) {
            log("缺少悬浮窗权限，无法显示触控板")
            Toast.makeText(this, "先授予「显示在其他应用上层」", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        val bounds = windowManager.currentWindowMetrics.bounds
        profileKey = PadProfile.keyForScreenWidth(bounds.width())
        profile = PadProfile.load(this, profileKey)

        val widthRatio = intent?.getFloatExtra(EXTRA_WIDTH_RATIO, profile.widthRatio) ?: profile.widthRatio
        val heightRatio = intent?.getFloatExtra(EXTRA_HEIGHT_RATIO, profile.heightRatio) ?: profile.heightRatio
        val bottomDp = intent?.getFloatExtra(EXTRA_BOTTOM_DP, profile.bottomDp.toFloat()) ?: profile.bottomDp.toFloat()
        val scale = intent?.getFloatExtra(EXTRA_SCALE, profile.scale) ?: profile.scale

        showOverlays(widthRatio, heightRatio, bottomDp, scale)

        if (!bound && Shizuku.pingBinder()) {
            runCatching {
                if (Shizuku.isPreV11() || Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Shizuku.bindUserService(userServiceArgs, connection)
                } else {
                    log("Shizuku 未授权，先回 App 里点授权")
                }
            }.onFailure { log("绑定失败：${it.javaClass.simpleName}: ${it.message}") }
        }

        if (!kernel.running) {
            val metrics = windowManager.currentWindowMetrics.bounds
            kernel.start(metrics.width() / 2f, metrics.height() / 2f)
            isRunning.set(true)
            instance = this
        }
        startCursorTicker()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCursorTicker()
        runCatching { Shizuku.removeBinderReceivedListener(binderReceived) }
        runCatching { Shizuku.removeBinderDeadListener(binderDead) }
        if (bound) runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        bound = false
        injector = null
        kernel.stop()
        isRunning.set(false)
        instance = null
        removeOverlays()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- 浮层 ----------------

    private fun showOverlays(widthRatio: Float, heightRatio: Float, bottomDp: Float, scale: Float) {
        val metrics = windowManager.currentWindowMetrics.bounds
        val screenW = metrics.width()
        val screenH = metrics.height()
        val density = resources.displayMetrics.density

        if (padView == null) {
            padView = PadView(this).apply {
                this.scale = scale
                listener = this@PointerOverlayService
            }
        }
        if (cursorView == null) {
            cursorView = CursorLayerView(this).apply {
                style = profile.cursorStyle()
            }
        }

        if (padParams == null) {
            padParams = WindowManager.LayoutParams().apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.TRANSLUCENT
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                width = (screenW * widthRatio).toInt()
                height = (screenH * heightRatio).toInt()
                x = 0
                y = (bottomDp * density).toInt()
                title = "touchpad-pad"
            }
            windowManager.addView(padView, padParams)
        } else {
            padParams!!.apply {
                width = (screenW * widthRatio).toInt()
                height = (screenH * heightRatio).toInt()
                y = (bottomDp * density).toInt()
            }
            windowManager.updateViewLayout(padView, padParams)
        }
        padView?.scale = scale
        refreshPadRect(screenW, screenH)

        if (cursorView?.isAttachedToWindow != true) {
            val cursorParams = WindowManager.LayoutParams().apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.TRANSLUCENT
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                gravity = Gravity.TOP or Gravity.START
                width = screenW
                height = screenH
                x = 0
                y = 0
                title = "touchpad-cursor"
            }
            windowManager.addView(cursorView, cursorParams)
        }
        log(
            "浮层已显示（${PadProfile.labelFor(profileKey)}配置）：板 ${(screenW * widthRatio).toInt()}×${(screenH * heightRatio).toInt()}，" +
                "底部 ${bottomDp.toInt()}dp，放大 ${scale}×，惯性 ${profile.inertia}×"
        )
    }

    private fun refreshPadRect(sw: Int, sh: Int) {
        val lp = padParams ?: return
        val w = lp.width
        val h = lp.height
        val left = (sw - w) / 2
        val top = sh - h - lp.y
        padRect.set(left, top, left + w, top + h)
    }

    private fun insidePad(x: Float, y: Float): Boolean =
        padRect.contains(x.toInt(), y.toInt())

    /**
     * 注入点落在自己板子上时，先把板子临时设成 FLAG_NOT_TOUCHABLE 再注入，
     * 否则鼠标事件会被板子的窗口吃掉（表现为「光标压到板上就点不动 / 滚不动」）。
     */
    private fun <T> bypassPad(x: Float, y: Float, block: () -> T): T {
        if (!padRect.contains(x.toInt(), y.toInt())) return block()
        padBypassCount++
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // 已经在主线程，直接同步改，别拿 latch 把自己锁住
            applyPadTouchable(false)
            return try {
                block()
            } finally {
                mainHandler.postDelayed({
                    padBypassCount--
                    if (padBypassCount <= 0) {
                        padBypassCount = 0
                        applyPadTouchable(true)
                    }
                }, 40)
            }
        }
        val latch = CountDownLatch(1)
        mainHandler.post {
            applyPadTouchable(false)
            latch.countDown()
        }
        latch.await(24, TimeUnit.MILLISECONDS)
        return try {
            block()
        } finally {
            // 等这一帧事件派发完再恢复，避免同一次注入被自己重新吃掉
            mainHandler.postDelayed({
                padBypassCount--
                if (padBypassCount <= 0) {
                    padBypassCount = 0
                    applyPadTouchable(true)
                }
            }, 40)
        }
    }

    private fun applyPadTouchable(touchable: Boolean) {
        val lp = padParams ?: return
        val view = padView ?: return
        lp.flags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        runCatching { windowManager.updateViewLayout(view, lp) }
    }

    private fun removeOverlays() {
        padView?.let { runCatching { windowManager.removeView(it) } }
        cursorView?.let { runCatching { windowManager.removeView(it) } }
        padView = null
        cursorView = null
        padParams = null
    }

    // ---------------- 光标同步 ----------------

    private var ticker: Runnable? = null

    private fun startCursorTicker() {
        if (ticker != null) return
        ticker = object : Runnable {
            override fun run() {
                val cursor = cursorView ?: return
                if (kernel.running) {
                    cursor.moveTo(kernel.x, kernel.y)
                    val idle = SystemClock.elapsedRealtime() - lastActivityAt
                    idleAlpha = if (idle > 3000L) 0.25f else 1f
                    cursor.contentAlpha = idleAlpha
                } else {
                    cursor.hide()
                }
                ui.postDelayed(this, 16L)
            }
        }.also { ui.post(it) }
    }

    private fun stopCursorTicker() {
        ticker?.let { ui.removeCallbacks(it) }
        ticker = null
    }

    // ---------------- PadView.Listener ----------------

    override fun onDelta(dx: Float, dy: Float) {
        stopFling()
        lastActivityAt = SystemClock.elapsedRealtime()
        kernel.pushDelta(dx, dy)
    }

    override fun onTap() {
        stopFling()
        lastActivityAt = SystemClock.elapsedRealtime()
        log("单击 (${kernel.x.toInt()}, ${kernel.y.toInt()})")
        kernel.tap()
    }

    override fun onDragStart() {
        stopFling()
        lastActivityAt = SystemClock.elapsedRealtime()
        log("拖拽开始")
        kernel.beginDrag()
    }

    override fun onDragEnd() {
        lastActivityAt = SystemClock.elapsedRealtime()
        log("拖拽结束")
        kernel.endDrag()
    }

    /** 手指位移像素累计到一「格」才发一次滚轮事件；正数 = 手指向下 = 内容向下。 */
    private var scrollRest = 0f
    private val scrollStepPx = 48f

    override fun onScroll(dy: Float) {
        lastActivityAt = SystemClock.elapsedRealtime()
        // dy = 手指位移（正=向下）。拖动语义：手指上滑 → 内容上移 → wheel(+1)
        scrollRest += -dy
        var steps = 0
        while (scrollRest >= scrollStepPx) {
            scrollRest -= scrollStepPx
            steps++
        }
        while (scrollRest <= -scrollStepPx) {
            scrollRest += scrollStepPx
            steps--
        }
        if (steps == 0) return
        repeat(kotlin.math.abs(steps)) {
            kernel.wheel(if (steps > 0) 1f else -1f)
        }
        log("滚动 $steps 格（手指 ${dy.toInt()}px）@(${kernel.x.toInt()}, ${kernel.y.toInt()})")
        startFling(steps)
    }

    // ---------------- 滚动惯性 ----------------

    /** 抬手后按惯性继续补发的剩余格数（可带小数，逐帧消耗）。 */
    private var flingLeft = 0f
    private var flingDir = 1f
    private var flingTick = 0

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (flingLeft <= 0.05f) {
                flingLeft = 0f
                return
            }
            val batch = if (flingLeft >= 1.5f) 2 else 1
            repeat(batch) { kernel.wheel(flingDir) }
            flingLeft -= batch
            flingTick++
            // 间隔逐帧变长 = 减速；首帧 18ms，按 1.12 递增，最长 90ms
            val delay = (18f * Math.pow(1.12, flingTick.toDouble())).toLong().coerceAtMost(90L)
            if (flingLeft > 0.05f) ui.postDelayed(this, delay)
        }
    }

    private fun startFling(steps: Int) {
        ui.removeCallbacks(flingRunnable)
        flingLeft = 0f
        flingTick = 0
        if (profile.inertia <= 0.05f) return
        flingDir = if (steps > 0) 1f else -1f
        flingLeft = kotlin.math.abs(steps) * profile.inertia
        if (flingLeft > 0.05f) log("惯性 +${"%.1f".format(flingLeft)} 格")
        ui.postDelayed(flingRunnable, 18L)
    }

    private fun stopFling() {
        flingLeft = 0f
        flingTick = 0
        ui.removeCallbacks(flingRunnable)
    }

    // ---------------- 注入后端 ----------------

    private inner class InjectorBackend : PointerKernel.Backend {
        // 光标压在自己板子上时不做 hover：那里没有别的东西可指，而且每帧翻窗口 flags 会拖慢主线程
        override fun hoverEnter(x: Float, y: Float) = if (insidePad(x, y)) true else call("hoverEnter", x, y) { it.hoverEnter(x, y); true }
        override fun hoverMove(x: Float, y: Float) = if (insidePad(x, y)) true else call("hoverMove", x, y) { it.hoverMove(x, y); true }
        override fun hoverExit(x: Float, y: Float) = call("hoverExit", x, y) { it.hoverExit(x, y); true }
        override fun down(x: Float, y: Float) = call("pointerDown", x, y) { it.pointerDown(x, y); true }
        override fun move(x: Float, y: Float) = call("pointerMove", x, y) { it.pointerMove(x, y); true }
        override fun up(x: Float, y: Float) = call("pointerUp", x, y) { it.pointerUp(x, y); true }
        override fun cancel(x: Float, y: Float) = call("pointerCancel", x, y) { it.pointerCancel(x, y); true }
        override fun click(x: Float, y: Float) = call("click", x, y) { it.click(x, y); true }
        override fun rightClick(x: Float, y: Float) = call("rightClick", x, y) { it.rightClick(x, y); true }
        override fun wheel(x: Float, y: Float, v: Float, h: Float) =
            call("wheel", x, y) { it.wheel(x, y, v, h); true }

        private fun call(label: String, x: Float, y: Float, block: (ITouchInjector) -> Boolean): Boolean {
            val stub = injector ?: return false
            return try {
                bypassPad(x, y) { block(stub) }
            } catch (t: Throwable) {
                log("$label 异常：${t.javaClass.simpleName}: ${t.message}")
                false
            }
        }
    }

    // ---------------- 通知 ----------------

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "虚拟触控板", NotificationManager.IMPORTANCE_LOW).apply {
                description = "运行期间常驻，停止后消失"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, P2Activity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, PointerOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("虚拟触控板运行中")
            .setContentText("主区：滑动移动光标 · 轻点点击 · 长按拖拽；右侧滚动带：单指上下滑")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "停止", stop).build())
            .setOngoing(true)
        return builder.build()
    }

    private fun log(message: String) {
        Log.i(TAG, message)
        P2Activity.broadcast(message)
    }
}
