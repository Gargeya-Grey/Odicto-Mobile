package app.odicto.mobile.overlay

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import app.odicto.mobile.MainActivity
import app.odicto.mobile.R
import app.odicto.mobile.storage.VoicePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The floating microphone's switch in the shade. Banks and other protected apps refuse to run while an overlay is
 * drawn, so one tap puts it away and the next one brings it back. The tile shows on only when the microphone can
 * really be on the screen: switched on in the app, not paused, and allowed over other apps.
 *
 * Quick-settings tiles exist from Android 7. On Android 6 the manifest keeps this service off (`odicto_has_tiles`).
 */
@RequiresApi(24)
class PauseTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        VoicePreferences.initialize(this)
        scope.launch {
            VoicePreferences.ready.first { it }
            render()
        }
    }

    override fun onClick() {
        super.onClick()
        VoicePreferences.initialize(this)
        scope.launch {
            VoicePreferences.ready.first { it }
            val next = VoiceOverlayPolicy.tapped(VoicePreferences.state.value, overlayAllowed())
            if (next == null) { openApp(); return@launch }
            VoicePreferences.update(this@PauseTileService) { it.copy(enabled = next.enabled, paused = next.paused) }
            if (next.paused) {
                stopService(Intent(this@PauseTileService, VoiceOverlayService::class.java))
            } else {
                VoiceOverlayController.sync(this@PauseTileService, scope)
            }
            render()
        }
    }

    private fun overlayAllowed() = Settings.canDrawOverlays(this)

    /** Home explains Android's permission for the floating microphone and leads to it. */
    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val home = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 3, home, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else startActivityAndCollapse(home)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render() {
        val on = VoiceOverlayPolicy.shouldStart(VoicePreferences.state.value, overlayAllowed())
        qsTile?.apply {
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = getString(R.string.floating_mic_tile)
            if (Build.VERSION.SDK_INT >= 29) subtitle = getString(if (on) R.string.floating_mic_on else R.string.floating_mic_off)
            icon = Icon.createWithResource(this@PauseTileService, R.drawable.ic_launcher_foreground)
            updateTile()
        }
    }
}
