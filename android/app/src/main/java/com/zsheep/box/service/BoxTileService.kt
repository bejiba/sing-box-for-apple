package com.zsheep.box.service

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.zsheep.box.MainActivity

class BoxTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val current = VpnController.status.value
        if (current.isConnectedOrBusy) {
            VpnController.stop(this)
        } else {
            val consentIntent = if (VpnController.isRootSingleCoreMode(this)) {
                null
            } else {
                VpnService.prepare(this)
            }
            if (consentIntent != null) {
                val mainIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_REQUEST_START_VPN, true)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startActivityAndCollapse(
                        android.app.PendingIntent.getActivity(
                            this,
                            200,
                            mainIntent,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(mainIntent)
                }
            } else {
                VpnController.startPrepared(this)
            }
        }
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        val status = VpnController.status.value
        tile.state = when (status) {
            VpnConnectionState.STARTED, VpnConnectionState.STARTING, VpnConnectionState.REASSERTING -> Tile.STATE_ACTIVE
            VpnConnectionState.STOPPED, VpnConnectionState.STOPPING -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
