package app.odicto.mobile.recording

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Context
import android.media.AudioManager
import app.odicto.mobile.VoicePluginTest
import app.odicto.mobile.dictation.VoiceSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService

/** The status line says what the microphone really does, and the phone is quiet while it listens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [VoicePluginTest.EmptyCredentials::class])
class MicrophoneTruthTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val sound get() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private fun bench(run: RecordingBench.() -> Unit) = RecordingBench().use(run)

    /** Android gives an app pure zeros when the microphone is switched off or another app has it. */
    @Test fun aMutedMicrophoneIsSaidWhileTheUserIsStillSpeaking() = bench {
        start(locked = true)
        speak(1_000, peak = 0)
        assertEquals("a phone may need a moment to open its microphone", "", ui.message)
        speak(500, peak = 0)
        assertEquals("No sound. The microphone may be muted or in use.", ui.message)
        speak(100)
        assertEquals("the sound is back", "", ui.message)
        speak(1_500, peak = 0)
        assertEquals("muted in the middle", "No sound. The microphone may be muted or in use.", ui.message)
    }

    /** The ring shows loudness the way ears judge it. 3,000 of 32,767 is an ordinary voice at arm's length. */
    @Test fun anOrdinaryVoiceFillsHalfOfTheRing() = bench {
        start(locked = true)
        speak(200, peak = 3_000)
        assertEquals(0.5f, ui.level, 0.05f)
        speak(200, peak = 200)
        assertTrue("a quiet room hardly moves it", ui.level < 0.15f)
        speak(200, peak = 20_000)
        assertEquals(1f, ui.level, 0f)
    }

    @Test fun aQuietRoomIsNotAMutedMicrophone() = bench {
        start(locked = true); speak(5_000, peak = 3)
        assertEquals("", ui.message)
    }

    @Test fun aRecordingWithoutAnySoundSaysWhyNothingCame() = bench {
        start(); speak(1_500, peak = 0)
        microphone.open = true; VoiceSession.finish(field.service)
        until("the recording ended") { ui.phase == "error" }
        assertEquals("No sound. The microphone may be muted or in use.", ui.message)
        assertFalse("silence is not sent to anyone", provider.finished)
    }

    @Test fun aSlowConnectionIsSaidOnlyWhileItLasts() = bench {
        start(locked = true); speak(200)
        provider.takesAudio = false; speak(200)
        assertEquals("Connection is slow. Some audio may be missing.", ui.message)
        provider.takesAudio = true; speak(200)
        assertEquals("", ui.message)
    }

    /** One line, and more than one thing to say. What still holds comes back when the other one is over. */
    @Test fun aWarningIsNotForgottenBecauseAnotherOneCameAndWent() = bench {
        start(locked = true)
        provider.tell("notice", "No connection yet. Trying again when you finish."); pass(5)
        speak(1_500, peak = 0)
        assertEquals("No sound. The microphone may be muted or in use.", ui.message)
        provider.takesAudio = false; speak(200, peak = 0)
        assertEquals("nothing is heard at all: that matters more", "No sound. The microphone may be muted or in use.", ui.message)
        provider.takesAudio = true; speak(200, peak = 0)
        assertEquals("still muted", "No sound. The microphone may be muted or in use.", ui.message)
        speak(200)
        assertEquals("No connection yet. Trying again when you finish.", ui.message)
    }

    /** Since Android 14 the system itself refuses a recording service without the permission. */
    @Implements(Service::class)
    class RefusedService : ShadowService() {
        @Implementation override fun startForeground(id: Int, notification: Notification?) = throw SecurityException("Starting FGS with type microphone")
    }

    @Config(shadows = [VoicePluginTest.EmptyCredentials::class, RefusedService::class])
    @Test fun aMissingPermissionSaysWhereToGiveIt() = bench {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        field.startVoice("raw")
        until("it was refused") { ui.phase == "error" }
        assertEquals("Open Odicto and allow the microphone.", ui.message)
    }

    @Test fun musicPausesOnlyWhileTheMicrophoneListens() = bench {
        shadowOf(sound).setIsMusicActive(true)
        start(); speak(500)
        val request = shadowOf(sound).lastAudioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, request.durationHint)
        assertNull("still quiet while the user speaks", shadowOf(sound).lastAbandonedAudioFocusRequest)
        release()
        assertSame("the music goes on while the phone waits for the words", request.audioFocusRequest, shadowOf(sound).lastAbandonedAudioFocusRequest)
        answer("Done")
    }

    @Test fun aCancelledDictationGivesTheMusicBack() = bench {
        shadowOf(sound).setIsMusicActive(true)
        start(); speak(200)
        VoiceSession.cancel(field.service)
        until("the music goes on") { shadowOf(sound).lastAbandonedAudioFocusRequest != null }
    }

    @Test fun aPhoneCallAndASilentPhoneAreLeftAlone() {
        bench { start(); speak(200); assertNull(shadowOf(sound).lastAudioFocusRequest) }
        shadowOf(sound).setIsMusicActive(true)
        sound.mode = AudioManager.MODE_IN_COMMUNICATION
        bench { start(); speak(200); assertNull(shadowOf(sound).lastAudioFocusRequest) }
    }
}
