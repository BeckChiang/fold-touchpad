package dev.recko.foldtouchpad

import android.app.Activity
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.recko.foldtouchpad.core.ITouchInjector
import dev.recko.foldtouchpad.core.PointerKernel
import dev.recko.foldtouchpad.core.TouchInjectorService
import rikka.shizuku.Shizuku
import rikka.shizuku.Shizuku.UserServiceArgs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P1 注入内核的测试台。
 *
 * 上半屏：真正的可滚动列表 —— 用来验证滚轮（ACTION_SCROLL）能不能滚。
 * 下半屏：一块「虚拟触控板」—— 手指在上面滑动，光标在整块屏幕上等比移动；
 *         轻点 = 单击指针位置；按住 400ms 后拖动 = 主键拖拽。
 * 顶部：实时读数（uid / 入口 / 坐标 / 注入次数 / 合帧 / 单次注入耗时）。
 *
 * 这个页面的唯一目的，是把 [PointerKernel] 的每条行为都变成肉眼可见的事实。
 */
class P1Activity : Activity() {

    private var injector: ITouchInjector? = null
    private var bound = false

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var pad: PadView
    private lateinit var targetView: Button
    private lateinit var kernel: PointerKernel
    private var targetHits = 0

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val ui = Handler(android.os.Looper.getMainLooper())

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
            runOnUiThread {
                log("UserService 已连接，远端 uid=$uid（2000 = shell）")
                refreshStatus()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            injector = null
            bound = false
            kernel.stop()
            runOnUiThread {
                log("UserService 已断开，内核已停")
                refreshStatus()
            }
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread {
            injector = null
            bound = false
            kernel.stop()
            log("Shizuku binder 断开，内核已停")
            refreshStatus()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { log("Shizuku binder 就绪") ; refreshStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val metrics = windowManager.currentWindowMetrics.bounds
        val screenW = metrics.width()
        val screenH = metrics.height()

        kernel = PointerKernel(backend = InjectorBackend(), screenSize = { intArrayOf(screenW, screenH) })

        setContentView(buildUi())
        pad.screenSize = screenW to screenH

        Shizuku.addBinderReceivedListener(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)

        refreshStatus()
        log("P1 测试台启动。先授权 + 绑定，再启动内核。")

        ui.post(object : Runnable {
            override fun run() {
                refreshStatus()
                ui.postDelayed(this, 300)
            }
        })
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        kernel.release()
        if (bound) runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        super.onDestroy()
    }

    // ---------------- 后端 ----------------

    private inner class InjectorBackend : PointerKernel.Backend {
        override fun hoverEnter(x: Float, y: Float) = call("hoverEnter") { it.hoverEnter(x, y); true }
        override fun hoverMove(x: Float, y: Float) = call("hoverMove") { it.hoverMove(x, y); true }
        override fun hoverExit(x: Float, y: Float) = call("hoverExit") { it.hoverExit(x, y); true }
        override fun down(x: Float, y: Float) = call("pointerDown") { it.pointerDown(x, y); true }
        override fun move(x: Float, y: Float) = call("pointerMove") { it.pointerMove(x, y); true }
        override fun up(x: Float, y: Float) = call("pointerUp") { it.pointerUp(x, y); true }
        override fun cancel(x: Float, y: Float) = call("pointerCancel") { it.pointerCancel(x, y); true }
        override fun click(x: Float, y: Float) = call("click") { it.click(x, y); true }
        override fun rightClick(x: Float, y: Float) = call("rightClick") { it.rightClick(x, y); true }
        override fun wheel(x: Float, y: Float, v: Float, h: Float) =
            call("wheel") { it.wheel(x, y, v, h); true }

        private inline fun call(label: String, block: (ITouchInjector) -> Boolean): Boolean {
            val stub = injector ?: return false
            return try {
                block(stub)
            } catch (t: Throwable) {
                logThrottled("$label 异常: ${t.javaClass.simpleName}: ${t.message}")
                false
            }
        }
    }

    // ---------------- UI ----------------

    private fun buildUi(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        root.addView(TextView(this).apply {
            text = "折叠触控板 · P1 注入内核"
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
        })

        statusView = TextView(this).apply {
            textSize = 12f
            setPadding(0, dp(8), 0, dp(10))
        }
        root.addView(statusView)

        // 滚轮验证区
        root.addView(TextView(this).apply {
            text = "① 可滚动列表（验证滚轮）"
            textSize = 12f
            setPadding(0, 0, 0, dp(4))
        })
        val list = ScrollView(this).apply {
            addView(LinearLayout(this@P1Activity).apply {
                orientation = LinearLayout.VERTICAL
                repeat(40) { i ->
                    addView(TextView(this@P1Activity).apply {
                        text = "第 ${i + 1} 行 · 注入滚轮时这里应该滚动"
                        textSize = 14f
                        setPadding(dp(8), dp(10), dp(8), dp(10))
                    })
                }
            })
        }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(120)))

        // 注入目标：证明「单击真的落在指定坐标的控件上」
        targetView = Button(this).apply {
            text = "注入目标按钮（被注入单击时应 +1）"
            setOnClickListener {
                targetHits++
                log("目标按钮被点，累计 $targetHits 次")
                refreshStatus()
            }
        }
        root.addView(
            targetView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(8) }
        )

