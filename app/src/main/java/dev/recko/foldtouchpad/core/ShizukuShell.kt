package dev.recko.foldtouchpad.core

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/**
 * 借 shell uid 执行命令的极简通道。
 *
 * 用途只有一个、但很关键：**后台启动我们自己的前台服务**。
 *
 * Android 12+ 禁止后台应用 `startForegroundService()`，从 Tasker 广播、三星
 * One Hand Operation+ 手势这类入口调过来时会抛
 * `ForegroundServiceStartNotAllowedException`。旧办法是拉起一个 Activity 兜底，
 * 但那会把用户正在用的 App 挤到后台（观感就是「开了触控板，别的软件被关了」）。
 *
 * shell uid 不受这个限制，所以这里走 Shizuku 的 UserService（和注入共用同一个
 * `TouchInjectorService`，它跑在 uid 2000 的进程里），由它执行
 * `am start-foreground-service`，整条链路不碰 Activity、不动任务栈。
 */
object ShizukuShell {

    private const val TIMEOUT_MS = 1500L

    fun available(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    /** 在 shell uid 下执行一条命令；成功表示命令真的跑完了（不一定成功）。 */
    fun exec(context: Context, cmd: String): Boolean {
        if (!available()) return false
        val latch = CountDownLatch(1)
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, TouchInjectorService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shell")
            .version(5)
            .debuggable(false)

        var stub: ITouchInjector? = null
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                stub = try {
                    ITouchInjector.Stub.asInterface(binder)
                } catch (e: Throwable) {
                    null
                }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }

        return try {
            Shizuku.bindUserService(args, conn)
            val ok = latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val service = stub
            if (!ok || service == null) {
                false
            } else {
                service.exec(cmd)
                true
            }
        } catch (e: Throwable) {
            false
        } finally {
            runCatching { Shizuku.unbindUserService(args, conn, true) }
        }
    }
}
