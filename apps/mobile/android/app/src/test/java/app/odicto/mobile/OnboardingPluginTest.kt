package app.odicto.mobile

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.plugins.OnboardingPlugin
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.VoiceSettings
import com.getcapacitor.JSObject
import com.getcapacitor.PluginCall
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The tile in the shade and the keyboard change the same settings while the app's page stays on the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [VoicePluginTest.PluginHost::class])
class OnboardingPluginTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private class Listener : PluginCall(null, "OdictoOnboarding", "test", "addListener", JSObject().put("eventName", "statusChanged")) {
        @Volatile var heard = 0
        override fun resolve(data: JSObject?) { heard++ }
    }

    private fun until(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!done() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue(what, done())
    }

    @After fun restore() = runBlocking { VoicePreferences.save(context, VoiceSettings()) }

    @Test fun thePageHearsOfASettingThatWasChangedOutsideOfIt() {
        VoicePreferences.initialize(context)
        until("the settings are read") { VoicePreferences.ready.value }
        runBlocking { VoicePreferences.save(context, VoiceSettings()) }
        val page = Listener()
        OnboardingPlugin().apply { load(); addListener(page) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nothing has changed yet", 0, page.heard)
        val changes = listOf<(VoiceSettings) -> VoiceSettings>({ it.copy(enabled = !it.enabled) }, { it.copy(paused = !it.paused) }, { it.copy(mode = "live") })
        changes.forEachIndexed { index, change ->
            VoicePreferences.update(context, change)
            until("change ${index + 1} was told") { page.heard > index }
        }
    }
}
