package com.pp.payspeak.services

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import com.pp.payspeak.ui.widget.PaySpeakWidgetProvider
import com.pp.payspeak.utils.PreferenceManager

/**
 * 1-tap Android Quick Settings tile allowing merchants to mute or unmute PaySpeak payment
 * announcements from anywhere on their phone (never affects tamper-proof Free Pass expiry).
 */
class SoundboxTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val toggle = {
            val prefs = PreferenceManager(applicationContext)
            val nextEnabled = !prefs.isMasterAnnouncementsEnabled()
            prefs.setMasterAnnouncementsEnabled(nextEnabled)
            syncTileState()
            PaySpeakWidgetProvider.requestUpdate(applicationContext)
        }
        if (isLocked) {
            unlockAndRun(toggle)
        } else {
            toggle()
        }
    }

    private fun syncTileState() {
        runCatching {
            val tile = qsTile ?: return
            val enabled = PreferenceManager(applicationContext).isMasterAnnouncementsEnabled()
            val locCtx = ContextCompat.getContextForLanguage(applicationContext)
            tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = locCtx.getString(R.string.tile_voice_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = locCtx.getString(if (enabled) R.string.tile_voice_on else R.string.tile_voice_off)
            }
            tile.updateTile()
        }
    }
}
