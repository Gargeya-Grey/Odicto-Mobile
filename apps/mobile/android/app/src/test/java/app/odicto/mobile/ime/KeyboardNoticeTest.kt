package app.odicto.mobile.ime

import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import app.odicto.mobile.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** What the keyboard says, to the eye and to a screen reader. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class KeyboardNoticeTest {
    private val message = "Could not save this clipboard item."

    private fun HostedEditor.say(text: String) = (service.javaClass.getDeclaredField("controller").apply { isAccessible = true }
        .get(service) as KeyboardController).showClipboardNotice(text)

    private fun open(run: HostedEditor.() -> Unit) = HostedEditor("hi").use { it.openKeyboard(); it.run() }

    @Test fun aMessageLiesOverTheOpenPanel() = open {
        view<View>(R.id.function_clipboard).performClick(); pause(400)
        say(message); pause(400)
        val banner = view<TextView>(R.id.ime_notice)
        assertEquals(View.VISIBLE, banner.visibility)
        assertEquals(message, banner.text.toString())
        assertTrue("above the panel", banner.z > view<View>(R.id.clipboard_panel).z)
    }

    @Test fun aMessageIsShownInTheHeaderWhileTheKeysAreAway() = open {
        view<View>(R.id.ime_keyboard_toggle).performClick(); pause(600)
        say(message)
        val line = view<TextView>(R.id.ime_polish_status)
        assertEquals(View.VISIBLE, line.visibility)
        assertEquals(message, line.text.toString())
    }

    @Test fun aScreenReaderHearsWhatShiftWillDo() = open {
        fun shift() = ViewCompat.getStateDescription(checkNotNull(key("Shift"))).toString()
        assertEquals("Off", shift())
        tap("Shift")
        assertEquals("On", shift())
        tap("Shift")
        assertEquals("Caps lock", shift())
        tap("Shift")
        assertEquals("Off", shift())
    }

    /** A screen reader then types when the finger lifts, as it does on every other keyboard. */
    @Test fun aScreenReaderKnowsThatAKeyIsAKey() = open {
        for (name in listOf("q", "Space", "Backspace", "Shift", "123", ",")) {
            assertTrue(name, checkNotNull(key(name)) { name }.createAccessibilityNodeInfo().isTextEntryKey)
        }
    }
}
