package app.odicto.mobile.network

/**
 * One recording's speech-to-text for Raw and AI. [DirectVoiceTransport] feeds it PCM while the user speaks and asks
 * for the words on release. [GeminiTranscriber] and [GroqTranscriber] are the two engines.
 */
internal interface SpeechEngine {
    /** PCM samples accepted so far. */
    val sampleCount: Long
    /** The longest [finish] and [refine] take together, in milliseconds. The service waits a little longer than this. */
    val finishBudgetMs: Long
    fun start()
    /** Adds PCM (16 kHz, 16-bit, mono). False when the recording limit is reached or the session is over. */
    fun append(pcm: ByteArray, count: Int): Boolean
    /** Ends the recording and returns the words; blank when nothing was said. Blocks. Throws [ProviderFailure]. */
    fun finish(): String
    /** Raw only: the provider's own clean-up of [heard]. Never loses the words: any problem returns [heard]. */
    fun refine(heard: String): String = heard
    /** Ends the session without touching the network: no request starts after this. Safe on any thread. */
    fun abandon()
    /** [abandon], and ends a request that is running. Closing a socket can block, so call it off the main thread. */
    fun cancel()
}
