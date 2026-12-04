package dev.recko.foldtouchpad

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import dev.recko.foldtouchpad.core.CursorStyle
import dev.recko.foldtouchpad.core.PadProfile
import dev.recko.foldtouchpad.core.PointerOverlayService

/**
 * P2 控制台：开关浮层触控板、调触控板尺寸与放大倍数、换光标样式。
 *
 * 浮层本体在 [PointerOverlayService] 里，这里只做「开机面板」。
 */
class P2Activity : Activity() {

    companion object {
        /** 服务日志往 UI 广播；P2Activity 不在前台时丢弃。 */
        private var sink: ((String) -> Unit)? = null

        fun broadcast(message: String) {
            sink?.invoke(message)
        }
    }

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var scaleValue: TextView
    private lateinit var sizeValue: TextView

    private val ui = Handler(Looper.getMainLooper())
    private var scale = 2.4f
    private var heightRatio = 0.24f
    private var widthRatio = 0.72f
    private var bottomDp = 96f

    /** 当前屏对应的一套参数（内屏 / 外屏各存一份）。 */
    private var profileKey = "inner"
    private var profile = PadProfile()
    private var inertiaValue: TextView? = null

    private fun currentProfileKey(): String {
        val w = resources.displayMetrics.widthPixels
        return PadProfile.keyForScreenWidth(maxOf(w, resources.displayMetrics.heightPixels))
    }

    /** 把内存里的值写回 profile 并持久化。 */
    private fun persist() {
        profile.heightRatio = heightRatio
        profile.widthRatio = widthRatio
        profile.bottomDp = bottomDp.toInt()
        profile.scale = scale
        PadProfile.save(this, profileKey, profile)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profileKey = currentProfileKey()
        profile = PadProfile.load(this, profileKey)
        scale = profile.scale
        heightRatio = profile.heightRatio
        widthRatio = profile.widthRatio
        bottomDp = profile.bottomDp.toFloat()
        setContentView(buildUi())

        sink = { line ->
            ui.post {
                if (logView.lineCount > 60) logView.text = ""
                logView.append("$line\n")
            }
        }

        ui.post(object : Runnable {
            override fun run() {
                refreshStatus()
                ui.postDelayed(this, 1000)
            }
        })
    }

    override fun onDestroy() {
        sink = null
        super.onDestroy()
    }

    private fun buildUi(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        root.addView(TextView(this).apply {
            text = "P2 · 浮层触控板（当前配置：${PadProfile.labelFor(profileKey)}）"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })

        statusView = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(statusView)

        root.addView(button("① 授予「显示在其他应用上层」") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            root.addView(button("② 授予通知权限（常驻通知）") {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 42)
            })
        }

