package com.varuna.rustify.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.varuna.rustify.MainActivity
import com.varuna.rustify.ShortcutTarget
import com.varuna.rustify.util.AppShortcuts

/**
 * "What song is this?" from the notification shade. It opens the app listening, because the
 * microphone is only for an app on screen.
 */
class WhatSongTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(AppShortcuts.ACTION)
            .putExtra(AppShortcuts.EXTRA_TARGET, ShortcutTarget.WHAT_SONG)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}
