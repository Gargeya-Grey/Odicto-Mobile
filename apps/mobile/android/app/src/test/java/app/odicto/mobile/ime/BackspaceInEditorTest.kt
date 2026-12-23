package app.odicto.mobile.ime

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Backspace in a real field: one press takes what looks like one character, a hold goes on until the finger lifts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class BackspaceInEditorTest {
    /** Text with no automatic capital, so what is typed is what must be read. */
    private val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    private fun field(text: String = "", type: Int = plain) = HostedEditor(text, type = type).also { it.openKeyboard() }

    @Test fun theFirstPressWorksAfterTheCursorMovedIntoAWordJustTyped() = field().use { f ->
        f.tap("h", "e", "l", "l", "o")
        f.touch(2)
        f.tap("Backspace")
        assertEquals("hllo", f.text)
        f.tap("e")
        assertEquals("hello", f.text)
        f.touch(4)
        f.press("Backspace"); f.pause(2000); f.lift()
        assertEquals("a hold goes on from there", "o", f.text)
    }

    @Test fun onePressTakesOneEmojiWhole() = field("hi 👨‍👩‍👧‍👦🇮🇳👍🏽").use { f ->
        f.tap("Backspace")
        assertEquals("hi 👨‍👩‍👧‍👦🇮🇳", f.text)
        f.tap("Backspace")
        assertEquals("hi 👨‍👩‍👧‍👦", f.text)
        f.tap("Backspace")
        assertEquals("hi ", f.text)
    }

    @Test fun aHoldEmptiesAPassword() =
        field("correct horse battery staple", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).use { f ->
            f.press("Backspace"); f.pause(3000); f.lift()
            assertEquals("", f.text)
        }
}
