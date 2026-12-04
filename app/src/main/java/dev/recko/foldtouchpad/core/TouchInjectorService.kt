package dev.recko.foldtouchpad.core

import android.os.Process

/**
 * Shizuku UserService：由 `app_process` 以 shell uid(2000) 拉起，不经过 AMS，
 * 也不需要（不应）在 AndroidManifest 里声明。
 *
 * 注意：**必须直接继承 AIDL 生成的 Stub**。Shizuku 的 starter 会把实例强转成
 * `android.os.IBinder`（`java.lang.ClassCastException: ... cannot be cast to android.os.IBinder`），
 * 所以不能写成 `android.app.Service` 再在 `onBind` 里返回 binder。
 */
class TouchInjectorService : ITouchInjector.Stub() {

    override fun hoverEnter(x: Float, y: Float) {
        Injector.hoverEnter(x, y)
    }

    override fun hoverMove(x: Float, y: Float) {
        Injector.hoverMove(x, y)
    }

    override fun hoverExit(x: Float, y: Float) {
        Injector.hoverExit(x, y)
    }

    override fun rightClick(x: Float, y: Float) {
        Injector.rightClick(x, y)
    }

    override fun pointerDown(x: Float, y: Float) {
        Injector.pointerDown(x, y)
    }

    override fun pointerMove(x: Float, y: Float) {
        Injector.pointerMove(x, y)
    }

    override fun pointerUp(x: Float, y: Float) {
        Injector.pointerUp(x, y)
    }

    override fun pointerCancel(x: Float, y: Float) {
        Injector.pointerCancel(x, y)
    }

    override fun click(x: Float, y: Float) {
        Injector.click(x, y)
    }

    override fun scroll(x: Float, y: Float, delta: Float) {
        Injector.scroll(x, y, delta)
    }

    override fun wheel(x: Float, y: Float, vDelta: Float, hDelta: Float) {
        Injector.wheel(x, y, vDelta, hDelta)
    }

    override fun ping(): Int = Process.myUid()

    override fun status(): String = Injector.describe()

    override fun setTargetUid(uid: Int) {
        Injector.setTargetUid(uid)
    }

    override fun supportsTarget(): Boolean = Injector.supportsTarget()

    override fun shadeExpanded(): Boolean = ShadeProbe.isExpanded()

    override fun exec(cmd: String): String = try {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val out = process.inputStream.bufferedReader().use { it.readText() }
        val err = process.errorStream.bufferedReader().use { it.readText() }
        process.waitFor()
        (out + err).take(64_000)
    } catch (e: Exception) {
        "exec failed: " + e.javaClass.simpleName
    }
}
