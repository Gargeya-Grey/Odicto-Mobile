package app.odicto.mobile.ime

import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import app.odicto.mobile.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The keys show the capital the keyboard is about to type, and the field decides whether there is one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoCapitalKeyboardTest {
    private class Fixture(initial: String, type: Int = InputType.TYPE_CLASS_TEXT, options: Int = 0, expanded: Boolean = true) : AutoCloseable {
        private val owner = Robolectric.buildService(OdictoImeService::class.java).create()
        val service: OdictoImeService = owner.get()
        val root: View = LayoutInflater.from(service).inflate(R.layout.ime_keyboard, null, false)
        val keyboard: OdictoKeyboardView = root.findViewById(R.id.ime_keyboard)
        var reads = 0
        val connection = object : BaseInputConnection(View(service), true) {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
                reads++
                return super.getTextBeforeCursor(length, flags)
            }
        }
        val controller = KeyboardController(service, root) { connection }

        init {
            connection.commitText(initial, 1)
            start(type, options)
            if (expanded) controller.onKeyboardPresentationChanged(true)
        }

        fun start(type: Int = InputType.TYPE_CLASS_TEXT, options: Int = 0) {
            controller.onStartInput(EditorInfo().apply {
                inputType = type
                imeOptions = options
                initialSelStart = text.length
                initialSelEnd = text.length
            })
            keyboard.measure(View.MeasureSpec.makeMeasureSpec((360 * service.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST))
            keyboard.layout(0, 0, keyboard.measuredWidth, keyboard.measuredHeight)
        }

        val text: String get() = connection.editable.toString()
        fun settle(ms: Long = 200) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

        fun cap(name: String): View {
            for (row in 0 until keyboard.childCount) {
                val line = keyboard.getChildAt(row) as LinearLayout
                for (column in 0 until line.childCount) if (line.getChildAt(column).contentDescription == name) return line.getChildAt(column)
            }
            throw AssertionError("no key described as $name")
        }

        fun has(name: String): Boolean = runCatching { cap(name) }.isSuccess

        fun tap(name: String) {
            val key = cap(name)
            val row = key.parent as View
            val x = row.left + key.left + key.width / 2f
            val y = row.top + key.top + key.height / 2f
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, action, x, y, 0)
                try { keyboard.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }

        override fun close() { controller.dispose(); owner.destroy() }
    }

    @Test fun anEmptyFieldShowsCapitalKeysBeforeTheFirstLetterAndSmallKeysAfterIt() {
        Fixture("").use { f ->
            assertFalse("nothing is claimed before the field has been asked", f.keyboard.autoShifted())
            f.settle()
            assertTrue(f.keyboard.autoShifted())
            assertTrue("the keys show the capital that will be typed", f.has("Q"))
            f.tap("Q")
            assertEquals("Q", f.text)
            assertFalse(f.keyboard.autoShifted())
            f.tap("q")
            assertEquals("Qq", f.text)
        }
    }

    @Test fun oneTapOnShiftRefusesTheCapitalAndASecondQuickTapLocksCapitals() {
        Fixture("").use { f ->
            f.settle()
            assertTrue(f.keyboard.autoShifted())
            f.tap("Shift")
            assertFalse(f.keyboard.autoShifted())
            f.settle()
            assertFalse("a refused capital is not offered again at the same place", f.keyboard.autoShifted())
            f.tap("q")
            assertEquals("q", f.text)
        }
        Fixture("").use { f ->
            f.settle()
            f.tap("Shift")
            f.tap("Shift")
            f.tap("Q")
            f.tap("W")
            assertEquals("the same double tap that locks from a shift the user set", "QW", f.text)
        }
    }

    @Test fun aManualShiftCanBeTurnedOffAfterTheDelayedCapitalAnswer() {
        Fixture("").use { f ->
            f.tap("Shift")
            assertTrue("manual Shift before the probe", f.has("Q"))
            f.settle(450)
            assertTrue(f.keyboard.autoShifted())
            f.tap("Shift")
            assertTrue("one tap turns off both the manual and automatic shift", f.has("q"))
            f.tap("q")
            assertEquals("q", f.text)
        }
    }

    @Test fun theEndOfASentenceTurnsTheKeysCapitalAtOnceWithoutAskingTheField() {
        Fixture("hi", expanded = false).use { f ->
            f.tap("w")
            assertEquals("hiw", f.text)
            f.tap("Space")
            assertFalse(f.keyboard.autoShifted())
            f.tap("Space")
            assertEquals("hiw. ", f.text)
            assertTrue(f.keyboard.autoShifted())
            val reads = f.reads
            f.controller.onKeyboardPresentationChanged(true)
            f.settle()
            assertEquals("the keyboard already knows what it typed", reads, f.reads)
            assertTrue(f.keyboard.autoShifted())
            f.tap("E")
            assertEquals("hiw. E", f.text)
            assertFalse(f.keyboard.autoShifted())
        }
    }

    @Test fun aCursorMovedIntoAWordTurnsTheCapitalOff() {
        Fixture("Done. ").use { f ->
            f.settle()
            assertTrue(f.keyboard.autoShifted())
            f.connection.setSelection(2, 2)
            f.controller.onSelectionChanged(2, 2)
            assertFalse("an unknown place shows small letters until it is known", f.keyboard.autoShifted())
            f.settle()
            assertFalse(f.keyboard.autoShifted())
            f.tap("q")
            assertEquals("Doqne. ", f.text)
        }
    }

    @Test fun identifierFieldsGetNoCapitalAndAreNotAskedForOne() {
        val identifiers = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS to 0,
        )
        for ((type, options) in identifiers) Fixture("", type, options).use { f ->
            f.settle()
            assertFalse("type $type", f.keyboard.autoShifted())
            assertEquals("type $type: no read for a capital that cannot happen", 0, f.reads)
            f.tap("q")
            assertEquals("type $type", "q", f.text)
        }
        val prose = listOf(
            InputType.TYPE_CLASS_TEXT to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS to EditorInfo.IME_ACTION_SEARCH,
        )
        for ((type, options) in prose) Fixture("", type, options).use { f ->
            f.settle()
            assertTrue("type $type options $options", f.keyboard.autoShifted())
            f.tap("Q")
            assertEquals("type $type options $options", "Q", f.text)
        }
    }

    @Test fun theFieldIsAskedOncePerPlaceOnlyWhileTheLettersShowAndNeverWhereReadingIsRefused() {
        Fixture("Done. ", expanded = false).use { f ->
            f.settle(1000)
            assertEquals("the letters are hidden: nothing to show, nothing to ask", 0, f.reads)
            assertFalse(f.keyboard.autoShifted())
            f.controller.onKeyboardPresentationChanged(true)
            assertEquals("never inside the call that opens the keys", 0, f.reads)
            f.settle()
            assertEquals(1, f.reads)
            assertTrue(f.keyboard.autoShifted())
            repeat(5) { f.controller.refreshSpelling(); f.settle() }
            assertEquals("one question per place", 1, f.reads)
        }
        for (type in listOf(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_CLASS_NUMBER)) {
            Fixture("", type).use { f ->
                f.settle(1000)
                assertEquals("type $type", 0, f.reads)
                assertFalse(f.keyboard.autoShifted())
            }
        }
        Fixture("", options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING).use { f ->
            f.settle(1000)
            assertEquals(0, f.reads)
        }
    }

    @Test fun theDelayedReadWaitsForTheLetterPageAndForPanelsToClose() {
        Fixture("Done. ").use { f ->
            f.tap("123")
            f.settle()
            assertEquals("no editor read on the number page", 0, f.reads)
            f.cap("#+=").performClick()
            f.settle()
            assertEquals("no editor read on the symbol page", 0, f.reads)
            f.cap("ABC").performClick()
            for (panelId in listOf(R.id.function_emoji, R.id.function_clipboard)) {
                val panel = f.root.findViewById<View>(panelId)
                panel.performClick()
                assertEquals(View.INVISIBLE, f.keyboard.visibility)
                f.controller.refreshSpelling()
                f.settle()
                assertEquals("no editor read under a panel", 0, f.reads)
                panel.performClick()
                assertEquals(View.VISIBLE, f.keyboard.visibility)
            }
            f.settle()
            assertEquals("the visible letter page can show the capital", 1, f.reads)
            assertTrue(f.keyboard.autoShifted())
        }
    }

    @Test fun focusingAFieldOfTheSameKindKeepsTheKeyViewsAndAnotherPageBuildsNewOnes() {
        Fixture("").use { f ->
            val q = f.cap("q")
            val space = f.cap("Space")
            f.start()
            f.start(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, EditorInfo.IME_ACTION_GO)
            assertSame("a field focus must not build the keys again", q, f.cap("q"))
            assertSame(space, f.cap("Space"))
            assertTrue("the Enter key still follows the new field", f.has("Go"))
            f.start(InputType.TYPE_CLASS_PHONE)
            assertTrue(f.has("#"))
            f.start()
            assertNotSame("a different page is a different set of keys", q, f.cap("q"))
            val rebuilt = f.cap("q")
            f.keyboard.refreshAppearance()
            assertNotSame("a size or font change still rebuilds", rebuilt, f.cap("q"))
        }
    }
}
