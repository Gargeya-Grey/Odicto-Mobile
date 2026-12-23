package app.odicto.mobile.recording

/**
 * How the microphone buffers and when it may stop. After a stop request the capture loop reads on until the audio
 * covers the request plus a short tail, so a word spoken while the finger lifts is not cut off. While a voice still
 * sounds at that point ([EndingVoice]) it reads on in short steps, and it never waits longer than [MAX_WAIT_MS].
 * Frames are counted from the start of recording at 16 kHz mono.
 */
internal object CaptureTail {
    const val RATE = 16_000
    /** Enough to keep a word ending that trails the finger, short enough that release feels immediate. */
    const val TAIL_MS = 120L
    const val MAX_WAIT_MS = 600L
    /** One step of the longer tail while a voice still sounds, and the most those steps add: about half a second in all. */
    const val STEP_MS = 40L
    const val MAX_EXTRA_MS = 360L
    /** Assumed capture delay when Android gives no timestamp (Android 6, or the call fails). */
    private const val FALLBACK_LATENCY_MS = 100L

    /**
     * Bytes per microphone read. Short reads cut the wait for the last frame after release; Live sends each read as
     * it arrives, so it reads 20 ms at a time, and Raw and AI (compressed in memory) read 40 ms.
     */
    fun frameBytes(mode: String) = if (mode == "live") 640 else 1_280

    /** Frames the pre-connect backlog keeps: [BACKLOG_BYTES] of audio whatever the read size. */
    fun backlogFrames(frameBytes: Int) = (BACKLOG_BYTES / frameBytes).toInt()

    /** Sixteen seconds of 16 kHz 16-bit mono, just past the connect timeout. */
    const val BACKLOG_BYTES = 16L * RATE * 2

    /** One second of audio, and at least four times the platform minimum: a busy main thread cannot overrun it. */
    fun bufferBytes(minBufferBytes: Int) = maxOf(minBufferBytes * 4, RATE * 2)

    /** The frame the stop request plus the tail falls on, from an AudioTimestamp (frame [stampFrame] was captured at [stampNanos]). */
    fun stopFrame(stampFrame: Long, stampNanos: Long, requestNanos: Long): Long =
        stampFrame + (requestNanos - stampNanos) * RATE / 1_000_000_000L + TAIL_MS * RATE / 1000

    /** Without a timestamp: the frames already read, plus the assumed capture delay and the tail. */
    fun fallbackStopFrame(framesRead: Long): Long = framesRead + (FALLBACK_LATENCY_MS + TAIL_MS) * RATE / 1000

    /** Bytes to read next: a whole frame while recording, then only what is left before [stopFrame]. */
    fun nextRead(frameBytes: Int, framesRead: Long, stopFrame: Long): Int =
        if (stopFrame == Long.MAX_VALUE) frameBytes else ((stopFrame - framesRead) * 2).coerceIn(2L, frameBytes.toLong()).toInt()

    /** The next stop frame: one step on while a voice still [sounds] and the extra time is not used up, else unchanged. */
    fun extended(framesRead: Long, stopFrame: Long, extraMs: Long, sounds: () -> Boolean): Long =
        if (framesRead >= stopFrame && extraMs < MAX_EXTRA_MS && sounds()) framesRead + STEP_MS * RATE / 1000 else stopFrame

    fun done(framesRead: Long, stopFrame: Long, waitedMs: Long) = framesRead >= stopFrame || waitedMs >= MAX_WAIT_MS

    /**
     * The loudest sample below which a recording is digital silence (a muted or blocked microphone): about -55 dBFS,
     * well under quiet speech. Raw and AI then fail on the device instead of uploading silence; Live is left alone.
     */
    const val SILENCE_PEAK = 60

    fun digitalSilence(mode: String, maxPeak: Int) = mode != "live" && maxPeak < SILENCE_PEAK
}