        root.addView(button("③ 启动浮层触控板") {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "先点①授予悬浮窗权限", Toast.LENGTH_LONG).show()
                return@button
            }
            val intent = Intent(this, PointerOverlayService::class.java).apply {
                action = PointerOverlayService.ACTION_START
                putExtra(PointerOverlayService.EXTRA_WIDTH_RATIO, widthRatio)
                putExtra(PointerOverlayService.EXTRA_HEIGHT_RATIO, heightRatio)
                putExtra(PointerOverlayService.EXTRA_BOTTOM_DP, bottomDp)
                putExtra(PointerOverlayService.EXTRA_SCALE, scale)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            logView.append("请求启动浮层…\n")
        })

        root.addView(button("④ 停止浮层") {
            startService(Intent(this, PointerOverlayService::class.java).setAction(PointerOverlayService.ACTION_STOP))
            logView.append("请求停止浮层…\n")
        })

        root.addView(sectionTitle("触控板块大小"))
        sizeValue = TextView(this).apply { textSize = 13f }
        root.addView(sizeValue)
        root.addView(SeekBar(this).apply {
            max = 40
            progress = ((heightRatio - 0.12f) / 0.01f).toInt().coerceIn(0, 40)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    heightRatio = 0.12f + progress * 0.01f
                    widthRatio = (0.5f + progress * 0.0125f).coerceAtMost(0.95f)
                    sizeValue.text = "板高 ${(heightRatio * 100).toInt()}% 屏高 · 板宽 ${(widthRatio * 100).toInt()}% 屏宽（重新点③生效）"
                    if (fromUser) persist()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        sizeValue.text = "板高 ${(heightRatio * 100).toInt()}% 屏高 · 板宽 ${(widthRatio * 100).toInt()}% 屏宽（重新点③生效）"

        root.addView(sectionTitle("手指位移放大倍数"))
        scaleValue = TextView(this).apply { textSize = 13f; text = "放大 ${scale}×" }
        root.addView(scaleValue)
        root.addView(SeekBar(this).apply {
            max = 45
            progress = ((scale - 0.6f) / 0.1f).toInt().coerceIn(0, 45)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    scale = 0.6f + progress * 0.1f
                    scaleValue.text = "放大 ${"%.1f".format(scale)}×（重新点③生效）"
                    if (fromUser) persist()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(sectionTitle("滚动惯性（抬手后继续滑多久）"))
        val inertiaLabel = TextView(this).apply {
            textSize = 13f
            text = inertiaText(profile.inertia)
        }
        inertiaValue = inertiaLabel
        root.addView(inertiaLabel)
        root.addView(SeekBar(this).apply {
            max = 25
            progress = (profile.inertia / 0.1f).toInt().coerceIn(0, 25)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    profile.inertia = progress * 0.1f
                    inertiaLabel.text = inertiaText(profile.inertia)
                    if (fromUser) PadProfile.save(this@P2Activity, profileKey, profile)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(sectionTitle("摇杆死区（越大越不容易误触移动）"))
        val deadLabel = TextView(this).apply {
            textSize = 13f
            text = deadZoneText(profile.deadZone)
        }
        root.addView(deadLabel)
        root.addView(SeekBar(this).apply {
            max = 37            // 8% - 45%
            progress = ((profile.deadZone - 0.08f) / 0.01f).toInt().coerceIn(0, 37)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    profile.deadZone = 0.08f + progress * 0.01f
                    deadLabel.text = deadZoneText(profile.deadZone)
                    if (fromUser) PadProfile.save(this@P2Activity, profileKey, profile)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(sectionTitle("操作模式（重启浮层后生效）"))
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(PadProfile.MODE_JOYSTICK to "摇杆（默认）", PadProfile.MODE_TRACKPAD to "触控板").forEach { (key, label) ->
            modeRow.addView(button(if (profile.mode == key) "● $label" else label) {
                profile.mode = key
                PadProfile.save(this, profileKey, profile)
                logView.append("模式 → $label（重新点「启动浮层」生效）\n")
                recreate()
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        root.addView(modeRow)

        val alignRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        alignRow.addView(button(if (profile.rightAligned) "● 右下角（右手）" else "右下角（右手）") {
            profile.rightAligned = true
            PadProfile.save(this, profileKey, profile)
            logView.append("布局 → 右下角\n")
            recreate()
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        alignRow.addView(button(if (!profile.rightAligned) "● 水平居中" else "水平居中") {
            profile.rightAligned = false
            PadProfile.save(this, profileKey, profile)
            logView.append("布局 → 居中\n")
            recreate()
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(alignRow)

        root.addView(sectionTitle("预设（同一块屏存多套参数，随时切换）"))
        for (slot in 0 until PadProfile.SLOTS) {
            val slotRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val filled = PadProfile.hasSlot(this, profileKey, slot)
            slotRow.addView(button("存到 ${PadProfile.slotLabel(slot)}") {
                persist()
                PadProfile.saveSlot(this, profileKey, slot, profile)
                logView.append("已存 ${PadProfile.slotLabel(slot)}（${PadProfile.labelFor(profileKey)}）\n")
                recreate()
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            slotRow.addView(button(if (filled) "应用 ${PadProfile.slotLabel(slot)}" else "${PadProfile.slotLabel(slot)}（空）") {
                val saved = PadProfile.loadSlot(this, profileKey, slot)
                if (saved == null) {
                    logView.append("${PadProfile.slotLabel(slot)} 还是空的，先「存到」它\n")
                } else {
                    PadProfile.save(this, profileKey, saved)
                    logView.append("已应用 ${PadProfile.slotLabel(slot)}（${PadProfile.labelFor(profileKey)}）\n")
                    recreate()
                }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            root.addView(slotRow)
        }

        root.addView(sectionTitle("光标样式"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        CursorStyle.entries.forEach { style ->
            row.addView(button(style.label) {
                CursorStyle.save(this, style)
                profile.cursorStyleKey = style.key
                PadProfile.save(this, profileKey, profile)
                logView.append("光标样式 → ${style.label}（${PadProfile.labelFor(profileKey)}）\n")
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        root.addView(row)

        root.addView(sectionTitle("日志"))
        logView = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.DKGRAY)
            setBackgroundColor(Color.parseColor("#F3F3F3"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        root.addView(ScrollView(this).apply {
            addView(logView)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        return root
    }

    private fun deadZoneText(value: Float): String =
        "死区：${(value * 100).toInt()}%（重新点「启动浮层」生效）"

    private fun inertiaText(value: Float): String =
        if (value <= 0.05f) "惯性：关闭（抬手即停）" else "惯性：${"%.1f".format(value)}×（越大滑得越远）"

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(if (night) 0xFF9AA3AD.toInt() else 0xFF4A5058.toInt())
        letterSpacing = 0.04f
        setPadding(dp(2), dp(16), 0, dp(6))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun button(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13.5f
        setTextColor(if (night) 0xFFE8EAED.toInt() else 0xFF22262B.toInt())
        background = getDrawable(if (night) R.drawable.bg_button_dark else R.drawable.bg_button)
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(10), dp(11), dp(10), dp(11))
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun refreshStatus() {
        val overlay = Settings.canDrawOverlays(this)
        statusView.text = buildString {
            append(if (overlay) "悬浮窗权限 ✓" else "悬浮窗权限 ✗（必须授）")
            append(" · ")
            append(if (PointerOverlayService.isRunning.get()) "浮层运行中" else "浮层未运行")
            append("\n")
            append(PointerOverlayService.statusText())
        }
    }

    /** 深色模式下换一套控件底色，否则白底按钮在夜里太刺眼 */
    // by lazy：Activity 构造时 base context 还没挂上，直接在字段初始化里读 resources 会 NPE
    private val night: Boolean by lazy {
        (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
