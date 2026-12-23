package app.odicto.mobile.recording

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import app.odicto.mobile.VoicePluginTest
import app.odicto.mobile.dictation.DeliveryOutcome
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.dictation.VoiceUi
import app.odicto.mobile.overlay.VoiceControlView
import app.odicto.mobile.overlay.VoiceOverlayService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** What the user said is typed, or kept for them. Only the cancel button throws a recording away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [VoicePluginTest.EmptyCredentials::class])
class NothingIsLostTest {
    private fun bench(text: String = "", mode: String = "raw", run: RecordingBench.() -> Unit) = RecordingBench(text, mode).use(run)

    @Test fun holdSpeakReleaseTypesTheWordsAndKeepsThem() = bench {
        start(); speak(1_000); release(); answer("Hello there")
        assertEquals("Hello there", field.text)
        assertEquals(DeliveryOutcome.CONFIRMED, ui.delivery)
        assertEquals(listOf("Hello there"), history().map { it.text })
    }

    @Test fun cancelIsTheOneWayToThrowARecordingAway() = bench {
        start(); speak(1_000)
        VoiceSession.cancel(field.service); pass(20)
        assertTrue(provider.cancelled)
        assertFalse(provider.finished)
        assertEquals("idle", ui.phase)
        assertEquals("", field.text)
    }

    /** The app shows the words a moment after it got them, and Cancel is still on the screen. */
    private fun wordsAreReportedAndKeptAfter(cancel: RecordingBench.() -> Unit) = bench {
        start(); speak(1_000); release()
        field.connection.appliesAfterMs = 80
        provider.tell("result", "Hello there"); pass(20)
        assertEquals("processing", ui.phase)
        cancel(); pass(300)
        until("the words are kept") { history().isNotEmpty() }
        assertEquals("Hello there", field.text)
        assertEquals(DeliveryOutcome.CONFIRMED, ui.delivery)
        assertEquals(listOf("Hello there"), history().map { it.text })
    }

    @Test fun cancelComesTooLateForWordsThatAreWritten() = wordsAreReportedAndKeptAfter { VoiceSession.cancel(field.service) }

    @Test fun cancelInTheNotificationComesTooLateForWordsThatAreWritten() = wordsAreReportedAndKeptAfter {
        field.service.startService(Intent(field.service, AudioCaptureService::class.java).setAction(AudioCaptureService.ACTION_CANCEL)
            .putExtra(AudioCaptureService.EXTRA_OPERATION, VoiceSession.operationId))
    }

    /** The recording is over, but its notification is still there for a moment. A tap makes Android start the service again. */
    @Test fun aLateCancelInTheNotificationLeavesNothingRunning() = bench {
        start(); speak(1_000); release(); answer("Hello there")
        val shown = ui
        val again = Robolectric.buildService(AudioCaptureService::class.java, Intent(AudioCaptureService.ACTION_CANCEL)
            .putExtra(AudioCaptureService.EXTRA_OPERATION, VoiceSession.operationId)).create()
        again.startCommand(0, 1); pass(20)
        val stopped = shadowOf(again.get()).isStoppedBySelf
        again.destroy()
        assertTrue("it would block the next recording", stopped)
        assertEquals("the result stays as it was", shown, ui)
    }

