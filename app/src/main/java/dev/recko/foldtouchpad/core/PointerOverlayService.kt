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
import android.widget.LinearLayout
import android.view.View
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
class PointerOverlayService : Service(), PadView.Listener, JoystickView.Listener, ScrollRailView.Listener {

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
    private var joyView: JoystickView? = null
    private var railView: ScrollRailView? = null

    /** 摇杆容器只建一次，重复 start / 改参数时复用，避免 addView 到未挂载的容器 */
    private var joyHost: LinearLayout? = null

    /** 当前显示中的模式，用来判断要不要换窗口 */
    private var shownMode: String? = null

    /** 注入放到独立线程上：在 onTouchEvent 里同步注入会打断正在进行的触摸序列 */
    private var injectThread: android.os.HandlerThread? = null
    private var injectHandler: android.os.Handler? = null
    private var cursorView: CursorLayerView? = null
    private var padParams: WindowManager.LayoutParams? = null
    /** 当前挂在窗口上的那块板（触控板或摇杆）。 */
    private var padHost: View? = null

    /** 摇杆推杆速度（归一化 -1..1），每帧换算成位移喂给内核。 */
    private var joyVx = 0f
    private var joyVy = 0f

    /** 输入法弹出时把板子「最小化」：窗口留着但不可见、不可触摸。 */
    private var imeMinimized = false
    /** 通知栏展开时临时让位，避免和下拉手势/通知点击抢事件。 */
    private var shadeGuard = false
    private var lastSystemPollAt = 0L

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
            .version(6)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { ITouchInjector.Stub.asInterface(it) }
            injector = stub
            bound = stub != null
            val uid = runCatching { stub?.ping() }.getOrDefault(-1)
            targetInject = runCatching { stub?.supportsTarget() == true }.getOrDefault(false)
            log("UserService 已连接，远端 uid=$uid，定向注入=${if (targetInject) "可用" else "回退让位"}")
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
        ensureInjectThread()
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
        injectThread?.quitSafely()
        injectThread = null
        injectHandler = null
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
        // 换模式（摇杆 <-> 触控板）时窗口内容完全不同，必须摘掉重建，不能 updateViewLayout
        if (shownMode != null && shownMode != profile.mode) {
            padHost?.let { runCatching { windowManager.removeView(it) } }
            padHost = null
            padParams = null
            joyHost = null
            log("切换操作模式：${if (profile.isJoystick) "摇杆" else "触控板"}")
        }
        shownMode = profile.mode
        val metrics = windowManager.currentWindowMetrics.bounds
        val screenW = metrics.width()
        val screenH = metrics.height()
        val density = resources.displayMetrics.density