        // 触摸板
        root.addView(TextView(this).apply {
            text = "② 虚拟触控板（滑动移动光标 · 轻点单击 · 按住 400ms 拖动）"
            textSize = 12f
            setPadding(0, dp(10), 0, dp(4))
        })
        pad = PadView()
        root.addView(pad, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 控制按钮
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("启动") { startKernel() }, weight())
        row.addView(button("停止") { kernel.stop(); log("内核已停"); refreshStatus() }, weight())
        row.addView(button("回中心") { kernel.center(); refreshStatus() }, weight())
        row.addView(button("加速度") {
            kernel.accelEnabled = !kernel.accelEnabled
            log("加速度 ${if (kernel.accelEnabled) "开" else "关"}")
            refreshStatus()
        }, weight())
        root.addView(row)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(button("滚轮 +3") { kernel.wheel(3f); log("wheel +3") }, weight())
        row2.addView(button("滚轮 -3") { kernel.wheel(-3f); log("wheel -3") }, weight())
        row2.addView(button("单击") { kernel.tap(); log("tap") }, weight())
        root.addView(row2)

        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(button("瞄准目标") {
            val loc = IntArray(2)
            targetView.getLocationOnScreen(loc)
            kernel.moveTo(loc[0] + targetView.width / 2f, loc[1] + targetView.height / 2f)
            log("光标瞄准目标 (${kernel.x.toInt()}, ${kernel.y.toInt()})")
        }, weight())
        row3.addView(button("瞄准列表") {
            kernel.moveTo(resources.displayMetrics.widthPixels / 2f, dp(240).toFloat())
            log("光标瞄准列表 (${kernel.x.toInt()}, ${kernel.y.toInt()})")
        }, weight())
        row3.addView(button("诊断") { queryStatus() }, weight())
        row3.addView(button("打开 Shizuku") {
            val intent = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (intent == null) log("没装 Shizuku") else startActivity(intent)
        }, weight())
        row3.addView(button("清日志") { logView.text = "" }, weight())
        root.addView(row3)

