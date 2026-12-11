package app.odicto.mobile.ime

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * The strip a held comma opens. The full stop is the choice wherever the finger rests on the key, and another mark
 * needs a deliberate move. Before 11 Dec 2026 the strip chose by the finger's place on the key, so a thumb on the
 * right part of a wide comma key (a tablet) got the exclamation mark.
 */
@RunWith(RobolectricTestRunner::class)
class PunctuationStripViewTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val density get() = context.resources.displayMetrics.density

    private class Rig(val view: OdictoKeyboardView, val typed: MutableList<String>)

    private fun rig(widthDp: Int, quick: Boolean = false): Rig {
        val view = OdictoKeyboardView(context)
        if (quick) view.useQuickRow()
        view.measure(View.MeasureSpec.makeMeasureSpec((widthDp * density).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val typed = mutableListOf<String>()
        view.setOnKeyListener { typed += if (it.key == OdictoKeyboardView.Key.BACKSPACE) "<del>" else it.output }
        return Rig(view, typed)
    }

    private fun keys(view: View): List<View> = if (view is ViewGroup) (0 until view.childCount).flatMap { keys(view.getChildAt(it)) } else listOf(view)
    private fun comma(view: View): View = keys(view).first { it.contentDescription == "Comma" || it.contentDescription == "," }
    private fun left(key: View) = key.x + (key.parent as View).x
    private fun middleY(key: View) = key.y + (key.parent as View).y + key.height / 2f
    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, x, y, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun aHeldCommaChoosesTheFullStopWhereverTheFingerRestsOnTheKey() {
        for (widthDp in listOf(360, 412, 800, 1280)) {
            val r = rig(widthDp)
            val key = comma(r.view)
            val y = middleY(key)
            for (fraction in listOf(0.03f, 0.25f, 0.5f, 0.75f, 0.97f)) {
                val x = left(key) + key.width * fraction
                r.typed.clear()
                touch(r.view, MotionEvent.ACTION_DOWN, x, y)
                idle(250)
                // A resting finger still sends move events.
                touch(r.view, MotionEvent.ACTION_MOVE, x + 1f, y + 1f)
                assertEquals("width $widthDp dp, finger at $fraction of the key", ".", r.view.selectedPunctuation())
                touch(r.view, MotionEvent.ACTION_UP, x, y)
                assertEquals("width $widthDp dp, finger at $fraction of the key", listOf(",", "<del>", "."), r.typed)
            }
        }
    }

    @Test fun theStripLeavesTheScreenWhenTheFingerLifts() {
        // Found on the owner's phone on 11 Dec 2026: the full stop was typed and the strip stayed drawn over the keys,
        // because the release changed the state and asked for no redraw.
        for (quick in listOf(false, true)) {
            val r = rig(412, quick)
            val key = comma(r.view)
            val x = left(key) + key.width / 2f
            for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
                touch(r.view, MotionEvent.ACTION_DOWN, x, middleY(key))
                idle(250)
                touch(r.view, MotionEvent.ACTION_MOVE, x + 1f, middleY(key))
                assertEquals(".", r.view.selectedPunctuation())
                shadowOf(r.view).clearWasInvalidated()
                touch(r.view, end, x, middleY(key))
                assertNull("quick=$quick end=$end", r.view.visiblePunctuation())
                assertTrue("the keyboard is drawn again without the strip, quick=$quick end=$end", shadowOf(r.view).wasInvalidated())
            }
        }
    }

    @Test fun theQuickRowCommaAlsoChoosesTheFullStopFromAnyPartOfTheKey() {
        val r = rig(412, quick = true)
        val key = comma(r.view)
        for (fraction in listOf(0.05f, 0.5f, 0.95f)) {
            val x = left(key) + key.width * fraction
            touch(r.view, MotionEvent.ACTION_DOWN, x, middleY(key))
            idle(250)
            touch(r.view, MotionEvent.ACTION_MOVE, x + 1f, middleY(key) - 1f)
            assertEquals("finger at $fraction of the key", ".", r.view.selectedPunctuation())
            touch(r.view, MotionEvent.ACTION_UP, x, middleY(key))
        }
    }

    @Test fun aThumbThatRollsALittleKeepsTheFullStop() {
        val r = rig(800)
        val key = comma(r.view)
        val x = left(key) + key.width * 0.6f
        val y = middleY(key)
        touch(r.view, MotionEvent.ACTION_DOWN, x, y)
        idle(250)
        for (dp in listOf(6f, 12f, 18f, -10f, 0f)) {
            touch(r.view, MotionEvent.ACTION_MOVE, x + dp * density, y + 5f * density)
            assertEquals("after a move of $dp dp", ".", r.view.selectedPunctuation())
        }
        touch(r.view, MotionEvent.ACTION_UP, x, y)
        assertEquals(listOf(",", "<del>", "."), r.typed)
    }

    @Test fun anotherMarkNeedsADeliberateMoveAndSoDoesTheWayBack() {
        val r = rig(412)
        val key = comma(r.view)
        val x = left(key) + key.width / 2f
        val y = middleY(key)
        fun at(dp: Float): String? { touch(r.view, MotionEvent.ACTION_MOVE, x + dp * density, y); return r.view.selectedPunctuation() }
        touch(r.view, MotionEvent.ACTION_DOWN, x, y)
        idle(250)
        assertEquals("just past the middle between two cells is not yet a choice", ".", at(20f))
        assertEquals("!", at(24f))
        assertEquals("a small move back keeps the new mark", "!", at(14f))
        assertEquals(".", at(10f))
        assertEquals("!", at(34f))
        assertEquals("?", at(68f))
        assertEquals("'", at(170f))
        assertEquals("the last mark stays chosen past the end of the strip", "'", at(400f))
        touch(r.view, MotionEvent.ACTION_UP, x + 170f * density, y)
        assertEquals(listOf(",", "<del>", "'"), r.typed)
    }

    @Test fun aTapThatDriftsNearTheEdgeOfTheKeyStaysAComma() {
        for (widthDp in listOf(412, 1280)) {
            val r = rig(widthDp)
            val key = comma(r.view)
            val x = left(key) + key.width - 2f
            val y = middleY(key)
            touch(r.view, MotionEvent.ACTION_DOWN, x, y)
            idle(40)
            touch(r.view, MotionEvent.ACTION_MOVE, x + 12f * density, y)
            assertNull("width $widthDp dp: a drift of 12 dp is not a slide", r.view.visiblePunctuation())
            touch(r.view, MotionEvent.ACTION_UP, x + 12f * density, y)
            assertEquals("width $widthDp dp", listOf(","), r.typed)
        }
    }

    @Test fun aQuickSlideChoosesByItsDistanceFromTheTouch() {
        val r = rig(412)
        val key = comma(r.view)
        val x = left(key) + key.width * 0.8f
        val y = middleY(key)
        touch(r.view, MotionEvent.ACTION_DOWN, x, y)
        idle(30)
        touch(r.view, MotionEvent.ACTION_MOVE, x + 36f * density, y)
        assertEquals("one cell to the right of the touch", "!", r.view.selectedPunctuation())
        touch(r.view, MotionEvent.ACTION_MOVE, x + 70f * density, y)
        assertEquals("?", r.view.selectedPunctuation())
        touch(r.view, MotionEvent.ACTION_UP, x + 70f * density, y)
        assertEquals(listOf(",", "<del>", "?"), r.typed)
    }

    @Test fun aSlideStraightUpOpensTheStripOnTheFullStop() {
        val r = rig(800)
        val key = comma(r.view)
        val x = left(key) + key.width * 0.9f
        val y = middleY(key)
        touch(r.view, MotionEvent.ACTION_DOWN, x, y)
        idle(30)
        touch(r.view, MotionEvent.ACTION_MOVE, x + 3f * density, y - 32f * density)
        assertEquals(".", r.view.selectedPunctuation())
        touch(r.view, MotionEvent.ACTION_UP, x + 3f * density, y - 32f * density)
    }
}
