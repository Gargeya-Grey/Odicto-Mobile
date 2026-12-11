package app.odicto.mobile.ime

import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import app.odicto.mobile.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The bottom rail. Its buttons sit in the two corners, so the strip under the space bar opens nothing on a low tap,
 * and a corner button answers from the edge of the screen.
 */
@RunWith(RobolectricTestRunner::class)
class UtilityDockTest {
    private class Rig(val root: View, val rail: UtilityDock, val keyboard: OdictoKeyboardView, val density: Float)

    private fun rig(widthDp: Int, run: Rig.() -> Unit) {
        val owner = Robolectric.buildService(OdictoImeService::class.java).create()
        try {
            val service = owner.get()
            val root = LayoutInflater.from(service).inflate(R.layout.ime_keyboard, null, false)
            KeyboardController(service, root) { null }
            val density = service.resources.displayMetrics.density
            root.measure(View.MeasureSpec.makeMeasureSpec((widthDp * density).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            val rail = root.findViewById<UtilityDock>(R.id.function_row)
            assertTrue("the rail is laid out", rail.height > 0 && rail.width > 0)
            Rig(root, rail, root.findViewById(R.id.ime_keyboard), density).run()
        } finally {
            owner.destroy()
        }
    }

    private fun Rig.buttons() = (0 until rail.childCount).map(rail::getChildAt).filter { it is ImageButton && it.visibility == View.VISIBLE }
    private fun Rig.button(id: Int): View = rail.findViewById(id)

    /** The buttons a touch reaches. A view outside a window posts its click and never runs it, so the touch is recorded. */
    private fun Rig.record(): List<Int> {
        val hits = mutableListOf<Int>()
        buttons().forEach { b -> b.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) hits += b.id; true } }
        return hits
    }

    private fun Rig.tap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            try { rail.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun thePanelsSitInTheLeftCornerAndTheSwitchInTheRightCorner() {
        for (widthDp in listOf(360, 412, 800)) rig(widthDp) {
            val edge = 8f * density
            assertTrue("emoji at the left edge, width $widthDp", button(R.id.function_emoji).left <= edge)
            assertTrue("clipboard beside it", button(R.id.function_clipboard).left == button(R.id.function_emoji).right)
            assertTrue("switch at the right edge, width $widthDp", rail.width - button(R.id.function_switch).right <= edge)
        }
    }

    @Test fun nothingOnTheRailLiesUnderTheMiddleOfTheSpaceBar() {
        for (widthDp in listOf(360, 412, 800)) rig(widthDp) {
            val spaces = (0 until keyboard.childCount).flatMap { r ->
                val row = keyboard.getChildAt(r) as android.view.ViewGroup
                (0 until row.childCount).map(row::getChildAt).filter { it.contentDescription == "Space" }
            }
            assertTrue(spaces.isNotEmpty() && spaces.all { it.width > 100 * density })
            for (space in spaces) {
                // The middle half of each space bar: where a thumb aims.
                val from = space.left + space.width * 0.25f
                val to = space.left + space.width * 0.75f
                for (b in buttons()) assertTrue("width $widthDp: ${b.contentDescription} under the space bar", b.right <= from || b.left >= to)
            }
        }
    }

    @Test fun aLowTapUnderTheSpaceBarOpensNothing() = rig(412) {
        val hits = record()
        for (y in listOf(1f, rail.height / 2f, rail.height - 1f)) tap(rail.width / 2f, y)
        assertEquals(emptyList<Int>(), hits)
    }

    @Test fun aCornerButtonAnswersFromTheScreenEdgeAndTheFullHeight() = rig(412) {
        val hits = record()
        tap(0f, 0f)
        tap(0f, rail.height - 1f)
        tap(rail.width - 1f, 0f)
        tap(rail.width - 1f, rail.height - 1f)
        assertEquals(listOf(R.id.function_emoji, R.id.function_emoji, R.id.function_switch, R.id.function_switch), hits)
    }

    @Test fun everyButtonKeepsARealTouchSizeAndANarrowRailClipsNone() {
        rig(412) { for (b in buttons()) assertTrue("${b.contentDescription} is ${b.width / density}dp wide", b.width >= 48f * density) }
        rig(150) {
            rail.findViewById<View>(R.id.function_mic).visibility = View.VISIBLE
            root.measure(View.MeasureSpec.makeMeasureSpec((150 * density).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            val shown = buttons()
            assertEquals(4, shown.size)
            assertTrue(shown.all { it.width > 0 && it.right <= rail.width })
        }
    }
}
