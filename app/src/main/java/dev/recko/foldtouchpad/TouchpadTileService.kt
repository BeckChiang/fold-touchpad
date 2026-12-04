package dev.recko.foldtouchpad

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.recko.foldtouchpad.core.OverlayControl
import dev.recko.foldtouchpad.core.PointerOverlayService

/**
 * 快捷设置磁贴：下拉通知栏一按就开关浮层。
 *
 * 状态要双向同步：浮层可能是从桌面快捷方式或通知栏按钮起停的，
 * 所以 onStartListening（每次展开通知栏）都重新读一次真实状态。
 */
class TouchpadTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        OverlayControl.toggle(this)
        // 起停是异步的，稍等再刷新一次状态
        Thread {
            Thread.sleep(600)
            android.os.Handler(mainLooper).post { syncTile() }
        }.start()
    }

    private fun syncTile() {
        val tile: Tile = qsTile ?: return
        val running = PointerOverlayService.isRunning.get()
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "折叠触控板"
        tile.icon = Icon.createWithResource(this, android.R.drawable.ic_menu_edit)
        tile.subtitle = if (running) "已开启" else "已关闭"
        tile.updateTile()
    }
}
