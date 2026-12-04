package com.v21.dema.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.v21.dema.R

@SuppressLint("StartActivityAndCollapseDeprecated")
class V21TileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        val state = V21State.state.value

        if (state.isConnected || state.isConnecting) {
            stopServiceViaIntent(this)
            syncTileUi(forceActive = false)
            return
        }

        val node = resolveNode()
        if (node == null) {
            openToggleActivity(this)
            return
        }

        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            openToggleActivity(this)
            return
        }

        startServiceViaIntent(this)
        syncTileUi(forceActive = true)
    }

    private fun resolveNode(): VlessNode? {
        val towers = V21Storage.loadTowers(this)
        val activeIdx = V21Storage.getActiveTower(this)
        return towers.getOrNull(activeIdx) ?: towers.firstOrNull { it != null }
    }

    private fun syncTileUi(forceActive: Boolean? = null) {
        val tile = qsTile ?: return
        val state = V21State.state.value
        val active = forceActive ?: (state.isConnected || state.isConnecting)

        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                state.isConnected -> "ЗАЩИЩЕНО"
                state.isConnecting -> "ПОДКЛЮЧЕНИЕ"
                else -> "ОТКЛЮЧЕНО"
            }
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_v21_mono)
        tile.updateTile()
    }

    private fun openToggleActivity(context: Context) {
        val intent = Intent(context, V21ToggleActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        fun startServiceViaIntent(context: Context) {
            val intent = Intent(context, V21VpnService::class.java).apply {
                action = V21VpnService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServiceViaIntent(context: Context) {
            val intent = Intent(context, V21VpnService::class.java).apply {
                action = V21VpnService.ACTION_STOP
            }
            context.startService(intent)
        }

        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, V21TileService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}