package app.odicto.mobile.recording

import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Tells whether a voice still sounds at the end of the recording so far. People often let go while their last word
 * still sounds, so the capture loop asks this after a stop request and keeps the microphone open a little longer.
 *
 * Loudness only, on the device: each 20 ms window is compared with the quiet and the loud parts of this same
 * recording, so a steady fan or a noisy room does not read as a voice. Other people who talk near the phone can. A
 * wrong answer costs little: "no" ends the recording where it ended before, "yes" waits at most
 * [CaptureTail.MAX_EXTRA_MS]. Used by the capture thread alone.
 */
internal class EndingVoice {
    private val loudness = IntArray(LEVELS)
    private val recent = IntArray(RECENT_WINDOWS)
    private var windows = 0
    private var energy = 0L
    private var filled = 0
    /** How much longer the recording runs because the voice still sounded, in milliseconds. */
    var extraMs = 0L
        private set

    /** Adds [count] bytes of 16 kHz 16-bit mono sound. Reads of any even size give the same answer. */
    fun add(pcm: ByteArray, count: Int) {
        for (i in 0 until count - 1 step 2) {
            val sample = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255)).toShort().toLong()
            energy += sample * sample
            if (++filled == WINDOW_SAMPLES) {
                val level = (10 * log10(energy.toDouble() / WINDOW_SAMPLES + 1)).roundToInt().coerceIn(0, LEVELS - 1)
                loudness[level]++
                recent[windows % RECENT_WINDOWS] = level
                windows++; energy = 0; filled = 0
            }
        }
    }

    /**
     * The frame to stop at, asked after a stop request: one step past [framesRead] while a voice still sounds there and
     * the extra time is not used up, else [stopFrame] itself.
     */
    fun extend(framesRead: Long, stopFrame: Long): Long {
        if (framesRead < stopFrame || extraMs >= CaptureTail.MAX_EXTRA_MS || !sounds()) return stopFrame
        extraMs += CaptureTail.STEP_MS
        return framesRead + CaptureTail.STEP_MS * CaptureTail.RATE / 1000
    }

    fun sounds(): Boolean {
        if (windows < MIN_WINDOWS) return false
        val threshold = maxOf(voiceLevel() - BELOW_LOUD_DB, levelAt(QUIET_SHARE) + ABOVE_QUIET_DB)
        return recent.any { it >= threshold }
    }

    /**
     * How loud the voice is in this recording: measured only over the windows near the loudest ones, so long pauses
     * do not pull it down to the level of the room.
     */
    private fun voiceLevel(): Int {
        var loudest = LEVELS
        var seen = 0
        while (seen < LOUDEST_WINDOWS) seen += loudness[--loudest]
        return levelAt(LOUD_SHARE, from = (loudest - VOICE_RANGE_DB).coerceAtLeast(0))
    }

    /** The level that [share] of the windows stay at or under, counting only windows at level [from] or above. */
    private fun levelAt(share: Double, from: Int = 0): Int {
        var total = 0
        for (level in from until LEVELS) total += loudness[level]
        val rank = (share * (total - 1)).toInt()
        var seen = 0
        for (level in from until LEVELS) { seen += loudness[level]; if (seen > rank) return level }
        return LEVELS - 1
    }

    private companion object {
        const val WINDOW_SAMPLES = CaptureTail.RATE / 50
        /** Decibels above one sample step; the loudest 16-bit sound is about 90. */
        const val LEVELS = 96
        /** 0.3 s: too little sound to know what is quiet and what is loud. */
        const val MIN_WINDOWS = 15
        /** The last 100 ms, so the short silence inside a word ("sto-p") does not end it. */
        const val RECENT_WINDOWS = 5
        const val QUIET_SHARE = 0.1
        const val LOUD_SHARE = 0.8
        /** The loudest 0.2 s, so a short knock does not count as the voice. Fewer than [MIN_WINDOWS]. */
        const val LOUDEST_WINDOWS = 10
        const val VOICE_RANGE_DB = 25
        const val BELOW_LOUD_DB = 18
        const val ABOVE_QUIET_DB = 8
    }
}
