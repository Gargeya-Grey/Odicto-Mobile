package app.odicto.mobile.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Capitals that the field asks for, and capitals that a held Shift gives. A tap names the key as it is drawn, so
 * these tests also say that the keys show what they type.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class CapitalsInEditorTest {
    private val text = InputType.TYPE_CLASS_TEXT

    private fun field(initial: String = "", type: Int = text, run: HostedEditor.() -> Unit) =
        HostedEditor(initial, type = type).use { it.openKeyboard(); it.pause(400); it.run() }

    @Test fun aNameFieldStartsEveryWordWithACapital() = field(type = text or InputType.TYPE_TEXT_FLAG_CAP_WORDS) {
        tap("J", "o", "e", "Space", "D", "o", "e")
        assertEquals("Joe Doe", this.text)
        tap("Backspace", "Backspace", "Backspace"); pause(400)
        tap("R", "a", "y", ",", "Space", "Shift", "j", "r", "Space", "I")
        assertEquals("Joe Ray, jr I", this.text)
    }

    @Test fun aCodeFieldKeepsCapitals() = field(type = text or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) {
        tap("A", "B", "1", "C", "Space", "D", "Backspace", "E", "Shift", "f", "G")
        assertEquals("AB1C EfG", this.text)
    }

    @Test fun anAddressGetsNoCapitalWhateverItAsksFor() =
        field(type = text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_CAP_WORDS) {
            tap("m", "e")
            assertEquals("me", this.text)
        }

    @Test fun everyLetterIsACapitalWhileAFingerRestsOnShift() = field("say ") {
        press("Shift")
        tap("N", "A", "S", "A", "Space", "I", "D")
        lift(); pause(60)
        tap("s")
        assertEquals("say NASA IDs", this.text)
    }

    /** A tap on Shift turns the capital of a new sentence off. A hold means capitals there too. */
    @Test fun aHeldShiftGivesCapitalsAtTheStartOfASentence() = field {
        press("Shift")
        tap("N", "A", "S", "A")
        lift(); pause(60)
        tap("Space", "x")
        assertEquals("NASA x", this.text)
    }

    @Test fun theOtherHandCanTakeOverShift() = field("say ") {
        press("a"); press("Shift"); pause(30)
        assertEquals("say a", this.text)
        liftFirst(); pause(60)
        tap("B", "C")
        lift(); pause(60)
        tap("d")
        assertEquals("say aBCd", this.text)
    }

    @Test fun capsLockOutlastsAHold() = field("say ") {
        tap("Shift")
        press("Shift"); tap("O"); lift(); pause(60)
        tap("K")
        assertEquals("say OK", this.text)
    }

    @Test fun aShiftHeldForNothingIsATap() = field("say ") {
        press("Shift"); pause(900); lift(); pause(60)
        tap("H", "i")
        assertEquals("say Hi", this.text)
    }

    /** The space in front of a swiped word is written with it, and then a new sentence or a new name begins. */
    @Test fun aSwipedWordGetsTheCapitalThatATypedOneGets() {
        GlideDecoder.load(ApplicationProvider.getApplicationContext())
        fun HostedEditor.swipe(vararg keys: String) { press(keys[0]); keys.drop(1).forEach(::slideTo); lift(); pause(60) }
        field("Done.") { swipe("h", "e", "l", "o"); assertEquals("Done. Hello", this.text) }
        field("done") { swipe("h", "e", "l", "o"); assertEquals("done hello", this.text) }
        field("Joe", text or InputType.TYPE_TEXT_FLAG_CAP_WORDS) { swipe("h", "e", "l", "o"); assertEquals("Joe Hello", this.text) }
        field("AB", text or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) { swipe("H", "E", "L", "O"); assertEquals("AB HELLO", this.text) }
    }

    @Test fun anAppsOwnActionIsSentWithItsOwnCode() = HostedEditor("me", type = text) {
        imeOptions = EditorInfo.IME_ACTION_DONE; actionLabel = "Log in"; actionId = 4711
    }.use { f ->
        f.openKeyboard()
        f.tap("Log in")
        assertEquals(listOf(4711), f.connection.actions)
    }

    @Test fun anAppsOwnActionNeedsNoStandardActionBesideIt() = HostedEditor("me", type = text) {
        imeOptions = EditorInfo.IME_ACTION_NONE; actionLabel = "Log in"; actionId = 4711
    }.use { f ->
        f.openKeyboard()
        f.tap("Log in")
        assertEquals(listOf(4711), f.connection.actions)
        assertEquals("me", f.text)
    }

    @Test fun aFieldThatKeepsEnterForLinesIgnoresTheLabel() =
        HostedEditor("me", type = text or InputType.TYPE_TEXT_FLAG_MULTI_LINE) {
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION; actionLabel = "Log in"; actionId = 4711
        }.use { f ->
            f.openKeyboard()
            f.tap("Enter")
            assertEquals(emptyList<Int>(), f.connection.actions)
            assertEquals("me\n", f.text)
        }
}