    /** With the floating microphone on, the power button used to delete everything that was said. */
    @Test fun theScreenGoingDarkFinishesTheRecording() {
        ShadowSettings.setCanDrawOverlays(true)
        val floating = Robolectric.buildService(VoiceOverlayService::class.java).create()
        try {
            bench {
                start(locked = true); speak(1_000)
                field.service.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF)); pass(20)
                finished(); answer("Still here")
                assertEquals(listOf("Still here"), history().map { it.text })
            }
        } finally {
            floating.destroy()
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test fun theScreenStaysOnWhileTheMicrophoneListens() {
        val view = VoiceControlView(Robolectric.buildActivity(Activity::class.java).setup().get(), true)
        view.render(VoiceUi("recording", "raw", locked = true))
        assertTrue(view.keepScreenOn)
        view.render(VoiceUi("processing", "raw"))
        assertFalse("not while the phone only waits", view.keepScreenOn)
    }

    /** The microphone button of the keyboard, pressed with real touch events. */
    private inner class Finger(private val bench: RecordingBench) {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        private val view = VoiceControlView(activity, true).also { activity.setContentView(it, FrameLayout.LayoutParams(it.requiredWidth, it.requiredHeight)) }
        private val button: View
        private val down: Long
        init {
            bench.pass(20)
            button = (0 until view.childCount).map(view::getChildAt).single { it.contentDescription?.startsWith("Dictate") == true }
            down = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, 0)
            bench.pass(600)
            bench.opened()
        }
        /** [fingers] are the ids that are on the button; the first one pressed it. */
        fun send(action: Int, vararg fingers: Int) {
            val properties = fingers.map { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
            val places = fingers.map { MotionEvent.PointerCoords().apply { x = 20f + it; y = 20f; pressure = 1f; size = 1f } }.toTypedArray()
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, fingers.size, properties, places, 0, 0, 1f, 1f, 0, 0, 0, 0)
            try { button.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    @Test fun aGestureThatAndroidTakesOverFinishesTheRecording() = bench {
        val finger = Finger(this)
        speak(800)
        microphone.open = true
        finger.send(MotionEvent.ACTION_CANCEL, 0)
        finished(); answer("Not deleted")
        assertEquals("Not deleted", field.text)
    }

    @Test fun aSecondFingerChangesNothingAndTheFirstOneStillFinishes() = bench {
        val finger = Finger(this)
        speak(800)
        finger.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 1); pass(20)
        assertEquals("a palm on the button", "recording", ui.phase)
        finger.send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 1); pass(20)
        assertEquals("the palm left", "recording", ui.phase)
        finger.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 1)
        microphone.open = true
        finger.send(MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 1)
        finished()
        finger.send(MotionEvent.ACTION_UP, 1)
        answer("Both fingers")
        assertEquals("Both fingers", field.text)
    }

    /** It used to end the recording on the spot, and everything said after that was gone. */
    @Test fun movingTheCursorDuringLiveStopsTheTypingAndKeepsEveryWord() = bench("Dear Anna, ", "live") {
        start(locked = true); speak(500)
        provider.tell("interim", "I will be"); pass(50)
        assertEquals("Dear Anna, I will be", field.text)
        field.touch(4)
        provider.tell("interim", "I will be there"); pass(300)
        assertEquals("the recording goes on", "recording", ui.phase)
        assertEquals("Typing stopped, your words are kept", ui.message)
        field.type("est")
        assertEquals("the user's own typing leaves the dictated words alone", "Dearest Anna, I will be", field.text)
        provider.tell("interim", "I will be there at six"); pass(300)
        speak(500); release()
        answer("I will be there at six.")
        assertEquals("Dearest Anna, I will be", field.text)
        assertEquals(DeliveryOutcome.TYPING_STOPPED, ui.delivery)
        assertEquals("I will be there at six.", ui.finalText)
        assertTrue(ui.message, ui.message.startsWith("Typing stopped early · Copy has all your words"))
        assertEquals("a part of it stands in the field", listOf("I will be there at six." to "typing_stopped"), history().map { it.text to it.outcome })
    }

    @Test fun leavingTheFieldDuringLiveKeepsEveryWord() = bench(mode = "live") {
        start(); speak(500)
        provider.tell("interim", "On my"); pass(50)
        microphone.open = true
        field.service.onFinishInput(); finished()
        provider.tell("interim", "On my way"); pass(300)
        answer("On my way home")
        assertEquals("On my", field.text)
        assertEquals(listOf("On my way home"), history().map { it.text })
    }

    @Test fun leavingTheFieldBeforeLiveIsConnectedKeepsEveryWord() = bench(mode = "live") {
        provider.connects = false
        start(); speak(500)
        microphone.open = true
        field.service.onFinishInput(); pass(50)
        provider.tell("ready"); finished()
        assertTrue("the words said before the connection was there are sent", provider.bytes.get() >= 500 * 32 - 1_280)
        answer("On my way home")
        assertEquals("", field.text)
        assertEquals("On my way home", ui.finalText)
        assertEquals(listOf("On my way home"), history().map { it.text })
    }

    /** Each write waits until the app shows the one before it, so without this the typing falls further and further behind the voice. */
    @Test fun anAppThatIsSlowToShowTextGetsOnlyTheNewestWords() = bench(mode = "live") {
        field.connection.appliesAfterMs = 100
        start(); speak(500)
        listOf("One", "One two", "One two three", "One two three four", "One two three four five").forEach { provider.tell("interim", it) }
        pass(500)
        assertEquals(listOf("One", "One two three four five"), field.connection.composed.distinct())
        assertEquals("One two three four five", field.text)
        release(); answer("One two three four five.")
        assertEquals("One two three four five.", field.text)
    }

    @Test fun theTimeLimitWarnsFirstAndThenFinishesWithAReason() = bench {
        start(locked = true)
        speak(264_000)
        assertEquals("", ui.message)
        speak(2_000)
        assertEquals("30 seconds left", ui.message)
        speak(30_000)
        finished()
        assertEquals("Time limit reached. Finishing…", ui.message)
        answer("A long story")
        assertEquals("A long story", field.text)
    }
}
