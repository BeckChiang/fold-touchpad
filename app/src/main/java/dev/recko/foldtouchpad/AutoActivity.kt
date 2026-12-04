package dev.recko.foldtouchpad

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.recko.foldtouchpad.core.AutoSwitch
import dev.recko.foldtouchpad.core.AutoWatchService
import dev.recko.foldtouchpad.core.OverlayControl
import dev.recko.foldtouchpad.core.PointerOverlayService

/**
 * P3：指定 App 自动启停。
 *
 * 勾选哪些 App（比如浏览器、微信），进入这些 App 时自动弹出触控板，离开自动收起。
 * 判前台包名用「使用情况访问」，所以需要一个系统权限；本页会给入口。
 */
class AutoActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var root: LinearLayout
    private val selected = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected += AutoSwitch.packages(this)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun buildUi(): LinearLayout {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        root.addView(TextView(this).apply {
            text = "P3 · 指定 App 自动启停"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })

        statusView = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(statusView)

        root.addView(button("① 授予「使用情况访问」") {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })

        root.addView(button("② 开启自动模式（常驻通知）") {
            if (!AutoSwitch.hasUsageAccess(this)) {
                Toast.makeText(this, "先点①授予使用情况访问", Toast.LENGTH_LONG).show()
                return@button
            }
            if (selected.isEmpty()) {
                Toast.makeText(this, "先在下面勾选至少一个 App", Toast.LENGTH_LONG).show()
                return@button
            }
            AutoSwitch.setEnabled(this, true)
            AutoSwitch.setPackages(this, selected)
            AutoWatchService.start(this)
            refreshStatus()
        })

        root.addView(button("③ 关闭自动模式") {
            AutoSwitch.setEnabled(this, false)
            AutoWatchService.stop(this)
            if (PointerOverlayService.isRunning.get()) OverlayControl.stop(this)
            refreshStatus()
        })

        root.addView(TextView(this).apply {
            text = "勾选需要触控板的 App（进入即出现，离开即收起）"
            textSize = 13f
            setPadding(0, dp(12), 0, dp(4))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        launcherApps().forEach { (label, pkg) ->
            val box = CheckBox(this).apply {
                text = label
                textSize = 13f
                isChecked = pkg in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected += pkg else selected -= pkg
                    AutoSwitch.setPackages(this@AutoActivity, selected)
                }
            }
            list.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(ScrollView(this).apply {
            addView(list)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        return root
    }

    /** 带桌面图标的 App（不含系统组件）。 */
    private fun launcherApps(): List<Pair<String, String>> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val flags = PackageManager.MATCH_ALL
        return packageManager.queryIntentActivities(intent, flags)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != packageName }
            .map { info -> packageManager.getApplicationLabel(info).toString() to info.packageName }
            .sortedBy { it.first }
    }

    private fun refreshStatus() {
        val access = AutoSwitch.hasUsageAccess(this)
        val enabled = AutoSwitch.enabled(this)
        val overlay = PointerOverlayService.isRunning.get()
        statusView.text = buildString {
            append(if (access) "使用情况访问 ✓" else "使用情况访问 ✗（必须授）")
            append(" · ")
            append(if (enabled) "自动模式 开" else "自动模式 关")
            append(" · 看守服务 ")
            append(if (AutoWatchService.isRunning) "运行中" else "未运行")
            append(" · 浮层 ")
            append(if (overlay) "显示中" else "未显示")
            append("\n已勾选 ${selected.size} 个 App")
        }
        statusView.setTextColor(if (access) Color.DKGRAY else Color.RED)
    }

    private fun button(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
