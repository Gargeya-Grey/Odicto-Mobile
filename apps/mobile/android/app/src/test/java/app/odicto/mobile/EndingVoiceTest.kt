package app.odicto.mobile

import app.odicto.mobile.recording.CaptureTail
import app.odicto.mobile.recording.EndingVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class EndingVoiceTest {
    private val random = Random(7)
    private fun noise(ms: Int, level: Double) = DoubleArray(ms * 16) { random.nextGaussian() * level }
    private fun tone(ms: Int, level: Double) = DoubleArray(ms * 16) { sin(2 * PI * 180 * it / 16_000) * level }
    /** Words of 300 ms with 100 ms between them, over room noise. */
    private fun speech(words: Int, room: Double = 20.0): DoubleArray {
        var out = noise(400, room)
        repeat(words) { out = out + noise(100, room) + tone(300, 4_000.0) }
        return out
    }
    private operator fun DoubleArray.plus(next: DoubleArray): DoubleArray = copyOf(size + next.size).also { next.copyInto(it, size) }
    private fun pcm(sound: DoubleArray) = ByteArray(sound.size * 2).also { out ->
        sound.forEachIndexed { i, value ->
            val sample = value.toInt().coerceIn(-32_768, 32_767)
            out[i * 2] = sample.toByte(); out[i * 2 + 1] = (sample shr 8).toByte()
        }
    }
    private fun sounds(sound: DoubleArray, read: Int = 1_280): Boolean {
        val bytes = pcm(sound)
        val ending = EndingVoice()
        for (at in bytes.indices step read) {
            val count = minOf(read, bytes.size - at)
            ending.add(bytes.copyOfRange(at, at + count), count)
        }
        return ending.sounds()
    }

    @Test fun aWordThatIsStillSpokenSounds() {
        assertTrue(sounds(speech(4)))
        assertTrue("the short silence before a last consonant does not end the word", sounds(speech(4) + noise(60, 20.0)))
        assertTrue("over a fan 20 dB under the voice", sounds(speech(4, room = 280.0)))
    }

    @Test fun nothingSoundsOnceTheVoiceHasEnded() {
        assertFalse(sounds(speech(4) + noise(120, 20.0)))
        assertFalse("a fan is not a voice", sounds(speech(4, room = 280.0) + noise(120, 280.0)))
    }

    @Test fun aRoomWithoutAVoiceNeverHoldsTheMicrophoneOpen() {
        for (level in listOf(0.0, 5.0, 300.0, 3_000.0)) assertFalse("noise $level", sounds(noise(3_000, level)))
        assertFalse("too short to tell quiet from loud", sounds(tone(280, 4_000.0)))
    }

    @Test fun theSizeOfAReadDoesNotChangeTheAnswer() {
        for (read in listOf(2, 640, 1_280, 3_200)) {
            assertTrue("$read", sounds(speech(3), read))
            assertFalse("$read", sounds(speech(3) + noise(120, 0.0), read))
        }
    }

    /** Room noise whose loudness moves every 20 ms, as a real room does. */
    private fun room(ms: Int): DoubleArray {
        var gain = 1.0
        return DoubleArray(ms * 16) { i ->
            if (i % 320 == 0) gain = 10.0.pow(random.nextGaussian() * 3.5 / 20)
            random.nextGaussian() * 60 * gain
        }
    }

    @Test fun longPausesDoNotTurnTheRoomIntoAVoice() {
        repeat(20) { assertFalse("run $it", sounds(room(10_000) + tone(800, 4_000.0) + room(300))) }
        repeat(20) { assertTrue("run $it", sounds(room(10_000) + tone(800, 4_000.0))) }
    }

    /** Runs a release the way the capture loop does. Returns the milliseconds recorded after the stop request. */
    private fun recordedAfterRelease(sound: DoubleArray, releaseMs: Int, frameBytes: Int): Long {
        val bytes = pcm(sound)
        val ending = EndingVoice()
        val request = releaseMs * 16L
        var stop = Long.MAX_VALUE; var framesRead = 0L
        while (true) {
            if (stop == Long.MAX_VALUE && framesRead >= request) stop = request + CaptureTail.TAIL_MS * CaptureTail.RATE / 1000
            val count = CaptureTail.nextRead(frameBytes, framesRead, stop)
            val at = (framesRead * 2).toInt()
            ending.add(bytes.copyOfRange(at, at + count), count); framesRead += count / 2
            if (stop == Long.MAX_VALUE) continue
            stop = ending.extend(framesRead, stop)
            if (CaptureTail.done(framesRead, stop, 0)) return (framesRead - request) / 16
        }
    }

    @Test fun aReleaseInsideTheLastWordRecordsTheWordToItsEnd() {
        // The last word runs from 1,700 to 2,000 ms.
        val sound = speech(4) + noise(1_000, 20.0)
        for (frameBytes in listOf(640, 1_280)) {
            val recorded = recordedAfterRelease(sound, 1_750, frameBytes)
            assertTrue("$recorded ms", recorded in 250L..390L)
            assertEquals("a word that had ended adds nothing", CaptureTail.TAIL_MS, recordedAfterRelease(sound, 2_000, frameBytes))
        }
    }

    @Test fun aVoiceThatNeverStopsEndsAtTheLimit() {
        val sound = speech(4) + tone(2_000, 4_000.0)
        assertEquals(CaptureTail.TAIL_MS + CaptureTail.MAX_EXTRA_MS, recordedAfterRelease(sound, 2_000, 1_280))
        assertTrue("the whole tail and the capture delay fit in the wait that always ends it",
            CaptureTail.TAIL_MS + CaptureTail.MAX_EXTRA_MS + 100 <= CaptureTail.MAX_WAIT_MS)
    }
}
