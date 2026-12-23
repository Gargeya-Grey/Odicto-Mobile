package app.odicto.mobile.network

import org.json.JSONObject

/**
 * The provider's side of one recording, as the recording service sees it. Answers come back as events on any thread:
 * `ready`, `interim`, `final`, `notice`, `processing`, `result` and `error`. [DirectVoiceTransport] is the real one.
 */
internal interface VoiceTransport {
    /** How long the service waits for the Live final after release before it calls [finishLiveFallback]. */
    val liveFinalizationWaitMs: Long
    /** How long the service then waits before it gives up. */
    val liveFallbackWaitMs: Long
    /** How long the service waits for [finish] in Raw and AI before it reports a timeout. */
    val finishLimitMs: Long
    fun open()
    /** Adds microphone PCM (16 kHz, 16-bit, mono). False when it could not be taken. */
    fun sendAudio(bytes: ByteArray, count: Int): Boolean
    /** The recording is complete. Blocks; call it off the main thread. */
    fun finish()
    /** The wait for a Live final is over: finish with what there is. */
    fun finishLiveFallback()
    /** Ends the session. No event follows. */
    fun cancel()
}

internal fun interface VoiceTransportFactory {
    fun create(config: DirectVoiceConfig, operation: String, editor: Long, event: (JSONObject) -> Unit, log: (String) -> Unit): VoiceTransport
}
