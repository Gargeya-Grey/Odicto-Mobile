package app.odicto.mobile.recording

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.View
import app.odicto.mobile.VoicePluginTest
import app.odicto.mobile.dictation.DeliveryOutcome
import app.odicto.mobile.dictation.RecordedSound
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.overlay.VoiceControlView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** A dictation that failed can be sent again without speaking, for ten minutes. After that, or once it is not needed, its sound is gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [VoicePluginTest.EmptyCredentials::class])
class RetryTest {
    private fun bench(text: String = "", mode: String = "raw", run: RecordingBench.() -> Unit) = RecordingBench(text, mode).use(run)
    private val offline = "No internet connection. Connect and try again."
    private val minute = 60_000L

    /** One second of speech that no provider could write down. */
    private fun RecordingBench.failedDictation() { start(); speak(1_000); release(); fails(offline) }

    @Test fun retrySendsTheSameSoundAndTypesTheWords() = bench {
        failedDictation()
        assertTrue(ui.canRetry)
        assertEquals("the message names the button", "No internet connection. Connect and tap Retry.", ui.message)
        val spoken = provider.heard.toByteArray()
        assertTrue("the whole second is there", spoken.size >= 32_000 - 1_280)

        retry()
        assertFalse("nothing to tap while it is on its way", ui.canRetry)
        assertArrayEquals(spoken, provider.heard.toByteArray())
        assertEquals("the microphone stays closed", 1, microphone.timesOpened)
        answer("Hello there")

        assertEquals("Hello there", field.text)
        assertEquals(DeliveryOutcome.CONFIRMED, ui.delivery)
        assertFalse(ui.canRetry)
        assertNull(kept)
        assertEquals(listOf("Hello there"), history().map { it.text })
    }

    /** The real buttons, in the keyboard and on the floating microphone. */
    @Test fun theButtonSendsIt() {
        for (keyboard in listOf(true, false)) bench {
            failedDictation()
            val view = VoiceControlView(Robolectric.buildActivity(Activity::class.java).setup().get(), keyboard)
            view.render(ui)
            val failed = provider
            (0 until view.childCount).map(view::getChildAt).single { it.visibility == View.VISIBLE && it.contentDescription == "Retry the last recording" }.performClick()
            until("the recording is sent again") { provider !== failed && provider.finished }
            assertEquals("Sending your recording again…", ui.message)
            answer("Tapped")
            assertEquals("Tapped", field.text)
        }
    }

    @Test fun theWordsGoWhereTheCursorIsNow() = bench("Dear Anna, ") {
        failedDictation()
        field.type("hi. "); field.touch(0)
        retry(); answer("PS ")
        assertEquals("PS Dear Anna, hi. ", field.text)
    }

    @Test fun theButtonStaysWhenTheMessageIsGone() = bench {
        failedDictation()
        pass(minute)
        assertEquals("idle", ui.phase)
        assertTrue(ui.canRetry)
    }

    @Test fun afterTenMinutesTheSoundIsErased() = bench {
        failedDictation()
        val sound = kept!!.sound
        val frame = sound.frames().first { frame -> frame.any { it != 0.toByte() } }
        pass(10 * minute - 5_000)
        assertTrue(ui.canRetry)
        pass(5_000)
        assertFalse(ui.canRetry)
        assertNull(kept)
        assertEquals(0L, sound.bytes)
        assertTrue("overwritten, not only forgotten", frame.all { it == 0.toByte() })
    }

    @Test fun aRetryThatFailsCanBeRepeatedButDoesNotStartTheTenMinutesAgain() = bench {
        failedDictation()
        val spoken = provider.heard.toByteArray()
        pass(6 * minute)
        retry(); fails(offline)
        assertTrue(ui.canRetry)
        pass(3 * minute)
        retry()
        assertArrayEquals(spoken, provider.heard.toByteArray())
        fails(offline)
        assertTrue(ui.canRetry)
        pass(minute)
        assertFalse(ui.canRetry)
        assertNull(kept)
    }

    /** The time runs out while the recording is on its way. It is finished, but it is not kept once more. */
    @Test fun aRetryThatFailsAfterTheTenMinutesIsNotKept() = bench {
        failedDictation()
        pass(10 * minute - 1_000)
        retry(); pass(2_000)
        fails(offline)
        assertFalse(ui.canRetry)
        assertNull(kept)
        assertEquals("nothing to tap, so the message does not say so", offline, ui.message)
    }

