package dev.recko.foldtouchpad.core

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process

/**
 * Shizuku UserService：由 app_process 以 shell uid(2000) 拉起，不经过 AMS，
 * 也不需要在 AndroidManifest 里声明。
 */
class TouchInjectorService : Service() {

    private val binder = object : ITouchInjector.Stub() {
        override fun hoverMove(x: Float, y: Float) {
            Injector.hoverMove(x, y)
        }

        override fun click(x: Float, y: Float) {
            Injector.click(x, y)
        }

        override fun scroll(x: Float, y: Float, delta: Float) {
            Injector.scroll(x, y, delta)
        }

        override fun ping(): Int = Process.myUid()
    }

    override fun onCreate() {
        super.onCreate()
        Injector.attach(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
