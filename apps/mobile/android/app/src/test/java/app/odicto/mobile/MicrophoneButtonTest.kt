package app.odicto.mobile

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import app.odicto.mobile.dictation.AiSelection
import app.odicto.mobile.dictation.DictationCoordinator
import app.odicto.mobile.dictation.DictationTarget
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.dictation.VoiceUi
import app.odicto.mobile.overlay.OverlayPresentation
import app.odicto.mobile.overlay.VoiceControlView
import app.odicto.mobile.storage.VoicePreferences
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The one button that starts a dictation: every touch either does something or says what to do. */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class MicrophoneButtonTest {
    private val notices = mutableListOf<String>()

    @Before fun setUp() {
        DictationCoordinator.cancel()
        VoiceSession.transportActive = false
        VoiceSession.update { VoiceUi() }
        OverlayPresentation.collapse()
        DictationCoordinator.registerTarget(object : DictationTarget {
            override val id = DictationTarget.IME
            override fun readSelection() = AiSelection(0, 0, "")
            override fun insert(text: String) = true
        })
    }

    @After fun tearDown() {
        DictationCoordinator.cancel()
        VoiceSession.transportActive = false
        VoiceSession.update { VoiceUi() }
        DictationCoordinator.unregisterTarget(DictationTarget.IME)
    }

    private fun button(keyboard: Boolean): View {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = VoiceControlView(activity, keyboard)
        view.keyboardNotice = { notices += it }
        activity.setContentView(view, FrameLayout.LayoutParams(view.requiredWidth, view.requiredHeight))
        pass(1)
        return (0 until view.childCount).map { view.getChildAt(it) }.single { it.contentDescription?.startsWith("Dictate") == true }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun touch(button: View, action: Int, down: Long, y: Float = 20f) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 20f, y, 0)
        try { button.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun tap(button: View) {
        val down = SystemClock.uptimeMillis()
        touch(button, MotionEvent.ACTION_DOWN, down); pass(60); touch(button, MotionEvent.ACTION_UP, down)
    }

    private fun started(): Boolean = generateSequence { shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).nextStartedService }
        .any { it.action == app.odicto.mobile.recording.AudioCaptureService.ACTION_START }

    @Test fun aSingleTapSaysHowToSpeak() {
        DictationCoordinator.editorReady()
        tap(button(keyboard = true)); pass(600)
        assertEquals(listOf("Hold to speak · Slide left to lock"), notices)

        tap(button(keyboard = false)); pass(600)
        assertEquals("Hold to speak. Slide to the lock to keep talking hands-free.", VoiceSession.state.value.message)
        assertFalse("a tap records nothing", started())
    }

    @Test fun aDoubleTapOpensTheOptionsWithoutTheHint() {
        DictationCoordinator.editorReady()
        val button = button(keyboard = false)
        tap(button); pass(100); tap(button); pass(600)
        assertTrue(OverlayPresentation.options)
        assertEquals("", VoiceSession.state.value.message)
    }

    @Test fun aTapWithoutATextFieldExplainsThatOneIsNeeded() {
        DictationCoordinator.editorClosed()
        tap(button(keyboard = false)); pass(600)
        assertTrue(VoiceSession.state.value.message.contains("Tap a text field"))
    }

    @Test fun aScreenReaderHearsWhatADoubleTapDoes() {
        DictationCoordinator.editorReady()
        for (keyboard in listOf(true, false)) {
            val button = button(keyboard)
            assertEquals("Dictate", button.contentDescription)
            val click = button.createAccessibilityNodeInfo().actionList.last { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            assertEquals("start hands-free", click.label)
        }
    }

    /** With a screen reader the button used to stay silent here, although it promised to open the settings. */
    @Test fun aScreenReaderIsToldWhyNothingStarts() {
        DictationCoordinator.editorClosed()
        val button = button(keyboard = false)
        button.performClick(); pass(1)
        assertFalse(started())
        assertTrue(VoiceSession.state.value.message.contains("Tap a text field"))
    }

    /** A new level comes up to fifty times a second. The ring used to start over with each of them and hardly moved. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @org.robolectric.annotation.Config(qualifiers = "w411dp-h914dp-xxhdpi")
    fun theRingKeepsUpWithTheVoice() {
        // Without this a test phone finishes every animation at once, whatever its length.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        val button = button(keyboard = true)
        /** How far the ring reaches from the middle of the button, in dp. */
        fun ring(): Float {
            val size = button.width * 2
            val picture = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            button.draw(android.graphics.Canvas(picture).apply { translate((size - button.width) / 2f, (size - button.height) / 2f) })
            return ((size / 2 until size).last { android.graphics.Color.alpha(picture.getPixel(it, size / 2)) > 20 } - size / 2) / button.resources.displayMetrics.density
        }
        fun hear(level: Float, ms: Int): Float {
            repeat(ms / 20) { (button.parent as VoiceControlView).render(VoiceUi("recording", "live", level = level + it % 2 * 0.001f)); pass(20); ring() }
            return ring()
        }
        val quiet = hear(0.05f, 400)
        assertTrue("a loud word is there at once", hear(0.9f, 120) - quiet > 2.5f)
        assertTrue("the ring does not collapse between two syllables", hear(0.05f, 60) - quiet > 1.5f)
        assertEquals("it comes to rest in a pause", quiet, hear(0.05f, 800), 0.4f)
    }

    /** The red cross is for failures. With the text preview off, a hint used to wear it too. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aHintDoesNotLookLikeAFailure() {
        val settings = VoicePreferences.state.value
        try {
            VoicePreferences.update(org.robolectric.RuntimeEnvironment.getApplication()) { it.copy(showTextPreview = false) }
            DictationCoordinator.editorReady()
            val button = button(keyboard = false)
            fun disc(): Int {
                val picture = android.graphics.Bitmap.createBitmap(button.width, button.height, android.graphics.Bitmap.Config.ARGB_8888)
                button.draw(android.graphics.Canvas(picture))
                return picture.getPixel(button.width / 2, button.height / 8)
            }
            tap(button); pass(600)
            assertEquals("notice", VoiceSession.state.value.phase)
            assertNotEquals(button.context.getColor(R.color.odicto_danger), disc())
            VoiceSession.fail("Something broke"); pass(1)
            (button.parent as VoiceControlView).render(VoiceSession.state.value)
            assertEquals("a failure still does", button.context.getColor(R.color.odicto_danger), disc())
        } finally { VoicePreferences.update(org.robolectric.RuntimeEnvironment.getApplication()) { settings } }
    }
}
