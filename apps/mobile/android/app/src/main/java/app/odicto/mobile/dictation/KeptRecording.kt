package app.odicto.mobile.dictation

import android.os.SystemClock

/**
 * The sound of one dictation, frame by frame as the microphone gave it (16 kHz, 16-bit, mono). It exists in memory only: nothing
 * may write it to a file, a log or the history. Whoever holds it calls [wipe] when it is over.
 */
internal class RecordedSound {
    private val frames = ArrayList<ByteArray>()
    @get:Synchronized var bytes = 0L; private set
    private var over = false
    /** A frame that the microphone still gives after the end is not kept. */
    @Synchronized fun add(frame: ByteArray) { if (over) frame.fill(0) else { frames.add(frame); bytes += frame.size } }
    @Synchronized fun frames(): List<ByteArray> = frames.toList()
    @Synchronized fun wipe() { frames.forEach { it.fill(0) }; frames.clear(); bytes = 0; over = true }
}

/**
 * A dictation that failed, kept so that the user can send it again without speaking. [VoiceSession] holds at most one, for [KEEP_MS]
 * after the first failure; a retry that fails does not start that time again.
 *
 * [operation] is the dictation's own id. Its retry goes on under it, so the history shows one dictation once.
 * [partlyTyped]: Live had already typed some of these words into the field. Their retry goes to Copy and never writes them twice.
 * [words]: the most that was understood of it so far, so a retry that understands less takes nothing away.
 */
internal class KeptRecording(val operation: String, val sound: RecordedSound, val partlyTyped: Boolean, val failedAt: Long, val words: String) {
    /** By the clock that also runs while the phone sleeps. */
    val leftMs get() = failedAt + KEEP_MS - SystemClock.elapsedRealtime()

    companion object {
        const val KEEP_MS = 10 * 60_000L
        /** Half a second. Less than that is a slip of the finger or a setting that is missing, not something to say again. */
        const val MIN_BYTES = 16_000L
    }
}
