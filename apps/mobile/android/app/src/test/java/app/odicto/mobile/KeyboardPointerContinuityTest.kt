package app.odicto.mobile

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.ime.KeyLatencyProbe
import app.odicto.mobile.ime.OdictoKeyboardView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class KeyboardPointerContinuityTest {
    private class Trial {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = OdictoKeyboardView(context)
        val output = mutableListOf<OdictoKeyboardView.KeySpec>()
        private var downTime = 0L
        init {
            view.measure(View.MeasureSpec.makeMeasureSpec((400 * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.setOnKeyListener { output += it }
        }
        fun key(name: String): View {
            fun leaves(v: View): List<View> = if (v is ViewGroup) (0 until v.childCount).flatMap { leaves(v.getChildAt(it)) } else listOf(v)
            return leaves(view).first { it.contentDescription == name }
        }
        fun send(action: Int, vararg fingers: Pair<Int, String>) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val properties = fingers.map { (id, _) -> MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
            val coords = fingers.map { (_, name) ->
                val cap = key(name)
                val row = cap.parent as View
                MotionEvent.PointerCoords().apply { x = row.x + cap.x + cap.width / 2f; y = row.y + cap.y + cap.height / 2f; pressure = 1f; size = 1f }
            }.toTypedArray()
            val event = MotionEvent.obtain(downTime, now, action, fingers.size, properties, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        fun ordinals() = output.filter { it.key == OdictoKeyboardView.Key.BACKSPACE }.map { it.repeatOrdinal }
    }

    @Test fun geometryChangesCancelEveryHoldAndPreservePage() {
        for (change in listOf("wide", "narrow", "orientation", "padding", "density")) {
            for (name in listOf("Space", "q", ",", "Backspace", "secondary")) for (wait in listOf(0L, 310L)) {
                val t = Trial()
                fun resize(width: Int) {
                    t.view.requestLayout()
                    t.view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    t.view.layout(0, 0, t.view.measuredWidth, t.view.measuredHeight)
                }
                val width = (824 * t.context.resources.displayMetrics.density).toInt()
                resize(width)
                t.view.setHoldChoiceListener { { fail("stale hold choice accepted"); false } }
                t.view.setDragListener({ _, _ -> fail("stale cursor movement") }, { true })
                val primary = if (name == "secondary") "q" else name
                t.send(MotionEvent.ACTION_DOWN, 7 to primary)
                if (name == "secondary") t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "q", 12 to "Backspace")
                t.advance(wait)
                val before = t.output.toList()
                val oldCap = t.key(primary)
                val metrics = t.context.resources.displayMetrics
                val oldDensity = metrics.density
                val config = t.context.resources.configuration
                val oldOrientation = config.orientation
                try {
                    when (change) {
                        "orientation" -> {
                            config.orientation = if (oldOrientation == 2) 1 else 2
                            t.view.dispatchConfigurationChanged(config)
                        }
                        "padding" -> t.view.setPadding(9, 3, 13, 5)
                        "density" -> metrics.density = oldDensity * 1.1f
                    }
                    resize(when (change) { "wide" -> width + 100; "narrow" -> (400 * oldDensity).toInt(); else -> width })
                    assertNotSame(oldCap, t.key(primary))
                    t.advance(500)
                    t.send(MotionEvent.ACTION_MOVE, 7 to primary)
                    t.send(MotionEvent.ACTION_UP, 7 to primary)
                    if (name == "secondary") t.send(MotionEvent.ACTION_UP, 12 to "Backspace")
                    assertEquals("$change/$name/$wait", before, t.output)
                    assertNull(t.view.visiblePreview())
                    t.send(MotionEvent.ACTION_DOWN, 20 to "q")
                    t.send(MotionEvent.ACTION_UP, 20 to "q")
                    assertEquals(before.size + 1, t.output.size)
                    t.view.showPage(OdictoKeyboardView.Page.SYMBOLS)
                    resize(width)
                    t.view.setPadding(1, 2, 3, 4)
                    resize(width)
                    assertNotNull(t.key("₹"))
                } finally {
                    metrics.density = oldDensity
                    config.orientation = oldOrientation
                    t.view.cancelTouch()
                }
            }
        }
    }

    @Test fun blockedGateRetainsHoldAndOrdinalUntilEvidenceReturns() {
        val t = Trial()
        var ready = false
        var attempts = 0
        t.view.setBackspaceRepeatGate { attempts++; ready }
        t.send(MotionEvent.ACTION_DOWN, 7 to "Backspace")
        KeyLatencyProbe.snapshot(clear = true)
        t.advance(260)
        assertFalse(KeyLatencyProbe.snapshot().any { it.metric == KeyLatencyProbe.Metric.VIBRATION_API })
        assertEquals(listOf(0), t.ordinals())
        assertEquals(1, attempts)
        ready = true
        t.advance(42)
        assertEquals(listOf(0, 1), t.ordinals())
        t.send(MotionEvent.ACTION_UP, 7 to "Backspace")
        t.advance(500)
        assertEquals(listOf(0, 1), t.ordinals())
    }

    @Test fun secondaryReleaseClearsItsVisualWithoutClearingPrimary() {
        val t = Trial()
        t.send(MotionEvent.ACTION_DOWN, 7 to "q")
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "q", 12 to "w")
        assertTrue(t.key("q").isPressed)
        assertTrue(t.key("w").isPressed)
        t.send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 7 to "q", 12 to "w")
        assertFalse(t.key("w").isPressed)
        assertTrue(t.key("q").isPressed)
        t.send(MotionEvent.ACTION_UP, 7 to "q")
        assertFalse(t.key("q").isPressed)
        assertEquals(listOf("q", "w"), t.output.map { it.output })
    }

    @Test fun primaryReleaseDoesNotTransferHoldAndNewContactCanOwnNextHold() {
        val t = Trial()
        t.send(MotionEvent.ACTION_DOWN, 7 to "Backspace")
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "Backspace", 12 to "q")
        t.send(MotionEvent.ACTION_POINTER_UP, 7 to "Backspace", 12 to "q")
        t.send(MotionEvent.ACTION_MOVE, 12 to "q")
        t.advance(500)
        assertEquals(listOf(0), t.ordinals())
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 12 to "q", 20 to "Backspace")
        t.advance(260)
        assertEquals(listOf(0, 0, 1), t.ordinals())
        t.send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 12 to "q", 20 to "Backspace")
        t.send(MotionEvent.ACTION_UP, 12 to "q")
        t.advance(500)
        assertEquals(listOf(0, 0, 1), t.ordinals())
        assertFalse(t.key("q").isPressed)
    }

    @Test fun liftingOwnerNeverTransfersRepeatToAnotherHeldBackspaceContact() {
        val t = Trial()
        t.send(MotionEvent.ACTION_DOWN, 7 to "Backspace")
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "Backspace", 12 to "Backspace")
        t.send(MotionEvent.ACTION_POINTER_UP, 7 to "Backspace", 12 to "Backspace")
        t.advance(500)
        assertEquals(listOf(0, 0), t.ordinals())
        assertTrue(t.key("Backspace").isPressed)
        t.send(MotionEvent.ACTION_UP, 12 to "Backspace")
        assertFalse(t.key("Backspace").isPressed)
    }

    @Test fun secondaryBackspaceOwnsRepeatAcrossPrimaryLift() {
        val t = Trial()
        t.send(MotionEvent.ACTION_DOWN, 7 to "q")
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "q", 12 to "Backspace")
        t.send(MotionEvent.ACTION_POINTER_UP, 7 to "q", 12 to "Backspace")
        t.advance(260)
        assertEquals(listOf(0, 1), t.ordinals())
        t.send(MotionEvent.ACTION_UP, 12 to "Backspace")
        t.advance(500)
        assertEquals(listOf(0, 1), t.ordinals())
    }

    @Test fun gateCancellationCannotDispatchOrReschedule() {
        val t = Trial()
        var attempts = 0
        t.view.setBackspaceRepeatGate { attempts++; t.view.stopRepeating(); true }
        t.send(MotionEvent.ACTION_DOWN, 7 to "Backspace")
        t.advance(1000)
        assertEquals(listOf(0), t.ordinals())
        assertEquals(1, attempts)
        t.send(MotionEvent.ACTION_CANCEL, 7 to "Backspace")
    }

    @Test fun slowDispatchSkipsDeadlinesWithoutAddingCallbackDurationToCadence() {
        val t = Trial()
        val times = mutableListOf<Long>()
        t.view.setOnKeyListener {
            t.output += it
            if (it.repeatOrdinal > 0) {
                times += SystemClock.uptimeMillis()
                if (it.repeatOrdinal == 1) org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            }
        }
        val start = SystemClock.uptimeMillis()
        t.send(MotionEvent.ACTION_DOWN, 7 to "Backspace")
        t.advance(260)
        assertEquals(listOf(start + 260), times)
        t.advance(25)
        assertEquals(listOf(start + 260), times)
        t.advance(1)
        assertEquals(listOf(start + 260, start + 386), times)
        t.send(MotionEvent.ACTION_UP, 7 to "Backspace")
    }

    @Test fun initialDispatchCancellationCannotBeRearmedAfterCallback() {
        val t = Trial()
        t.view.setOnKeyListener { t.output += it; t.view.stopRepeating() }
        t.send(MotionEvent.ACTION_DOWN, 7 to "Backspace")
        t.advance(1000)
        assertEquals(listOf(0), t.ordinals())
        t.send(MotionEvent.ACTION_UP, 7 to "Backspace")
    }

    @Test fun bothThumbsOnSameKeyRetainVisualUntilLastRelease() {
        val t = Trial()
        t.send(MotionEvent.ACTION_DOWN, 7 to "q")
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "q", 12 to "q")
        t.send(MotionEvent.ACTION_POINTER_UP, 7 to "q", 12 to "q")
        assertTrue(t.key("q").isPressed)
        t.send(MotionEvent.ACTION_UP, 12 to "q")
        assertFalse(t.key("q").isPressed)
        assertEquals(listOf("q", "q"), t.output.map { it.output })
    }

    /** Two thumbs that overlap type in the order they landed: the space is not lost, and not late. */
    @Test fun otherThumbTypesAfterThePendingSpaceAndNeverCancelsIt() {
        for (spaceLiftsFirst in listOf(false, true)) {
            val t = Trial()
            t.send(MotionEvent.ACTION_DOWN, 7 to "Space")
            assertTrue("a space waits for its release while it may still become a cursor drag", t.output.isEmpty())
            t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "Space", 12 to "q")
            assertEquals(listOf(" ", "q"), t.output.map { it.output })
            if (spaceLiftsFirst) {
                t.send(MotionEvent.ACTION_POINTER_UP, 7 to "Space", 12 to "q")
                t.send(MotionEvent.ACTION_UP, 12 to "q")
            } else {
                t.send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 7 to "Space", 12 to "q")
                t.send(MotionEvent.ACTION_UP, 7 to "Space")
            }
            t.advance(500)
            assertEquals("the space is typed once", listOf(" ", "q"), t.output.map { it.output })
            assertFalse(t.key("Space").isPressed)
        }
    }

    @Test fun otherThumbDuringACursorDragTypesNoSpace() {
        val t = Trial()
        var moved = 0
        t.view.setDragListener({ _, _ -> moved++ }, { true })
        t.send(MotionEvent.ACTION_DOWN, 7 to "Space")
        t.advance(250)
        t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 7 to "Space", 12 to "q")
        t.send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 7 to "Space", 12 to "q")
        t.send(MotionEvent.ACTION_UP, 7 to "Space")
        assertEquals("an armed cursor drag is not a space", listOf("q"), t.output.map { it.output })
    }

    @Test fun aSentenceTypedWithOverlappingThumbsKeepsItsOrder() {
        val t = Trial()
        // The first and third spaces land as the waiting (primary) contact, the second as the other thumb.
        val text = "we do it now"
        val keys = text.map { if (it == ' ') "Space" else it.toString() }
        // Every key is still down when the next one lands, as in fast two-thumb typing.
        t.send(MotionEvent.ACTION_DOWN, 1 to keys[0])
        for (index in 1 until keys.size) {
            t.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), index to keys[index - 1], index + 1 to keys[index])
            t.send(MotionEvent.ACTION_POINTER_UP, index to keys[index - 1], index + 1 to keys[index])
        }
        t.send(MotionEvent.ACTION_UP, keys.size to keys.last())
        assertEquals(text, t.output.joinToString("") { it.output })
    }
}
