package app.odicto.mobile.ime

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import app.odicto.mobile.R
import app.odicto.mobile.storage.VoicePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * A field that starts again while the user types. An app that formats a number, marks up a message or cleans what
 * was typed writes its own text into the field after every key, and Android then hands the keyboard a new connection
 * to the same field. What the user holds and looks at must not change under the fingers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class FieldRefreshTest {
    /** Text with no automatic capital, so what is typed is what must be read. */
    private val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val untouched: (String) -> String = { it }

    private fun field(text: String = "", type: Int = plain, rewrites: ((String) -> String)? = untouched) =
        HostedEditor(text, type = type).also { it.rewrites = rewrites; it.openKeyboard() }

    /** 41111111 becomes 4111 1111, as a card field writes it. */
    private fun inFours(text: String) = text.filter(Char::isDigit).chunked(4).joinToString(" ")

    @Test fun capsLockStaysOn() = field().use { f ->
        f.tap("Shift", "Shift", "A", "B", "C")
        assertEquals("ABC", f.text)
    }

    @Test fun theSymbolsStayOnScreen() = field().use { f ->
        f.tap("123", "%", "=", "+")
        assertEquals("%=+", f.text)
    }

    @Test fun aSpacePressedBeforeTheFieldStartsAgainIsStillTyped() = field().use { f ->
        f.press("a"); f.lift()
        f.press("Space"); f.pause(30); f.lift(); f.pause(60)
        f.tap("b")
        assertEquals("a b", f.text)
    }

    /** Android drops the b: it was on its way to the connection before. The key that is still held must not go too. */
    @Test fun aSlowFieldThatStartsAgainTakesNothingThatIsHeld() = field().use { f ->
        f.connection.appliesAfterMs = 40
        f.press("a"); f.lift(); f.pause(20)
        f.press("b"); f.lift(); f.pause(10)
        f.press("Space"); f.pause(20); f.lift(); f.pause(200)
        f.tap("c"); f.pause(200)
        assertEquals("a c", f.text)
        f.tap("Backspace"); f.pause(200)
        assertEquals("a ", f.text)
    }

    @Test fun aHeldBackspaceGoesOn() = field("the quick brown fox jumps over the lazy dog").use { f ->
        f.press("Backspace"); f.pause(3000); f.lift()
        assertEquals("", f.text)
    }

    @Test fun aHeldBackspaceGoesOnThroughAFormattedNumber() = field(type = InputType.TYPE_CLASS_PHONE, rewrites = ::inFours).use { f ->
        f.tap("4", "1", "1", "1", "2", "2", "2", "2", "3")
        assertEquals("4111 2222 3", f.text)
        f.press("Backspace"); f.pause(3000); f.lift()
        assertEquals("", f.text)
    }

    @Test fun theEmojiPanelStaysOpen() = field().use { f ->
        f.view<View>(R.id.function_emoji).performClick()
        repeat(2) { emoji(f).performClick(); f.pause(60) }
        assertEquals(View.VISIBLE, f.view<View>(R.id.emoji_panel).visibility)
    }

    @Test fun aHeldLetterStillOffersItsSymbol() = field("ab").use { f ->
        f.press("g"); f.pause(400); f.lift(); f.pause(60)
        assertEquals("ab&", f.text)
    }

    @Test fun aSwipeStillWritesItsWordAndOneBackspaceTakesItBack() {
        GlideDecoder.load(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        HostedEditor("say ", type = InputType.TYPE_CLASS_TEXT).use { f ->
            VoicePreferences.update(f.service) { it.copy(keys = it.keys.copy(glideTypingEnabled = true)) }
            f.rewrites = untouched
            f.openKeyboard()
            f.press("h"); "elo".forEach { f.slideTo(it.toString()) }; f.lift(); f.pause(60)
            assertEquals("say hello", f.text)
            f.tap("Backspace")
            assertEquals("say ", f.text)
        }
    }

    @Test fun aMarkTheAppRefusesTakesNothingElseWithIt() = field("12", rewrites = { it.filter(Char::isDigit) }).use { f ->
        f.press(","); f.pause(300); f.lift(); f.pause(60)
        assertEquals("12", f.text)
    }

    @Test fun afterASentMessageTheLettersAreBackAndCapsLockIsStillOn() = field(rewrites = null).use { f ->
        f.tap("Shift", "Shift", "H", "I", "123", "!")
        f.replaceText("")
        f.tap("O", "K")
        assertEquals("OK", f.text)
    }

    @Test fun anotherFieldOfTheSamePageStartsAfresh() = field("a long first answer", rewrites = null).use { f ->
        f.tap("Shift", "Shift", "123")
        f.press("Backspace")
        f.replaceText("an email")
        f.pause(1500); f.lift()
        assertEquals("the hold belonged to the field before", "an email", f.text)
        f.tap("s")
        assertEquals("small letters again", "an emails", f.text)
    }

    @Test fun anotherKindOfFieldStartsAfreshAtTheSameCursor() = field(rewrites = null).use { f ->
        f.tap("Shift", "Shift", "123")
        f.replaceText("", type = InputType.TYPE_CLASS_PHONE)
        assertNull("a phone field has its own keys", f.key("%"))
        f.replaceText("", type = plain)
        assertNotNull(f.key("a"))
    }

    @Test fun theFirstBackspaceWorksAfterTheCursorMovedIntoAWordJustTyped() = field(rewrites = null).use { f ->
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

    /** A terminal or a remote screen has no text to change. It listens to keys. */
    @Test fun aTerminalGetsBackspaceAndEnterAsKeys() = field(type = InputType.TYPE_NULL, rewrites = null).use { f ->
        f.tap("l", "s", "Enter")
        assertEquals("ls", f.text)
        assertEquals(listOf(KeyEvent.KEYCODE_ENTER), f.connection.pressedKeys)
        f.press("Backspace"); f.pause(BackspacePace.HOLD_MS + 5 * BackspacePace.LETTER_INTERVAL_MS + 20); f.lift()
        assertEquals("the touch and one key per step of the hold", 7, f.connection.pressedKeys.count { it == KeyEvent.KEYCODE_DEL })
        f.pause(500)
        assertEquals("the hold ends with the finger", 7, f.connection.pressedKeys.count { it == KeyEvent.KEYCODE_DEL })
    }

    /** The first emoji that can be tapped in the open panel. */
    private fun emoji(f: HostedEditor): View {
        fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
        return all(f.view(R.id.emoji_panel)).first { it.contentDescription?.contains("Long press to pin") == true }
    }
}
