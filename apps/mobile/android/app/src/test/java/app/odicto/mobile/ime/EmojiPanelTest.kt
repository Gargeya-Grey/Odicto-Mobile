package app.odicto.mobile.ime

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import app.odicto.mobile.R
import app.odicto.mobile.storage.VoicePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** The emoji panel over the keys, in a real field. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class EmojiPanelTest {
    @Before fun clear() = HapticsPreparationTest.CountingVibrator.clear()

    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()

    private fun open(text: String, pinned: List<String> = emptyList()) = HostedEditor(text).also { f ->
        VoicePreferences.update(f.service) { it.copy(keys = it.keys.copy(pinnedEmoji = pinned, recentEmoji = listOf("😀", "👍"))) }
        f.openKeyboard()
        f.view<View>(R.id.function_emoji).performClick()
        f.layOut()
    }

    private fun HostedEditor.emoji(): List<View> = all(view(R.id.emoji_panel)).filter { it.contentDescription?.startsWith("Emoji ") == true && it.parent is android.widget.GridLayout }
    private val HostedEditor.backspace: View get() = view(R.id.function_backspace)
    private fun View.touch(action: Int, x: Float = width / 2f) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, height / 2f, 0)
        try { dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun aBackspaceIsThereWhileTheEmojiAreOpen() = open("hi ").use { f ->
        assertEquals(View.VISIBLE, f.backspace.visibility)
        repeat(3) { f.emoji().first().performClick(); f.pause(60) }
        assertEquals("hi 😀😀😀", f.text)
        f.backspace.touch(MotionEvent.ACTION_DOWN); f.pause(40); f.backspace.touch(MotionEvent.ACTION_UP); f.pause(60)
        assertEquals("one press takes one", "hi 😀😀", f.text)
        f.backspace.touch(MotionEvent.ACTION_DOWN); f.pause(2000); f.backspace.touch(MotionEvent.ACTION_UP)
        assertEquals("a hold goes on", "", f.text)
        assertEquals("the emoji stay open", View.VISIBLE, f.view<View>(R.id.emoji_panel).visibility)
        f.view<View>(R.id.function_emoji).performClick()
        assertEquals("the keys have their own", View.GONE, f.backspace.visibility)
    }

    @Test fun theHoldEndsWithTheFingerOrWhenItSlidesOff() {
        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_MOVE)) open("a long line of words to delete").use { f ->
            f.backspace.touch(MotionEvent.ACTION_DOWN); f.pause(400)
            f.backspace.touch(end, if (end == MotionEvent.ACTION_MOVE) -5f else 1f)
            val left = f.text
            assertTrue("the hold deleted", left.length < 29)
            f.pause(1000)
            assertEquals(left, f.text)
        }
    }

    @Test fun talkBackCanPressTheBackspace() = open("ab").use { f ->
        f.backspace.performClick(); f.pause(1000)
        assertEquals("a", f.text)
        assertEquals("Backspace", f.backspace.contentDescription)
    }

    @Test fun aShortPinnedRowStartsAtTheLeftLikeTheRowsBelowIt() = open("", pinned = listOf("🤷")).use { f ->
        val (pinned, recent) = f.emoji().take(2)
        assertEquals(recent.left to recent.width, pinned.left to pinned.width)
    }

    @Test @Config(sdk = [28], shadows = [HapticsPreparationTest.CountingVibrator::class])
    fun everyControlOfThePanelCanBeFelt() = open("").use { f ->
        fun felt(action: () -> Unit): Int { val before = HapticsPreparationTest.CountingVibrator.requests.size; action(); return HapticsPreparationTest.CountingVibrator.requests.size - before }
        assertEquals("an emoji", 1, felt { f.emoji().first().performClick() })
        assertEquals("a category", 1, felt { all(f.view(R.id.emoji_panel)).first { it.contentDescription == "Emoji category Hearts" }.performClick() })
        assertEquals("Backspace", 1, felt { f.backspace.performClick() })
        assertEquals("closing", 1, felt { f.view<View>(R.id.function_emoji).performClick() })
        assertEquals("the clipboard", 1, felt { f.view<View>(R.id.function_clipboard).performClick() })
    }
}
