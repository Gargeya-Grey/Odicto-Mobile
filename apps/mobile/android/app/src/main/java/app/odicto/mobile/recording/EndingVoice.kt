package app.odicto.mobile.recording

import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Tells whether a voice still sounds at the end of the recording so far. People often let go while their last word
 * still sounds, so the capture loop asks this after a stop request and keeps the microphone open a little longer.
 *
 * Loudness only, on the device: each 20 ms window is compared with the quiet and the loud parts of this same
 * recording, so a steady fan or a noisy room does not read as a voice. A wrong answer costs little: "no" ends the
 * recording where it ended before, "yes" waits at most [CaptureTail.MAX_EXTRA_MS]. Used by the capture thread alone.
 */
internal class EndingVoice {
    private val loudness = IntArray(LEVELS)
    private val recent = IntArray(RECENT_WINDOWS)
    private var windows = 0
    private var energy = 0L
    private var filled = 0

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

    fun sounds(): Boolean {
        if (windows < MIN_WINDOWS) return false
        val threshold = maxOf(levelAt(LOUD_SHARE) - BELOW_LOUD_DB, levelAt(QUIET_SHARE) + ABOVE_QUIET_DB)
        return recent.any { it >= threshold }
    }

    /** The level that [share] of all windows stay at or under. */
    private fun levelAt(share: Double): Int {
        val rank = (share * (windows - 1)).toInt()
        var seen = 0
        for (level in loudness.indices) { seen += loudness[level]; if (seen > rank) return level }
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
        const val LOUD_SHARE = 0.9
        const val BELOW_LOUD_DB = 18
        const val ABOVE_QUIET_DB = 8
    }
}