        val padW: Int
        val padH: Int
        if (profile.isJoystick) {
            // 摇杆：小圆 168dp + 左边一条 26dp 滚动条，整体仍然很省地方
            val size = (168 * density).toInt().coerceAtMost((screenW * 0.45f).toInt())
            val railW = (26 * density).toInt()
            val gapW = (8 * density).toInt()
            padW = railW + gapW + size
            padH = size
            if (joyView == null) {
                joyView = JoystickView(this).apply {
                    listener = this@PointerOverlayService
                    deadZone = profile.deadZone
                }
            }
            if (railView == null) {
                railView = ScrollRailView(this).apply { listener = this@PointerOverlayService }
            }
            val host = joyHost ?: LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                railView?.let { addView(it, LinearLayout.LayoutParams(railW, size).apply { marginEnd = gapW }) }
                joyView?.let { addView(it, LinearLayout.LayoutParams(size, size)) }
            }.also { joyHost = it }
            // 尺寸随屏幕/参数变化时同步子 view 的 LayoutParams
            railView?.layoutParams = LinearLayout.LayoutParams(railW, size).apply { marginEnd = gapW }
            joyView?.layoutParams = LinearLayout.LayoutParams(size, size)
            joyView?.deadZone = profile.deadZone
            padHost = host
        } else {
            padW = (screenW * widthRatio).toInt()
            padH = (screenH * heightRatio).toInt()
            if (padView == null) {
                padView = PadView(this).apply {
                    this.scale = scale
                    listener = this@PointerOverlayService
                }
            }
            padView?.scale = scale
            joyView?.deadZone = profile.deadZone
            padHost = padView
        }

        if (cursorView == null) {
            cursorView = CursorLayerView(this).apply { style = profile.cursorStyle() }
        } else {
            cursorView?.style = profile.cursorStyle()
        }

        // 右手布局：贴右下角；否则水平居中。
        val gravity = if (profile.rightAligned) {
            Gravity.BOTTOM or Gravity.END
        } else {
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        // 摇杆贴太边不好按，整体往左挪一点；触控板保持小边距
        val marginPx = ((if (profile.isJoystick) 60 else 12) * density).toInt()

        if (padHost?.isAttachedToWindow == true) {
            // 已经在显示：只调整尺寸/位置，绝不重复 addView
            padParams?.let {
                it.gravity = gravity
                it.width = padW
                it.height = padH
                it.x = if (profile.rightAligned) marginPx else 0
                it.y = (bottomDp * density).toInt()
                runCatching { windowManager.updateViewLayout(padHost!!, it) }
            }
            refreshPadRect(screenW, screenH, padW, padH)
            return
        }

        if (padParams == null) {
            padParams = WindowManager.LayoutParams().apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.TRANSLUCENT
                // 每次都从干净状态起：只保留「不抢焦点」，触摸能力由触摸性决定
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                this.gravity = gravity
                width = padW
                height = padH
                x = if (profile.rightAligned) marginPx else 0
                y = (bottomDp * density).toInt()
                title = if (profile.isJoystick) "touchpad-joystick" else "touchpad-pad"
            }
            padHost?.let { windowManager.addView(it, padParams) }
        } else {
            padParams!!.apply {
                // 清掉可能残留的 NOT_TOUCHABLE（切换模式 / 从让位状态回来时尤其重要）
                flags = (flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) and
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                this.gravity = gravity
                width = padW
                height = padH
                x = if (profile.rightAligned) marginPx else 0
                y = (bottomDp * density).toInt()
            }
            padHost?.let { windowManager.updateViewLayout(it, padParams) }
        }
        refreshPadRect(screenW, screenH, padW, padH)

        if (cursorView?.isAttachedToWindow != true) {
            val cursorParams = WindowManager.LayoutParams().apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.TRANSLUCENT
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                this.gravity = Gravity.TOP or Gravity.START
                width = screenW
                height = screenH
                x = 0
                y = 0
                title = "touchpad-cursor"
            }
            windowManager.addView(cursorView, cursorParams)
        }

        val modeText = if (profile.isJoystick) "摇杆" else "触控板"
        log(
            "浮层已显示（${PadProfile.labelFor(profileKey)}配置·$modeText）：板 ${padW}×${padH}，" +
                "底部 ${bottomDp.toInt()}dp，放大 ${scale}×，惯性 ${profile.inertia}×，" +
                if (profile.rightAligned) "右下角" else "居中"
        )
    }

    private fun refreshPadRect(sw: Int, sh: Int, w: Int, h: Int) {
        val lp = padParams ?: return
        val left = if (profile.rightAligned) sw - w - lp.x else (sw - w) / 2
        val top = sh - h - lp.y
        padRect.set(left, top, left + w, top + h)
    }

    /** 输入法弹出 / 通知栏展开时把板子藏起来（窗口还在，只是不显示不接收触摸）。 */
    private fun setPadMinimized(minimized: Boolean) {
        if (imeMinimized == minimized) return
        imeMinimized = minimized
        val host = padHost ?: return
        host.visibility = if (minimized) View.GONE else View.VISIBLE
        val lp = padParams ?: return
        lp.flags = if (minimized) {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        runCatching { windowManager.updateViewLayout(host, lp) }
        log(if (minimized) "输入法弹出，触控板已最小化" else "输入法收起，触控板已恢复")
    }

    /** 通知栏展开时只让位（不隐藏），收起来立刻恢复。 */
    private fun setShadeGuard(on: Boolean) {
        if (shadeGuard == on) return
        shadeGuard = on
        if (profile.isJoystick) {
            // 摇杆尺寸小、压在通知栏上也不挡内容，保持可触摸才能继续移光标
            return
        }
        val host = padHost ?: return
        val lp = padParams ?: return
        if (imeMinimized) return
        lp.flags = if (on) {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        runCatching { windowManager.updateViewLayout(host, lp) }
        log(if (on) "通知栏展开，触控板暂时让位" else "通知栏收起，触控板已恢复")
    }

    // 注入目标：把事件直接投给前台 App 的 uid，事件就不会落到我们自己的覆盖窗上，
    // 也就不需要再翻窗口 flags（翻 flags 会打断正在进行的触摸序列，滚动会断流）。
    /** UserService 是否支持 injectInputEventToTarget（支持就不再翻窗口 flags） */
    private var targetInject = false

    private var cachedTargetUid = -1
    private var cachedTargetAt = 0L

    private fun ensureInjectThread() {
        if (injectHandler == null) {
            val t = android.os.HandlerThread("pad-inject")
            t.start()
            injectThread = t
            injectHandler = android.os.Handler(t.looper)
        }
    }

    private fun targetUid(): Int {
        val now = SystemClock.uptimeMillis()
        if (now - cachedTargetAt < 800L) return cachedTargetUid
        cachedTargetAt = now
        cachedTargetUid = try {
            val pkg = AutoSwitch.foregroundPackage(this)
            when {
                pkg == null -> -1
                pkg == packageName -> android.os.Process.myUid()
                else -> packageManager.getApplicationInfo(pkg, 0).uid
            }
        } catch (t: Throwable) {
            -1
        }
        return cachedTargetUid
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
        val view = padHost ?: return
        lp.flags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        runCatching { windowManager.updateViewLayout(view, lp) }
    }

    private fun removeOverlays() {
        padHost?.let { runCatching { windowManager.removeView(it) } }
        cursorView?.let { runCatching { windowManager.removeView(it) } }
        padView = null
        joyView = null
        railView = null
        padHost = null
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
                    cursor.dragging = kernel.dragging
                    val idle = SystemClock.elapsedRealtime() - lastActivityAt
                    idleAlpha = if (idle > 3000L) 0.25f else 1f
                    cursor.contentAlpha = idleAlpha
                    // 摇杆是「速度映射」：每帧把归一化推杆量换算成屏幕位移喂给内核
                    if (joyVx != 0f || joyVy != 0f) {
                        // 满偏 ≈ 4200px/s（16ms 一帧约 70px），再乘用户可调的放大倍数
                        val speed = 16f * (profile.scale / 2.4f)
                        kernel.pushDelta(joyVx * speed, joyVy * speed)
                        lastActivityAt = SystemClock.elapsedRealtime()
                    }
                } else {
                    cursor.hide()
                }
                pollSystemState()
                ui.postDelayed(this, 16L)
            }
        }.also { ui.post(it) }
    }

    /** 每 700ms 问一次系统状态（输入法、通知栏），避免每帧都走 binder。 */
    private fun pollSystemState() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSystemPollAt < 700L) return
        lastSystemPollAt = now

        val insets = runCatching {
            windowManager.currentWindowMetrics.windowInsets
        }.getOrNull()
        val imeOpen = insets?.isVisible(android.view.WindowInsets.Type.ime()) ?: false
        setPadMinimized(imeOpen)

        if (!imeOpen) {
            val expanded = runCatching { injector?.shadeExpanded() }.getOrNull() ?: false
            setShadeGuard(expanded)
        }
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

    // ---------------- JoystickView.Listener ----------------

    override fun onVelocity(vx: Float, vy: Float) {
        joyVx = vx
        joyVy = vy
        lastActivityAt = SystemClock.elapsedRealtime()
    }

    override fun onStop() {
        joyVx = 0f
        joyVy = 0f
    }

    override fun onKnobMove(dx: Float, dy: Float) {
        // 跟手：旋钮的即时位移直接推动光标，不等速度累积
        kernel.pushDelta(dx, dy)
        lastActivityAt = SystemClock.elapsedRealtime()
    }

    override fun onJoyDragStart() {
        // 和触控板一致：长按 = 按住拖动，抬起才结束
        kernel.beginDrag()
        joyView?.setDragging(true)
        log("拖拽开始（摇杆长按）")
    }

    override fun onJoyDragEnd() {
        kernel.endDrag()
        joyView?.setDragging(false)
        log("拖拽结束（摇杆松手）")
    }

    /** 手指位移像素累计到一「格」才发一次滚轮事件；正数 = 手指向下 = 内容向下。 */
    private var scrollRest = 0f
    private val scrollStepPx = 22f

    // ---------------- 摇杆旁的滚动条 ----------------

    override fun onRailScroll(dy: Float) {
        scrollRest += dy
        val step = scrollStepPx
        if (scrollRest <= -step || scrollRest >= step) {
            val dir = if (scrollRest >= step) 1f else -1f
            var count = 0
            while ((if (dir > 0) scrollRest >= step else scrollRest <= -step) && count < 24) {
                scrollRest -= dir * step
                count++
            }
            val x = kernel.x
            val y = kernel.y
            injectHandler?.post {
                repeat(count) { kernel.wheel(dir) }
            }
            log("滚动 $count 格（轨道）@(${x.toInt()}, ${y.toInt()})")
        }
    }

    override fun onRailStop() = Unit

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
                if (targetInject) {
                    // 定向投递：事件直接给前台 App，覆盖窗收不到，触摸序列不会被打断
                    stub.setTargetUid(targetUid())
                    block(stub)
                } else {
                    bypassPad(x, y) { block(stub) }
                }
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
