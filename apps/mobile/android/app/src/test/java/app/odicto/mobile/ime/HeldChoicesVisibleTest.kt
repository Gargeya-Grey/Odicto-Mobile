package app.odicto.mobile.ime

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import app.odicto.mobile.R
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.dictation.VoiceUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * What a held key offers is drawn above the finger, never under it. Before 24 Dec 2026 the quick-edit row (the
 * collapsed keyboard) drew it on the key itself, where the thumb hides it.
 * These tests draw the whole keyboard, so a parent that cuts the choices off fails them too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class HeldChoicesVisibleTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private inner class Fixture(expanded: Boolean, action: Int = EditorInfo.IME_ACTION_SEARCH) : AutoCloseable {
        private val previousVoice = VoiceSession.state.value
        private val owner = Robolectric.buildService(OdictoImeService::class.java).create()
        val root: View = LayoutInflater.from(owner.get()).inflate(R.layout.ime_keyboard, null, false)
        private val editor = BaseInputConnection(View(owner.get()), true)
        private val controller: KeyboardController
        private val expansion: KeyboardExpansion
        val keys: OdictoKeyboardView = root.findViewById(if (expanded) R.id.ime_keyboard else R.id.ime_quick_keys)
        val density = root.resources.displayMetrics.density

        init {
            VoiceSession.update { VoiceUi() }
            controller = KeyboardController(owner.get(), root) { editor }
            expansion = KeyboardExpansion(root, {}) {}
            controller.onStartInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_MULTI_LINE // no capitals, so nothing else is redrawn
                imeOptions = action
                initialSelStart = 0; initialSelEnd = 0
            })
            if (expanded) root.findViewById<View>(R.id.ime_keyboard_toggle).performClick()
            repeat(3) {
                descendants(root).forEach { it.forceLayout() }
                root.measure(View.MeasureSpec.makeMeasureSpec((411 * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((800 * density).toInt(), View.MeasureSpec.AT_MOST))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            }
            idle(500)
        }

        fun picture(): Bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }

        /** Where the view is drawn in the root, motion included. */
        private fun place(view: View, from: View): Pair<Float, Float> {
            var x = 0f; var y = 0f; var at = view
            while (at !== from) { x += at.x; y += at.y; at = at.parent as View }
            return x to y
        }

        fun touch(action: Int, key: View) {
            val (x, y) = place(key, keys)
            val event = MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, x + key.width / 2f, y + key.height / 2f, 0)
            keys.dispatchTouchEvent(event); event.recycle()
        }

        fun key(label: String) = descendants(keys).first { it !== keys && it.contentDescription?.toString().equals(label, true) }

        /** Holds [label] for [ms] and checks where the picture of the keyboard changed. */
        fun holdShowsAbove(label: String, ms: Long, wideAsDp: Float, offered: () -> Any?) {
            val key = key(label)
            val before = picture()
            touch(MotionEvent.ACTION_DOWN, key)
            idle(ms)
            assertTrue("$label offers something", offered() != null)
            val held = picture()
            val (x, y) = place(key, root)
            val top = y.toInt(); val left = x.toInt(); val right = (x + key.width).toInt(); val bottom = (y + key.height).toInt()
            var under = 0
            val columns = mutableSetOf<Int>()
            val rows = mutableSetOf<Int>()
            for (row in 0 until root.height) for (column in 0 until root.width) {
                if (before.getPixel(column, row) == held.getPixel(column, row)) continue
                if (row < top) { rows += row; columns += column }
                else if (row >= bottom || column !in left - 1..right) under++
            }
            touch(MotionEvent.ACTION_UP, key)
            assertEquals("$label: nothing is drawn beside or under the held key", 0, under)
            assertTrue("$label: the choices are drawn above the key, in full width", columns.size >= wideAsDp * density - 2)
            assertTrue("$label: the choices are drawn above the key, in full height", rows.size >= 40 * density)
        }

        override fun close() { expansion.dispose(); controller.dispose(); owner.destroy(); VoiceSession.update { previousVoice } }
    }

    @Test fun theCollapsedKeyboardShowsTheMarksAboveTheThumb() {
        for (label in listOf(",", ".")) Fixture(expanded = false).use { f ->
            f.holdShowsAbove(label, 250, 6 * 34f) { f.keys.visiblePunctuation() }
        }
    }

    @Test fun theCollapsedKeyboardShowsTheNewLineAndSearchAboveTheThumb() {
        Fixture(expanded = false).use { f -> f.holdShowsAbove("Search", 400, 2 * 34f) { f.keys.visibleHold() } }
    }

    @Test fun theLettersShowTheirChoicesAboveTheThumb() {
        for (label in listOf("q", "t", "p")) Fixture(expanded = true).use { f ->
            f.holdShowsAbove(label, 400, 2 * 34f) { f.keys.visibleHold() }
        }
    }

    @Test fun aPressedKeyOfTheNumberRowShowsItsDigitAboveTheThumb() {
        Fixture(expanded = true).use { f ->
            val key = f.key("5")
            val before = f.picture()
            f.touch(MotionEvent.ACTION_DOWN, key)
            val pressed = f.picture()
            f.touch(MotionEvent.ACTION_CANCEL, key)
            val rows = (0 until f.root.height).filter { row -> (0 until f.root.width).any { before.getPixel(it, row) != pressed.getPixel(it, row) } }
            assertTrue("the preview rises above the key, rows $rows", key.height > 0 && rows.last() - rows.first() > key.height * 1.5f)
        }
    }
}