        logView = TextView(this).apply {
            textSize = 11f
            setTextIsSelectable(true)
        }
        root.addView(logView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(92)))

        return root
    }

    private fun weight() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    private fun button(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    // ---------------- 触摸板 ----------------

    private inner class PadView : View(this) {

        var screenSize: Pair<Int, Int> = 2256 to 2504

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A73E8.toInt() }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF444444.toInt()
            textSize = 26f
        }

        private var lastX = 0f
        private var lastY = 0f
        private var downAt = 0L
        private var moved = 0f
        private var dragging = false
        private var scrubbing = false

        private val longPress = Runnable {
            if (!dragging && kernel.running) {
                dragging = true
                kernel.beginDrag()
                log("进入拖拽")
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRoundRect(
                dp(2).toFloat(), dp(2).toFloat(),
                width - dp(2).toFloat(), height - dp(2).toFloat(),
                dp(14).toFloat(), dp(14).toFloat(), paint.apply { style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat() }
            )
            paint.style = Paint.Style.FILL
            canvas.drawText(
                if (kernel.running) "在此滑动" else "内核未启动",
                dp(18).toFloat(), height / 2f, text
            )
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            // 注入回来的鼠标事件会打到这块板上；必须滤掉，否则 单击→注入→再单击 会自我循环
            if (event.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x
                    lastY = event.y
                    downAt = System.currentTimeMillis()
                    moved = 0f
                    dragging = false
                    scrubbing = false
                    postDelayed(longPress, 400)
                    return true
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    removeCallbacks(longPress)
                    scrubbing = true
                    lastY = event.getY(0)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (scrubbing) {
                        val y = event.getY(0)
                        val dy = y - lastY
                        lastY = y
                        if (kotlin.math.abs(dy) > 6f) kernel.wheel(-dy / 40f)
                        return true
                    }
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    moved += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                    if (moved > dp(8)) removeCallbacks(longPress)
                    kernel.pushDelta(dx, dy)
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress)
                    if (dragging) {
                        dragging = false
                        kernel.endDrag()
                        log("结束拖拽")
                    } else if (!scrubbing && moved < dp(8) && System.currentTimeMillis() - downAt < 400) {
                        kernel.tap()
                        log("轻点 → 单击 (${kernel.x.toInt()}, ${kernel.y.toInt()})")
                    }
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) {
                        dragging = false
                        kernel.endDrag()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    // ---------------- Shizuku ----------------

    private fun requestShizuku(): Boolean {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            log("Shizuku 没在运行")
            return false
        }
        val granted = runCatching { Shizuku.checkSelfPermission() }
            .getOrDefault(PackageManager.PERMISSION_DENIED) == PackageManager.PERMISSION_GRANTED
        if (granted) return true
        runCatching { Shizuku.requestPermission(1001) }
        log("已弹出授权请求，请在弹出的窗口里允许")
        return false
    }

    private fun startKernel() {
        if (injector == null) {
            if (!requestShizuku()) {
                log("先授权，再点一次「启动」自动绑定")
                return
            }
            runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
                .onSuccess { log("正在绑定 UserService…连上后再点「启动」") }
                .onFailure { log("绑定失败: $it") }
            return
        }
        if (!kernel.running) {
            kernel.start()
            log("内核已启动，起点 (${kernel.x.toInt()}, ${kernel.y.toInt()})")
        }
        refreshStatus()
    }

    private fun queryStatus() {
        val stub = injector ?: run { log("注入服务未绑定"); return }
        Thread {
            val s = runCatching { stub.status() }.getOrElse { "异常: $it" }
            runOnUiThread { log("注入端: $s") }
        }.start()
    }

    // ---------------- 观察注入是否真的到达 ----------------

    @Volatile
    private var hoverReceived = 0
    private var lastHoverLogAt = 0L

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val mouse = ev.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE
        if (mouse && (ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE)
        ) {
            hoverReceived++
            val now = System.currentTimeMillis()
            if (now - lastHoverLogAt > 400) {
                lastHoverLogAt = now
                log("收到注入 hover (${ev.x.toInt()}, ${ev.y.toInt()}) 累计 $hoverReceived")
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    // ---------------- 读数与日志 ----------------

    private fun refreshStatus() {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = running && runCatching { Shizuku.checkSelfPermission() }
            .getOrDefault(PackageManager.PERMISSION_DENIED) == PackageManager.PERMISSION_GRANTED
        statusView.text = buildString {
            append("Shizuku ").append(if (running) "运行中" else "未运行")
            append(" · 授权 ").append(if (granted) "有" else "无")
            append(" · 注入器 ").append(if (bound) "已绑定" else "未绑定")
            append(" · 内核 ").append(if (kernel.running) "运行" else "停止")
            append(" · 加速度 ").append(if (kernel.accelEnabled) "开" else "关")
            append('\n').append(apiLine())
            append('\n').append(kernel.stats())
            append("  收到hover $hoverReceived")
            append("  目标被点 $targetHits")
        }
    }

    /** Shizuku 侧的版本读数：用来判断「UI 列不出应用」是不是服务端版本落后 */
    private fun apiLine(): String = runCatching {
        "Shizuku api=${Shizuku.getVersion()} latest=${Shizuku.getLatestServiceVersion()} patch=${Shizuku.getServerPatchVersion()}"
    }.getOrElse { "Shizuku 版本读取失败" }

    companion object {
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }

    private var lastLogAt = 0L

    private fun log(message: String) {
        android.util.Log.i("FTP", message)
        if (logView.lineCount > 80) logView.text = ""
        logView.append("${timeFormat.format(Date())}  $message\n")
    }

    private fun logThrottled(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastLogAt < 500) return
        lastLogAt = now
        runOnUiThread { log(message) }
    }
}
