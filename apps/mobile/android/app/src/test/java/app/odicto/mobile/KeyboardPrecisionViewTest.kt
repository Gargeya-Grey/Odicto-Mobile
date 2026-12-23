package app.odicto.mobile

import android.content.Context
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.ime.OdictoKeyboardView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class KeyboardPrecisionViewTest {
    @org.junit.Before fun preciseTargets() = kotlinx.coroutines.runBlocking {
        app.odicto.mobile.storage.VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(keys = app.odicto.mobile.storage.KeySettings(tapTolerance = 0)))
    }
    @org.junit.After fun restoreTargets() = kotlinx.coroutines.runBlocking {
        app.odicto.mobile.storage.VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings())
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun layout(view: View, dp: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec((dp * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
    private fun keys(view: View): List<View> = if (view is ViewGroup) (0 until view.childCount).flatMap { keys(view.getChildAt(it)) } else listOf(view)
    private fun key(view: View, name: String) = keys(view).first { it.contentDescription == name }
    private fun point(view: View): Pair<Float, Float> {
        val parent = view.parent as View
        return view.x + parent.x + view.width / 2f to view.y + parent.y + view.height / 2f
    }
    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }
    @Test fun gapsAndOutsideNeverChooseNearestKey() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val pressed = mutableListOf<String>()
        view.setOnKeyListener { pressed += it.output }
        val q = key(view, "q")
        val p = point(q)
        for (x in listOf(-0.1f, 0f, (q.x + q.width), view.width.toFloat())) {
            touch(view, MotionEvent.ACTION_DOWN, x, p.second)
            touch(view, MotionEvent.ACTION_UP, x, p.second)
        }
        assertTrue(pressed.isEmpty())
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        assertEquals(listOf("q"), pressed)
    }
    @Test fun everyWidePageHasTwoThumbSpacesAndInertCenter() {
        val view = OdictoKeyboardView(context)
        val pressed = mutableListOf<String>()
        view.setOnKeyListener { pressed += it.output }
        for (page in OdictoKeyboardView.Page.entries.filterNot { it.isNumpad }) {
            view.showPage(page)
            layout(view, 616)
            val spaces = keys(view).filter { it.contentDescription == "Space" }
            assertEquals(2, spaces.size)
            spaces.forEach {
                val p = point(it)
                touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
                touch(view, MotionEvent.ACTION_UP, p.first, p.second)
            }
            assertEquals(listOf(" ", " "), pressed)
            pressed.clear()
            for (row in 0 until view.childCount) {
                val line = view.getChildAt(row)
                touch(view, MotionEvent.ACTION_DOWN, view.width / 2f, line.y + line.height / 2f)
                touch(view, MotionEvent.ACTION_UP, view.width / 2f, line.y + line.height / 2f)
            }
            assertTrue(pressed.isEmpty())
        }
        layout(view, 615)
        assertEquals(1, keys(view).count { it.contentDescription == "Space" })
    }
    @Test fun busyStateKeepsShortSpaceTapButSuppressesDragging() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val pressed = mutableListOf<String>()
        view.setOnKeyListener { pressed += it.output }
        view.setDragListener({ _, _ -> fail("busy cursor dispatch") }, { false })
        val p = point(key(view, "Space"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        touch(view, MotionEvent.ACTION_MOVE, p.first + 1, p.second)
        touch(view, MotionEvent.ACTION_UP, p.first + 1, p.second)
        assertEquals(listOf(" "), pressed)
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        touch(view, MotionEvent.ACTION_MOVE, p.first + 30 * context.resources.displayMetrics.density, p.second)
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        assertEquals(listOf(" "), pressed)
    }

    @Test fun holdArmsAt250msAndMovesInFourDpWithoutSpace() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val pressed = mutableListOf<String>()
        val moves = mutableListOf<Int>()
        view.setOnKeyListener { pressed += it.output }
        view.setDragListener({ x, y -> assertEquals(0, y); moves += x }, { true })
        val p = point(key(view, "Space"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        val x = p.first + 4 * context.resources.displayMetrics.density
        touch(view, MotionEvent.ACTION_MOVE, x, p.second)
        touch(view, MotionEvent.ACTION_UP, x, p.second)
        assertEquals(listOf(1), moves)
        assertTrue(pressed.isEmpty())
    }
    private val cellPx get() = 34f * context.resources.displayMetrics.density

    @Test fun theJadeActionKeyDrawsItsLabelInTheOnAccentInk() {
        val view = OdictoKeyboardView(context)
        view.useQuickRow()
        view.setEnterAction(app.odicto.mobile.ime.ImeActions.Kind.SEND)
        layout(view, 400)
        val inks = mutableMapOf<String, Int>()
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(object : android.graphics.Canvas(bitmap) {
            override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) {
                inks[text] = paint.color
                super.drawText(text, x, y, paint)
            }
        })
        bitmap.recycle()
        assertEquals("dark ink on jade was unreadable in the light theme", context.getColor(R.color.odicto_on_accent), inks["Send"])
        assertEquals("the other keys keep the label ink", context.getColor(R.color.odicto_key_label), inks[","])
    }

    @Test fun holdOpensAt300msWithTheSymbolUnderTheFingerAndAcceptsOnlyOnRelease() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val pressed = mutableListOf<String>()
        var captures = 0
        val accepted = mutableListOf<String>()
        var dispatched: OdictoKeyboardView.KeySpec? = null
        view.setOnKeyListener { pressed += it.output; dispatched = it }
        view.setHoldChoiceListener { spec ->
            assertSame(dispatched, spec)
            assertEquals("g", spec.output)
            captures++
            val accept: (String) -> Boolean = { accepted += it; false }
            accept
        }
        val p = point(key(view, "g"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        assertEquals(listOf("g"), pressed)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(299))
        assertEquals("g", view.visiblePreview())
        assertNull(view.visibleHold())
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        assertTrue("a tap never replaces its letter", accepted.isEmpty())
        assertEquals("taps do not prepare a replacement", 0, captures)
        assertNull(view.visiblePreview())

        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(299))
        assertNull(view.visibleHold())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(listOf("&", "G"), view.visibleHold())
        assertEquals("the symbol is the choice under the finger", "&", view.selectedHold())
        assertNull("the strip replaces the pressed-key preview", view.visiblePreview())
        assertTrue(accepted.isEmpty())
        val drawn = mutableListOf<String>()
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(object : android.graphics.Canvas(bitmap) {
            override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) {
                drawn += text
                super.drawText(text, x, y, paint)
            }
        })
        bitmap.recycle()
        assertEquals("the key's corner hint and the strip both show the symbol", 2, drawn.count { it == "&" })
        assertEquals("the strip offers the capital", 1, drawn.count { it == "G" })
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        assertEquals(listOf("&"), accepted)
        assertNull(view.visibleHold())
        assertEquals(1, captures)
        assertEquals(listOf("g", "g"), pressed)
    }

    @Test fun aShortSlideChoosesTheCapitalAndSlidingOffKeepsTheLetter() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val accepted = mutableListOf<String>()
        view.setHoldChoiceListener { val accept: (String) -> Boolean = { accepted += it; true }; accept }
        val p = point(key(view, "g"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        touch(view, MotionEvent.ACTION_MOVE, p.first + cellPx, p.second)
        assertEquals("G", view.selectedHold())
        touch(view, MotionEvent.ACTION_MOVE, p.first, p.second)
        assertEquals("sliding back selects the symbol again", "&", view.selectedHold())
        touch(view, MotionEvent.ACTION_MOVE, p.first + cellPx, p.second)
        touch(view, MotionEvent.ACTION_UP, p.first + cellPx, p.second)
        assertEquals(listOf("G"), accepted)

        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        touch(view, MotionEvent.ACTION_MOVE, p.first + cellPx * 4, p.second)
        assertNotNull("the strip stays open so the finger can come back", view.visibleHold())
        assertNull(view.selectedHold())
        touch(view, MotionEvent.ACTION_UP, p.first + cellPx * 4, p.second)
        assertEquals("a release off the strip keeps the letter", listOf("G"), accepted)
    }

    @Test fun theSymbolStaysUnderTheFingerAtTheScreenEdgeAndCapitalsOfferOnlyTheSymbol() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val accepted = mutableListOf<String>()
        view.setHoldChoiceListener { val accept: (String) -> Boolean = { accepted += it; true }; accept }
        val p = point(key(view, "p"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals("the strip has no room to the right of P, so the capital goes left", listOf("P", "}"), view.visibleHold())
        assertEquals("}", view.selectedHold())
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        assertEquals(listOf("}"), accepted)

        view.setShifted(true)
        val a = point(key(view, "A"))
        touch(view, MotionEvent.ACTION_DOWN, a.first, a.second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(listOf("@"), view.visibleHold())
        touch(view, MotionEvent.ACTION_UP, a.first, a.second)
        assertEquals(listOf("}", "@"), accepted)
    }

    @Test fun steadyHoldAtEitherEndOfAWideKeyStillChoosesTheSymbol() {
        val view = OdictoKeyboardView(context)
        layout(view, 1200)
        val accepted = mutableListOf<String>()
        view.setHoldChoiceListener { { accepted += it; true } }
        val g = key(view, "g")
        val center = point(g)
        assertTrue("the key is wider than a hold cell", g.width > cellPx)
        for (offset in listOf(-0.45f, 0.45f)) {
            val x = center.first + offset * g.width
            touch(view, MotionEvent.ACTION_DOWN, x, center.second)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            touch(view, MotionEvent.ACTION_UP, x, center.second)
        }
        assertEquals(listOf("&", "&"), accepted)
    }

    @Test fun movingAwayBeforeItOpensOrChangingPageCancelsTheHold() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        var accepts = 0
        view.setHoldChoiceListener { val accept: (String) -> Boolean = { accepts++; true }; accept }
        val p = point(key(view, "q"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        touch(view, MotionEvent.ACTION_MOVE, -1f, -1f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertNull("a finger that left the key before the hold does not open it", view.visibleHold())
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        view.showPage(OdictoKeyboardView.Page.NUMBERS)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        assertEquals(0, accepts)
    }

    @Test fun everyLetterHoldSymbolSitsAtTheSamePlaceOnTheNumberPage() {
        val view = OdictoKeyboardView(context)
        layout(view, 400)
        val places = "qwertyuiopasdfghjklzxcvbnm".associate { letter ->
            val cap = key(view, letter.toString())
            letter to ((cap.parent as View).y to cap.x)
        }
        view.showPage(OdictoKeyboardView.Page.NUMBERS)
        layout(view, 400)
        for ((letter, place) in places) {
            val symbol = app.odicto.mobile.ime.HoldSymbols.symbolFor(letter.toString())!!
            val cap = key(view, symbol)
            assertEquals("$letter and $symbol share a row", place.first, (cap.parent as View).y)
            assertEquals("$letter and $symbol share a column", place.second, cap.x)
        }
    }

    @Test fun forgivingToleranceGivesTheEmptyEndsOfTheHomeRowToAAndL() = kotlinx.coroutines.runBlocking {
        val pressed = mutableListOf<String>()
        fun tapEnds(rtl: Boolean = false): List<String> {
            val view = OdictoKeyboardView(context)
            view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            layout(view, 400)
            pressed.clear()
            view.setOnKeyListener { pressed += it.output }
            val a = key(view, "a")
            val l = key(view, "l")
            val y = point(a).second
            val first = minOf(a.x, l.x)
            val last = maxOf(a.x + a.width, l.x + l.width)
            for (x in listOf(1f, first / 2f, (view.width + last) / 2f, view.width - 1f)) {
                touch(view, MotionEvent.ACTION_DOWN, x, y)
                touch(view, MotionEvent.ACTION_UP, x, y)
            }
            // The rows above and below keep their own keys: the reach never crosses a row.
            val q = point(key(view, "q"))
            val qSide = if (rtl) view.width - 0.5f else 0f
            touch(view, MotionEvent.ACTION_DOWN, qSide, q.second)
            touch(view, MotionEvent.ACTION_UP, qSide, q.second)
            return pressed.toList()
        }
        for (tolerance in 0..1) {
            app.odicto.mobile.storage.VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(keys = app.odicto.mobile.storage.KeySettings(tapTolerance = tolerance)))
            assertEquals("tolerance $tolerance keeps the empty slots inert", emptyList<String>(), tapEnds())
        }
        app.odicto.mobile.storage.VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(keys = app.odicto.mobile.storage.KeySettings(tapTolerance = 2)))
        assertEquals(listOf("a", "a", "l", "l", "q"), tapEnds())
        assertEquals("the ends stay distinct when the row is mirrored", listOf("l", "l", "a", "a", "q"), tapEnds(rtl = true))
    }

    @Test fun constrainedLandscapeHeightKeepsEveryRowInsideView() {
        val view = OdictoKeyboardView(context)
        val density = context.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((700 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((180 * density).toInt(), View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertTrue(view.getChildAt(view.childCount - 1).bottom <= view.height)
    }

    /**
     * One layout as a window does it: the first pass offers all the room there is, the next ones the height that
     * came out of it, and the last one fixes it. Returns the height of every row after each pass.
     */
    private fun layoutInWindow(view: OdictoKeyboardView, room: Int, fixed: Int? = null): List<List<Int>> {
        val width = View.MeasureSpec.makeMeasureSpec((400 * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY)
        val passes = mutableListOf<List<Int>>()
        fun pass(size: Int, mode: Int) {
            view.measure(width, View.MeasureSpec.makeMeasureSpec(size, mode))
            passes += (0 until view.childCount).map { view.getChildAt(it).measuredHeight }
        }
        pass(room, View.MeasureSpec.AT_MOST)
        pass(view.measuredHeight, View.MeasureSpec.AT_MOST)
        pass(fixed ?: view.measuredHeight, View.MeasureSpec.EXACTLY)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return passes
    }

    @Test @org.robolectric.annotation.Config(qualifiers = "420dpi")
    fun everyPassOfOneLayoutGivesTheSameRowsAndTheyFillTheGrid() = kotlinx.coroutines.runBlocking {
        for (size in listOf("small", "medium", "large")) {
            app.odicto.mobile.storage.VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(keys = app.odicto.mobile.storage.KeySettings(keySize = size)))
            for (page in OdictoKeyboardView.Page.entries) for (room in listOf(2000, 500, 471)) {
                val view = OdictoKeyboardView(context).apply { showPage(page) }
                val passes = layoutInWindow(view, room)
                assertEquals("$size $page in $room", 1, passes.distinct().size)
                assertEquals("$size $page in $room", view.measuredHeight, passes.last().sum())
                assertTrue("$size $page in $room", view.measuredHeight <= room)
            }
        }
    }

    /** The window lays the keyboard out again for many reasons: a suggestion, a status line, a field that starts again. */
    @Test fun aNewLayoutOfTheSameSizeKeepsTheKeyThatIsHeld() {
        for (fixed in listOf(null, 180)) {
            val view = OdictoKeyboardView(context)
            layoutInWindow(view, 800, fixed)
            val pressed = mutableListOf<String>()
            view.setOnKeyListener { pressed += it.output }
            val space = point(key(view, "Space"))
            touch(view, MotionEvent.ACTION_DOWN, space.first, space.second)
            layoutInWindow(view, 800, fixed)
            touch(view, MotionEvent.ACTION_UP, space.first, space.second)
            assertEquals("height $fixed", listOf(" "), pressed)
        }
    }

    @Test fun resizingCancelsPendingSpaceAndRebuildsBottomWidths() {
        val view = OdictoKeyboardView(context)
        layout(view, 700)
        val pressed = mutableListOf<String>()
        view.setOnKeyListener { pressed += it.output }
        val p = point(key(view, "Space"))
        touch(view, MotionEvent.ACTION_DOWN, p.first, p.second)
        layout(view, 400)
        touch(view, MotionEvent.ACTION_UP, p.first, p.second)
        assertTrue(pressed.isEmpty())
        val enter = key(view, "Enter")
        assertTrue(enter.right <= view.width)
    }
}
