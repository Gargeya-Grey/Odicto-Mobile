package app.odicto.mobile

import app.odicto.mobile.recording.CaptureTail
import app.odicto.mobile.recording.EndingVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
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

    @Test fun theTailGrowsInStepsWhileTheVoiceSoundsAndNeverPastItsLimit() {
        assertEquals("before the first stop frame nobody asks", 10_000L, CaptureTail.extended(9_999, 10_000, 0) { error("asked too early") })
        assertEquals("a finished voice adds nothing", 10_000L, CaptureTail.extended(10_000, 10_000, 0) { false })
        var stop = 10_000L; var extra = 0L; var steps = 0
        while (true) {
            val next = CaptureTail.extended(stop, stop, extra) { true }
            if (next == stop) break
            assertEquals(640L, next - stop)
            stop = next; extra += CaptureTail.STEP_MS; steps++
        }
        assertEquals(9, steps)
        assertEquals(CaptureTail.MAX_EXTRA_MS, extra)
        assertTrue("the whole tail and the capture delay fit in the wait that always ends it", CaptureTail.TAIL_MS + extra + 100 <= CaptureTail.MAX_WAIT_MS)
    }
}
