package app.odicto.mobile.ime

import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A field of several lines whose key says Done (or Send, Go) still needs a way to start a new line: a hold on that
 * key gives it. The key's own action then waits for the release, and a one-line field keeps the key as it was.
 */
@RunWith(RobolectricTestRunner::class)
class ActionKeyNewLineTest {
    private val multiLine = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val density get() = fixture.service.resources.displayMetrics.density
    private lateinit var fixture: DelayedEditorReplayFixture

    private fun open(type: Int = multiLine, options: Int = EditorInfo.IME_ACTION_DONE, text: String = "one", run: DelayedEditorReplayFixture.() -> Unit) {
        DelayedEditorReplayFixture(text).use {
            fixture = it
            it.editor.delay = 10
            it.restart(type, options = options)
            it.run()
        }
    }

    private fun DelayedEditorReplayFixture.touch(action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, x, y, 0)
        try { keyboard.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun aTapStillDoesTheActionAndItHappensOnRelease() = open {
        press("Done")
        advance(100)
        assertEquals("the action waits for the release, so a hold can become a new line", emptyList<Int>(), editor.actions)
        release("Done")
        advance(50)
        assertEquals(listOf(EditorInfo.IME_ACTION_DONE), editor.actions)
        assertEquals("one", editor.text)
    }

    @Test fun aHoldTypesANewLineAndDoesNotDoTheAction() = open {
        press("Done")
        advance(400)
        org.robolectric.Shadows.shadowOf(keyboard).clearWasInvalidated()
        release("Done")
        assertTrue("the strip is drawn away on release", org.robolectric.Shadows.shadowOf(keyboard).wasInvalidated())
        advance(50)
        assertEquals("one\n", editor.text)
        assertEquals(emptyList<Int>(), editor.actions)
    }

    @Test fun afterAHoldASlideToTheActionCellStillDoesTheAction() = open {
        val (x, y) = center("Done")
        press("Done")
        advance(400)
        touch(MotionEvent.ACTION_MOVE, x - 54f * density, y - 40f * density)
        touch(MotionEvent.ACTION_UP, x - 54f * density, y - 40f * density)
        advance(50)
        assertEquals(listOf(EditorInfo.IME_ACTION_DONE), editor.actions)
        assertEquals("one", editor.text)
    }

    @Test fun afterAHoldAReleaseFarFromTheStripDoesNothing() = open {
        val (x, y) = center("Done")
        press("Done")
        advance(400)
        touch(MotionEvent.ACTION_MOVE, x - 220f * density, y - 150f * density)
        touch(MotionEvent.ACTION_UP, x - 220f * density, y - 150f * density)
        advance(50)
        assertEquals(emptyList<Int>(), editor.actions)
        assertEquals("one", editor.text)
    }

    @Test fun aQuickPressThatLeavesTheKeyDoesNothing() = open {
        val (x, y) = center("Done")
        press("Done")
        advance(40)
        touch(MotionEvent.ACTION_MOVE, x - 150f * density, y - 120f * density)
        touch(MotionEvent.ACTION_UP, x - 150f * density, y - 120f * density)
        advance(400)
        assertEquals(emptyList<Int>(), editor.actions)
        assertEquals("one", editor.text)
    }

    @Test fun aSecondFingerSendsTheWaitingActionBeforeItsOwnKey() = open {
        twoThumbs("Done", "a", primaryFirst = true)
        advance(100)
        assertEquals(listOf(EditorInfo.IME_ACTION_DONE), editor.actions)
        assertTrue("the second key is typed too: ${editor.text}", editor.text.endsWith("a", ignoreCase = true))
    }

    @Test fun aSecondFingerDoesNotSendAnActionWhoseStripIsOpen() = open(options = EditorInfo.IME_ACTION_SEND) {
        // Found by review on 11 Dec 2026: a draft was sent although the open strip had the new line chosen.
        twoThumbs("Send", "a", primaryFirst = true, beforeSecondMs = 400)
        advance(100)
        assertEquals("the strip had taken the decision: nothing is sent", emptyList<Int>(), editor.actions)
        assertTrue("the second key is typed: ${editor.text}", editor.text.endsWith("a", ignoreCase = true))
        assertFalse("and no new line is typed either", editor.text.contains("\n"))
    }

    @Test fun aSecondFingerDoesNotSendAnActionWhoseFingerHasLeftTheKey() = open(options = EditorInfo.IME_ACTION_SEND) {
        val (x, y) = center("Send")
        twoThumbs("Send", "a", primaryFirst = true, beforeSecondMs = 40, slideFirstTo = (x - 150f * density) to (y - 120f * density))
        advance(100)
        assertEquals("a release there sends nothing, so a second finger sends nothing", emptyList<Int>(), editor.actions)
    }

    @Test fun aOneLineFieldThatOnlyAsksAFullscreenKeyboardForLinesHasNoNewLine() =
        open(type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) {
            // TYPE_TEXT_FLAG_IME_MULTI_LINE says the field itself is one line. Odicto never shows a fullscreen editor.
            press("Done")
            assertEquals(listOf(EditorInfo.IME_ACTION_DONE), editor.actions)
            release("Done")
            assertFalse("Done" in keyboard.keysMarkedForHold())
        }

    @Test fun aOneLineFieldKeepsTheActionOnTouchDownAndHasNoNewLine() = open(type = InputType.TYPE_CLASS_TEXT) {
        press("Done")
        assertEquals(listOf(EditorInfo.IME_ACTION_DONE), editor.actions)
        advance(500)
        release("Done")
        advance(50)
        assertEquals(listOf(EditorInfo.IME_ACTION_DONE), editor.actions)
        assertEquals("one", editor.text)
        assertFalse("Done" in keyboard.keysMarkedForHold())
    }

    @Test fun aPlainEnterKeyIsUnchanged() = open(options = EditorInfo.IME_FLAG_NO_ENTER_ACTION) {
        press("Enter")
        advance(20)
        assertEquals("one\n", editor.text)
        release("Enter")
        assertFalse("Enter" in keyboard.keysMarkedForHold())
    }

    @Test fun theSendKeyOfAChatFieldAlsoTakesAHoldForANewLine() = open(options = EditorInfo.IME_ACTION_SEND) {
        press("Send")
        advance(400)
        release("Send")
        advance(50)
        assertEquals("one\n", editor.text)
        assertEquals(emptyList<Int>(), editor.actions)
    }

    @Test fun keysWithMoreBehindAHoldShowTheMark() = open {
        assertEquals(listOf(",", "Done"), keyboard.keysMarkedForHold())
    }

    @Test fun aScreenReaderGetsTheNewLineAsAnActionOfTheKey() = open {
        val (x, y) = center("Done")
        var key: android.view.View? = null
        for (r in 0 until keyboard.childCount) {
            val row = keyboard.getChildAt(r) as android.widget.LinearLayout
            for (c in 0 until row.childCount) if (row.getChildAt(c).contentDescription == "Done") key = row.getChildAt(c)
        }
        val node = AccessibilityNodeInfoCompat.obtain()
        androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(key!!, node)
        val action = node.actionList.single { it.label == "New line" }
        assertTrue(key!!.performAccessibilityAction(action.id, null))
        advance(50)
        assertEquals("one\n", editor.text)
        assertEquals(emptyList<Int>(), editor.actions)
        assertTrue(x > 0 && y > 0)
    }
}
