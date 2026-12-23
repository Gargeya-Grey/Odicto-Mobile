package app.odicto.mobile.network

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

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

/** The provider answered, and found no words in the recording. */
internal const val NO_SPEECH = "No speech heard. Try again."

/**
 * A phone without a connection: airplane mode, a lift, a change of network. The provider got nothing, so asking again costs
 * nothing and can never write words twice. [GeminiTranscriber] therefore keeps asking until its time budget ends.
 */
internal object NoConnection {
    const val WAITING = "No connection. Trying again…"
    const val GAVE_UP = "No internet connection. Connect and try again."
    /** True when the phone found no way to the provider. A timeout is not proof: the provider may have the request. */
    fun isWhy(error: Throwable?) = error is UnknownHostException || error is ConnectException || error is NoRouteToHostException
}
