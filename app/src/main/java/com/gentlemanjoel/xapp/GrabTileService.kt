package com.gentlemanjoel.xapp

import android.app.PendingIntent
import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class GrabTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (CaptureService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "GrabTrim"
            updateTile()
        }
    }

    override fun onClick() {
        if (CaptureService.running) {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            return
        }
        val target = if (Settings.canDrawOverlays(this)) CaptureConsentActivity::class.java else MainActivity::class.java
        val i = Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE)
        startActivityAndCollapse(pi)
    }
}
