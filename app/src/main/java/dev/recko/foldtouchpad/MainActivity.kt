package dev.recko.foldtouchpad

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.recko.foldtouchpad.core.ITouchInjector
import dev.recko.foldtouchpad.core.TouchInjectorService
import rikka.shizuku.Shizuku
import rikka.shizuku.Shizuku.UserServiceArgs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P0 尖刺：只验证一件事 —— shell uid 下能否把 SOURCE_MOUSE 事件注入进系统输入链路。
 *
 * 验收方式（不需要浮层权限）：
 *  1. 点「注入点击到测试目标」，若下方计数器 +1，说明注入的事件真的被 ViewRootImpl 分发到了本 Activity；
 *  2. 点「注入 hover」，日志区出现「收到 hover」，说明 generic motion 也通了。
 */
class MainActivity : Activity() {

    private var injector: ITouchInjector? = null
    private var bound = false
    private var clickCount = 0
    private var lastHoverLogAt = 0L

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var targetView: Button

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val userServiceArgs: UserServiceArgs by lazy {
        UserServiceArgs(ComponentName(this, TouchInjectorService::class.java))
            .daemon(false)
            .processNameSuffix("inject")
            .debuggable(BuildConfig.DEBUG)
            .version(5)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { ITouchInjector.Stub.asInterface(it) }
            val uid = runCatching { stub?.ping() }.getOrDefault(-1)
            injector = stub
            bound = stub != null
            runOnUiThread {
                log("UserService 已连接，远端 uid=$uid（2000 = shell）")
                refreshStatus()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            injector = null
            bound = false
            runOnUiThread {
                log("UserService 已断开")
                refreshStatus()
            }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            log("Shizuku binder 就绪")
            refreshStatus()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread {
            injector = null
            bound = false
            log("Shizuku binder 断开")
            refreshStatus()
        }
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            runOnUiThread {
                log("授权回调 requestCode=$requestCode grantResult=$grantResult")
                refreshStatus()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.util.Log.i(
            "FTP",
            "MainActivity 被拉起 action=${intent?.action} flags=${intent?.flags} referrer=${referrer}"
        )
        setContentView(buildUi())

        Shizuku.addBinderReceivedListener(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)

        refreshStatus()
        log("P0 启动，等待 Shizuku 授权")
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        if (bound) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        }
        super.onDestroy()
    }

    // ---------------- UI ----------------

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        root.addView(title("折叠触控板"))

        statusView = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(12), 0, dp(16))
        }
        root.addView(statusView)

        root.addView(guide(
            "首次准备（不需要电脑）\n" +
                "1. 设置 → 开发者选项 → 打开「无线调试」\n" +
                "2. 打开 Shizuku → 通过无线调试启动 → 按提示输入配对码\n" +
                "3. 回到这里点「1. 请求 Shizuku 授权」并允许\n" +
                "之后每次重启手机，重复第 2 步即可（配对关系会保留）。"
        ))

        root.addView(action("1. 请求 Shizuku 授权") { requestShizuku() })
        root.addView(action("2. 绑定注入服务") { bindInjector() })
        root.addView(action("3. 解绑") { unbindInjector() })

        targetView = Button(this).apply {
            text = "测试目标按钮（被注入点击时应 +1）"
            setOnClickListener {
                clickCount++
                log("目标按钮被点击，累计 $clickCount 次")
                refreshStatus()
            }
        }
        root.addView(
            targetView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(56)
            ).apply { topMargin = dp(16) }
        )

        root.addView(action("4. 注入 hover 到目标按钮") { injectHover() })
        root.addView(action("5. 注入点击到目标按钮") { injectClick() })
        root.addView(action("6. 注入滚轮 +3") { injectScroll() })
        root.addView(action("7. 读取注入端状态（入口/uid/错误）") { queryStatus() })
        root.addView(action("8. 进入 P1 注入内核测试台") {
            startActivity(Intent(this, P1Activity::class.java))
        })
        root.addView(action("9. 进入 P2 浮层触控板") {
            startActivity(Intent(this, P2Activity::class.java))
        })

        root.addView(action("10. 指定 App 自动启停（P3）") {
            startActivity(Intent(this, AutoActivity::class.java))
        })

        val logTitle = TextView(this).apply {
            text = "日志"
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(24), 0, dp(8))
        }
        root.addView(logTitle)

        logView = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
        }
        root.addView(logView)

        return ScrollView(this).apply { addView(root) }
    }

    private fun guide(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setBackgroundColor(0x22888888)
    }

    private fun title(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun action(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    // ---------------- Shizuku ----------------

    private fun requestShizuku() {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            log("Shizuku 服务没在跑：先打开 Shizuku 用无线调试启动它")
            refreshStatus()
            return
        }
        val granted = runCatching { Shizuku.checkSelfPermission() }
            .getOrDefault(PackageManager.PERMISSION_DENIED) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            log("已经拿到 Shizuku 授权")
            return
        }
        log("弹出 Shizuku 授权请求…")
        runCatching { Shizuku.requestPermission(REQUEST_CODE) }
            .onFailure { log("请求授权失败: $it") }
    }

    private fun bindInjector() {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            log("Shizuku 未运行，无法绑定")
            return
        }
        if (runCatching { Shizuku.checkSelfPermission() }
                .getOrDefault(PackageManager.PERMISSION_DENIED) != PackageManager.PERMISSION_GRANTED
        ) {
            log("还没授权，先点第 1 步")
            return
        }
        runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
            .onSuccess { log("正在绑定 UserService（首次启动要拉起 app_process，稍等）") }
            .onFailure { log("绑定失败: $it") }
    }

    private fun unbindInjector() {
        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
            .onFailure { log("解绑失败: $it") }
    }

    // ---------------- 注入 ----------------

    private fun targetCenter(): FloatArray {
        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        return floatArrayOf(
            loc[0] + targetView.width / 2f,
            loc[1] + targetView.height / 2f
        )
    }

    private fun injectHover() {
        val (x, y) = targetCenter().let { it[0] to it[1] }
        dispatch("hover", x, y) { it.hoverMove(x, y) }
    }

    private fun injectClick() {
        val (x, y) = targetCenter().let { it[0] to it[1] }
        dispatch("click", x, y) { it.click(x, y) }
    }

    private fun injectScroll() {
        val (x, y) = targetCenter().let { it[0] to it[1] }
        dispatch("scroll", x, y) { it.scroll(x, y, 3f) }
    }

    private fun queryStatus() {
        val stub = injector
        if (stub == null) {
            log("注入端状态: 注入服务未绑定")
            return
        }
        Thread {
            val text = runCatching { stub.status() }.getOrElse { "异常: $it" }
            runOnUiThread { log("注入端状态: $text") }
        }.start()
    }

    private fun dispatch(label: String, x: Float, y: Float, block: (ITouchInjector) -> Unit) {
        val stub = injector
        if (stub == null) {
            log("$label: 注入服务未绑定")
            return
        }
        Thread {
            val result = runCatching { block(stub) }
            runOnUiThread {
                result.onSuccess { log("$label → ($x, $y) 已提交") }
                    .onFailure { log("$label 失败: $it") }
            }
        }.start()
    }

    // ---------------- 日志与状态 ----------------

    private fun refreshStatus() {
        val installed = runCatching {
            packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) != null
        }.getOrDefault(false)
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = running && runCatching { Shizuku.checkSelfPermission() }
            .getOrDefault(PackageManager.PERMISSION_DENIED) == PackageManager.PERMISSION_GRANTED

        statusView.text = buildString {
            append("Shizuku 已安装  ").append(if (installed) "是" else "否").append('\n')
            append("Shizuku 服务    ").append(if (running) "运行中" else "未运行").append('\n')
            append("注入权限        ").append(if (granted) "已授权" else "未授权").append('\n')
            append("注入器          ").append(if (bound) "已绑定" else "未绑定").append('\n')
            append("目标按钮被点    ").append(clickCount).append(" 次")
        }
    }

    private fun log(message: String) {
        if (logView.lineCount > 120) logView.text = ""
        logView.append("${timeFormat.format(Date())}  $message\n")
    }

    // ---------------- 观察注入结果 ----------------

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val isMouse = ev.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE
        if (isMouse && ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
            val now = SystemClock.uptimeMillis()
            if (now - lastHoverLogAt > 300) {
                lastHoverLogAt = now
                log("收到 hover (${ev.x.toInt()}, ${ev.y.toInt()})")
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    companion object {
        private const val REQUEST_CODE = 1001
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