    /** Timers stand still while a phone sleeps, and the ten minutes do not. */
    @Test fun aPhoneThatSleptTooLongSendsNothingAndErasesTheSoundSoon() = bench {
        failedDictation()
        val sound = kept!!.sound
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(11))
        val before = provider
        tapRetry()
        until("it says so") { ui.phase == "error" && !VoiceSession.transportActive }
        assertEquals("The recording is no longer kept. Please speak again.", ui.message)
        assertFalse(ui.canRetry)
        assertEquals(0L, sound.bytes)
        assertFalse("nobody was asked", provider !== before && provider.opened)
    }

    @Test fun aPhoneThatSleptTooLongErasesTheSoundWithoutATap() = bench {
        failedDictation()
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(11))
        // Not pass(30_000): Robolectric's looper sets both clocks to the same time and so forgets the sleep.
        SystemClock.sleep(30_000); pass(0)
        assertNull(kept)
        assertFalse(ui.canRetry)
    }

    @Test fun aNewRecordingTakesThePlaceOfTheOldOne() = bench {
        failedDictation()
        val old = kept!!.sound
        start(); speak(600, peak = 3_000)
        assertEquals(0L, old.bytes)
        assertNull(kept)
        release(); fails(offline)
        assertTrue("now the new one is kept", kept!!.sound.frames().first().let { it[0] == 3_000.toByte() && it[1] == (3_000 shr 8).toByte() })
    }

    @Test fun cancelThrowsItAwayForGood() = bench {
        start(); speak(1_000); VoiceSession.cancel(field.service); pass(20)
        assertFalse(ui.canRetry)
        assertNull(kept)
    }

    @Test fun cancelDuringARetryThrowsItAwayForGood() = bench {
        failedDictation()
        val sound = kept!!.sound
        retry(); VoiceSession.cancel(field.service); pass(20)
        assertTrue(provider.cancelled)
        assertFalse(ui.canRetry)
        assertNull(kept)
        assertEquals(0L, sound.bytes)
        assertEquals("", field.text)
    }

    @Test fun deletingTheDictationErasesItsSoundAndItsTextEvenWhenAnotherOneCameAfterIt() = bench(mode = "live") {
        start(); speak(1_000)
        provider.tell("interim", "I will"); pass(50)
        release(); fails(offline)
        val sound = kept!!.sound; val id = kept!!.operation
        // Live refused a field: a new dictation that never began, and the old recording stays.
        VoiceSession::class.java.getDeclaredField("operationId").apply { isAccessible = true }.set(VoiceSession, "another dictation")
        VoiceSession.forget(id)
        assertEquals("", ui.finalText + ui.interim)
        assertNull(kept)
        assertEquals(0L, sound.bytes)
        assertFalse(ui.canRetry)
    }

    @Test fun deletingItDuringARetryKeepsNothingAfterwards() = bench {
        failedDictation()
        val sound = kept!!.sound
        retry(); VoiceSession.forget(); fails(offline)
        assertNull(kept)
        assertEquals(0L, sound.bytes)
    }

    @Test fun aLateCancelInTheNotificationErasesTheSoundThatWasJustKept() = bench {
        start(); speak(1_000); release()
        provider.tell("error", offline)
        until("it is kept") { kept != null }
        val sound = kept!!.sound
        service.onStartCommand(Intent(AudioCaptureService.ACTION_CANCEL).putExtra(AudioCaptureService.EXTRA_OPERATION, VoiceSession.operationId), 0, 99)
        assertNull(kept)
        assertEquals(0L, sound.bytes)
        assertFalse(ui.canRetry)
    }

    @Test fun aRetryThatUnderstandsLessTakesNoWordsAway() = bench(mode = "live") {
        start(); speak(1_000)
        provider.tell("interim", "I will be there at five"); pass(50)
        release(); fails(offline)
        retry(); provider.tell("interim", "I will"); pass(50); fails(offline)
        assertEquals("I will be there at five", ui.finalText + ui.interim)
        assertEquals(listOf("I will be there at five"), history().map { it.text })
        retry(); fails(offline)
        assertEquals("I will be there at five", ui.finalText + ui.interim)
    }

    @Test fun theWordsStayInCopyWhenTheTimeRanOutWhileThePhoneSlept() = bench(mode = "live") {
        start(); speak(1_000)
        provider.tell("interim", "I will be there at five"); pass(50)
        release(); fails(offline)
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(11))
        tapRetry()
        assertEquals("The recording is no longer kept. Please speak again.", ui.message)
        assertFalse(ui.canRetry)
        assertNull(kept)
        assertEquals("I will be there at five", ui.finalText + ui.interim)
    }

    @Test fun aRetryThatAndroidInterruptsTakesNoWordsAway() = bench(mode = "live") {
        start(); speak(1_000)
        provider.tell("interim", "I will be there at five"); pass(50)
        release(); fails(offline)
        retry(); provider.tell("interim", "I will"); pass(50)
        service.onDestroy()
        assertTrue(ui.canRetry)
        assertEquals("I will be there at five", ui.finalText + ui.interim)
    }

    @Test fun aFrameThatComesAfterTheEndIsNotKept() {
        val sound = RecordedSound(); val late = byteArrayOf(1, 2)
        sound.wipe(); sound.add(late)
        assertEquals(0L, sound.bytes)
        assertArrayEquals(byteArrayOf(0, 0), late)
    }

    @Test fun deletingTheHistoryErasesTheSoundToo() = bench {
        failedDictation()
        VoiceSession.forget("another dictation")
        assertTrue(ui.canRetry)
        VoiceSession.forget()
        assertFalse(ui.canRetry)
        assertNull(kept)
    }

    @Test fun whatIsNotWorthSendingAgainIsNotKept() {
        bench { start(); speak(1_000); release(); fails("No speech heard. Try again."); assertNull("the provider heard no words", kept); assertEquals("No speech heard. Try again.", ui.message) }
        bench { start(); speak(200); fails(offline); assertNull("a slip of the finger", kept) }
        bench {
            start(); speak(1_500, peak = 0)
            microphone.open = true; VoiceSession.finish(field.service)
            until("the recording ended") { ui.phase == "error" }
            assertNull("a muted microphone", kept)
        }
    }

    /** The provider stops the session in the middle of a sentence: what was said until then is not lost. */
    @Test fun aFailureWhileTheUserSpeaksKeepsWhatWasSaid() = bench {
        start(locked = true); speak(2_000); fails(offline)
        assertTrue(kept!!.sound.bytes >= 2_000 * 32 - 1_280)
        retry(); answer("The first half")
        assertEquals("The first half", field.text)
    }

    @Test fun livePutsTheWordsInTheFieldWhenItHadTypedNone() = bench("Dear Anna, ", "live") {
        failedDictation()
        retry()
        provider.tell("interim", "I will"); pass(50)
        answer("I will be there")
        assertEquals("Dear Anna, I will be there", field.text)
        assertEquals(DeliveryOutcome.CONFIRMED, ui.delivery)
    }

    /** The first half stands in the field. Typing the whole sentence behind it would write it twice. */
    @Test fun whatLiveHadTypedIsNeverTypedAgain() = bench("Dear Anna, ", "live") {
        start(); speak(1_000)
        provider.tell("interim", "I will"); pass(50)
        release(); fails(offline)
        assertEquals("Dear Anna, I will", field.text)
        retry()
        provider.tell("interim", "I will be"); pass(50)
        assertEquals("Dear Anna, I will", field.text)
        answer("I will be there")
        assertEquals("Dear Anna, I will", field.text)
        assertEquals(DeliveryOutcome.TYPING_STOPPED, ui.delivery)
        assertEquals("Copy has every word", "I will be there", ui.finalText)
        assertEquals("one dictation, once", listOf("I will be there"), history().map { it.text })
    }

    /** The same after a retry that Live typed a part of, and in another mode. */
    @Test fun whatLiveHadTypedIsNotTypedByAnotherModeEither() = bench("Dear Anna, ", "live") {
        start(); speak(1_000)
        provider.tell("interim", "I will"); pass(50)
        release(); fails(offline)
        VoiceSession.mode(field.service, "raw")
        retry(); fails(offline)
        retry(); answer("I will be there")
        assertEquals("Dear Anna, I will", field.text)
        assertEquals("I will be there", ui.finalText)
    }

    /** A Live socket takes only so much at once. Every frame arrives, in order. */
    @Test fun aProviderThatIsSlowToTakeTheSoundGetsAllOfIt() = bench(mode = "live") {
        failedDictation()
        val spoken = provider.heard.toByteArray()
        tapRetry { takesAudio = false }
        pass(500)
        assertFalse(provider.finished)
        provider.takesAudio = true
        until("it has everything") { provider.finished }
        assertArrayEquals(spoken, provider.heard.toByteArray())
        answer("All of it")
        assertEquals("All of it", field.text)
    }

    @Test fun aRetryWaitsForTheConnectionBeforeItSends() = bench(mode = "live") {
        failedDictation()
        tapRetry { connects = false }
        until("the provider was asked") { provider.opened }
        pass(500)
        assertEquals(0L, provider.bytes.get())
        provider.tell("ready")
        until("it has everything") { provider.finished }
        answer("Connected")
        assertEquals("Connected", field.text)
    }

    @Test fun aRetryWithoutAnAnswerEndsAndKeepsTheSound() = bench(mode = "live") {
        failedDictation()
        tapRetry { connects = false }
        until("the provider was asked") { provider.opened }
        pass(16_000)
        until("it gave up") { ui.phase == "error" && !VoiceSession.transportActive }
        assertEquals("Connection timed out. Tap Retry.", ui.message)
        assertNotNull(kept)
    }

    /** The words are there, only the answer is missing: Copy has the words, and Retry asks for the answer again. */
    @Test fun aiKeepsTheWordsForCopyAndCanAskAgain() = bench("fix me", "ai") {
        start(); speak(1_000); release()
        provider.tell("final", "make it formal"); pass(20)
        fails("Gemini is overloaded right now. Your transcript is available to copy.")
        assertEquals("make it formal", ui.finalText)
        assertTrue(ui.canRetry)
        assertEquals("the field is as it was", "fix me", field.text)
        retry(); answer("Kindly correct me")
        assertEquals("Kindly correct me", field.text)
        assertEquals(listOf("Kindly correct me"), history().map { it.text })
    }

    @Test fun aLongRecordingIsKeptWhole() = bench {
        start(locked = true); speak(294_000); microphone.open = true
        release(); fails(offline)
        val spoken = provider.bytes.get()
        retry()
        assertEquals(spoken, provider.bytes.get())
    }
}
