package app.odicto.mobile.ime

import android.view.View
import android.view.ViewGroup
import app.odicto.mobile.R
import app.odicto.mobile.storage.VoicePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** A word picked from the strip brings a space of its own. What is typed next must fit that space. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PickedWordTest {
    private fun HostedEditor.choice(name: String): View? = view<ViewGroup>(R.id.ime_suggestions)
        .let { strip -> (0 until strip.childCount).map(strip::getChildAt) }.firstOrNull { it.contentDescription == name }

    private fun HostedEditor.pick(name: String) {
        // The strip looks its words up on another thread.
        for (attempt in 1..200) { if (choice(name) != null) break; Thread.sleep(10); pause(20) }
        val choice = choice(name)
        assertNotNull("the strip offers \"$name\"", choice)
        choice!!.performClick()
        pause(60)
    }

    /** "seed because " in the field, its last word picked. */
    private fun picked(run: HostedEditor.() -> Unit) = HostedEditor("seed ").use { f ->
        VoicePreferences.update(f.service) { it.copy(keys = it.keys.copy(autocorrectEnabled = true)) }
        f.openKeyboard()
        f.tap("b", "e", "c", "u", "a", "s", "e")
        f.pick("Suggestion because")
        assertEquals("seed because ", f.text)
        f.run()
    }

    @Test fun aClosingMarkTakesThePlaceOfTheSpace() = picked {
        tap(",")
        assertEquals("seed because,", text)
        tap("Space", "x")
        assertEquals("seed because, x", text)
    }

    @Test fun aMarkChosenBehindTheCommaTakesItToo() = picked {
        press(","); pause(400); lift(); pause(60)
        assertEquals("seed because.", text)
        tap("Space"); pause(400)
        assertNotNull("the next sentence starts with a capital", key("X"))
    }

    @Test fun aSpaceOutOfHabitAddsNothingAndTheNextOneEndsTheSentence() = picked {
        tap("Space")
        assertEquals("seed because ", text)
        tap("Space")
        assertEquals("seed because. ", text)
    }

    @Test fun aLetterAndAnOpeningMarkKeepTheSpace() {
        picked { tap("i"); assertEquals("seed because i", text) }
        picked { tap("123", "("); assertEquals("seed because (", text) }
    }

    @Test fun theSpaceAfterAWordKeptAsTypedIsTheSame() = HostedEditor("seed ").use { f ->
        VoicePreferences.update(f.service) { it.copy(keys = it.keys.copy(autocorrectEnabled = true)) }
        f.openKeyboard()
        f.tap("t", "e", "h")
        f.pick("Keep teh")
        assertEquals("seed teh ", f.text)
        f.tap(",")
        assertEquals("seed teh,", f.text)
    }

    @Test fun aSpaceIsTypedAsSoonAsTheCursorIsSomewhereElse() {
        picked { touch(5); tap("Space"); assertEquals("seed  because ", text) }
        picked { replaceText("other ", cursor = 6); pause(60); tap("Space"); assertEquals("other  ", text) }
    }

    @Test fun aSecondSpaceEndsASentenceOnlyRightAfterTheFirst() = HostedEditor("one two").use { f ->
        f.openKeyboard()
        f.tap("Space")
        f.touch(4)
        f.tap("Space")
        assertEquals("one  two ", f.text)
    }
}
