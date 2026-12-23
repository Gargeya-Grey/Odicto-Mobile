package app.odicto.mobile

import android.app.Application
import android.content.Context
import android.os.Looper
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.overlay.PauseTileService
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.VoiceSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** The tile in the shade says what is true: is the floating microphone on or off. One tap turns it into the other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PauseTileServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val controller = Robolectric.buildService(PauseTileService::class.java).create()
    private val tile get() = controller.get().qsTile

    private fun settle(until: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!until() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("settled", until())
    }
    private fun open(settings: VoiceSettings, overlayAllowed: Boolean = true) {
        ShadowSettings.setCanDrawOverlays(overlayAllowed)
        VoicePreferences.initialize(context)
        settle { VoicePreferences.ready.value }
        runBlocking { VoicePreferences.save(context, settings) }
        tile.label = null
        controller.get().onStartListening()
        settle { tile.label != null }
    }

    @After fun restore() {
        ShadowSettings.setCanDrawOverlays(false)
        runBlocking { VoicePreferences.save(context, VoiceSettings()) }
    }

    @Test fun itIsOnOnlyWhileTheFloatingMicrophoneCanShow() {
        open(VoiceSettings(enabled = true))
        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertEquals("Floating mic", tile.label)
        assertEquals("On", tile.subtitle)
        open(VoiceSettings(enabled = true, paused = true))
        assertEquals("paused", Tile.STATE_INACTIVE, tile.state)
        assertEquals("Off", tile.subtitle)
        open(VoiceSettings(enabled = false))
        assertEquals("switched off in the app", Tile.STATE_INACTIVE, tile.state)
        open(VoiceSettings(enabled = true), overlayAllowed = false)
        assertEquals("not allowed over other apps", Tile.STATE_INACTIVE, tile.state)
    }

    @Test fun aTapTurnsItOffAndTheNextTapTurnsItOnAgain() {
        open(VoiceSettings(enabled = true))
        controller.get().onClick()
        settle { tile.state == Tile.STATE_INACTIVE }
        assertTrue(VoicePreferences.state.value.paused)
        controller.get().onClick()
        settle { tile.state == Tile.STATE_ACTIVE }
        assertFalse(VoicePreferences.state.value.paused)
    }

    /** Before, a tap on a microphone that was switched off in the app only said "Odicto paused", and nothing came back. */
    @Test fun aTapAlsoTurnsOnAMicrophoneThatWasOffInTheApp() {
        open(VoiceSettings(enabled = false))
        controller.get().onClick()
        settle { tile.state == Tile.STATE_ACTIVE }
        assertTrue(VoicePreferences.state.value.enabled)
    }

    /** Android 9 here: from Android 14 the same step goes through a PendingIntent, which Robolectric cannot follow. */
    @Config(sdk = [28])
    @Test fun withoutAndroidsPermissionATapOpensTheAppAndChangesNothing() {
        open(VoiceSettings(enabled = false), overlayAllowed = false)
        controller.get().onClick()
        var opened: String? = null
        settle { opened = opened ?: shadowOf(context as Application).nextStartedActivity?.component?.className; opened != null }
        assertEquals("app.odicto.mobile.MainActivity", opened)
        assertFalse(VoicePreferences.state.value.enabled)
    }
}
