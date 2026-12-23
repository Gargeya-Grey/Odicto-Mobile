package app.odicto.mobile.network

import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * One Live dictation on `gemini-transcribe-live-1`: Smart mode, one manual activity from the first word to release.
 *
 * The session keeps its microphone audio in memory until it ends, and that decides everything else:
 *  - The microphone never waits for the socket. Audio recorded before the handshake finishes is sent the moment it does.
 *  - A lost socket is not a lost dictation. Google closes Live sockets under load (close code 1011), so the session
 *    opens a new one, at most [RECONNECT_DELAYS_MS] times, and sends the audio again from the start. The words already
 *    on screen stay there until the new transcript has caught up with them.
 *  - Release always produces a transcript. When the socket is healthy, the Live final arrives a fraction of a second
 *    after `activityEnd`. When it is not (still connecting, catching up after a replay, out of reconnects), the same
 *    audio goes to `gemini-transcribe-1` through [rescuer], with that engine's repeats. When the socket is healthy but the final is late, that
 *    request and the socket race, and the first transcript ends the session.
 *
 * Request-scoped: the audio is zeroed when the session ends or is cancelled, nothing touches disk, and the log carries
 * phases, sizes, codes and durations only.
 */
internal class GeminiLiveSession(
    private val key: String,
    private val model: String,
    private val languages: List<String>,
    private val vocabulary: List<String>,
    private val hinglishOutput: Boolean,
    private val operation: String,
    private val editor: Long,
    private val factory: WebSocket.Factory,
    private val event: (JSONObject) -> Unit,
    /** Builds the `gemini-transcribe-1` engine that finishes the dictation when Live cannot. */
    private val rescuer: () -> GeminiTranscriber,
    private val log: (String) -> Unit = {},
    /** Runs blocking work (the rescue request, socket teardown) off the caller's thread. */
    private val background: (() -> Unit) -> Unit = BACKGROUND,
    private val later: (Long, () -> Unit) -> Unit = LATER,
    private val now: () -> Long = System::nanoTime,
) {
    private enum class Phase { CONNECTING, STREAMING, WAITING, DEGRADED, ENDING, RESCUE, DONE }

    private var phase = Phase.CONNECTING
    private var socket: WebSocket? = null
    private var generation = 0
    private var reconnects = 0
    private var audio = ByteArray(INITIAL_BYTES)
    private var audioLen = 0
    private var sent = 0
    /** When the server has had time to transcribe a replayed backlog. Before that, release goes to the rescue. */
    private var caughtUpAt = 0L
    private var committed = ""
    private var shown = ""
    /** After a reconnect: keep what is on screen until the new transcript is at least as long. */
    private var holding = false
    private var finishing = false
    private var finalAfterEnd = false
    /** After release: words arrived after the last final and have no final of their own yet, so the turn is not over. */
    private var unfinished = false
    /** Counts the transcript messages after release. A settle timer acts only when none arrived after its own. */
    private var heard = 0
    private var turnDone = false
    private var cancelled = false
    private var rescue: GeminiTranscriber? = null
    /** The rescue request runs while the socket can still deliver its final. */
    private var racing = false
    /** The rescue lost the race by failing: the message to end with when the final does not come either. */
    private var rescueError: String? = null
    private val openedAt = now()

    fun open() {
        val id = synchronized(this) {
            if (cancelled || generation != 0) return
            ++generation
        }
        // Ready at once: the audio is buffered here, so the first words are never held back by the handshake.
        emit(JSONObject().put("type", "ready").put("operationId", operation).put("editorSession", editor))
        connect(id)
    }

    private fun connect(id: Int) {
        val request = Request.Builder().url(ENDPOINT).header("x-goog-api-key", key).build()
        val created = factory.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened(id, webSocket)
            override fun onMessage(webSocket: WebSocket, text: String) = received(id, webSocket, text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = received(id, webSocket, bytes.utf8())
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                lost(id, t.javaClass.simpleName, http = response?.code, offline = NoConnection.isWhy(t))
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null); lost(id, "close", close = code, said = reason) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(id, "close", close = code, said = reason)
        })
        synchronized(this) { if (current(id)) { if (socket == null) socket = created } else created.cancel() }
    }

    /** True while socket [id] is the one this session listens to. */
    private fun current(id: Int) = !cancelled && id == generation &&
        (phase == Phase.CONNECTING || phase == Phase.STREAMING || phase == Phase.ENDING)

    @Synchronized private fun opened(id: Int, webSocket: WebSocket) {
        if (!current(id)) { webSocket.cancel(); return }
        socket = webSocket
        webSocket.send(setup(model, languages, vocabulary).toString())
    }

    /**
     * How long the Live final has to itself after release before [timeout] starts the rescue beside it. Measured: 0.2 to
     * 0.4 s for 8 s of speech and 0.7 s for 36 s, so the wait grows with the recording. A final that is later than this
     * was seen to take seconds, and the rescue costs one request, so it starts early and the first transcript wins.
     */
    val finalWaitMs: Long
        @Synchronized get() = maxOf(1_200L, 700L + audioLen / 32L * 30L / 1_000L)

    /** How long finishing through `gemini-transcribe-1` can take for this session's audio, with a margin for the hand-over. */
    val rescueWaitMs: Long
        @Synchronized get() = GeminiTranscriber.budgetMs(audioLen.toLong()) + LATE_FINAL_MS + 1_500L

    /** Adds microphone PCM (16 kHz, 16-bit, mono). False only when the session is over or the recording limit is reached. */
    @Synchronized fun sendAudio(bytes: ByteArray, count: Int): Boolean {
        if (cancelled || finishing || phase == Phase.RESCUE || phase == Phase.DONE) return false
        if (count !in 0..bytes.size || audioLen + count > DirectVoiceTransport.MAX_PCM_BYTES) return false
        if (audioLen + count > audio.size) {
            val bigger = audio.copyOf(minOf(DirectVoiceTransport.MAX_PCM_BYTES, maxOf(audio.size * 2, audioLen + count)))
            audio.fill(0)
            audio = bigger
        }
        System.arraycopy(bytes, 0, audio, audioLen, count)
        audioLen += count
        if (phase == Phase.STREAMING) pump(all = false)
        return true
    }

    /** Sends buffered audio in 100 ms messages, the size Google recommends. A slow socket keeps its backlog here, not in OkHttp's queue. */
    private fun pump(all: Boolean) {
        val ws = socket ?: return
        while (sent < audioLen) {
            val pending = audioLen - sent
            if (!all && (pending < CHUNK_BYTES || ws.queueSize() > QUEUE_LIMIT_BYTES)) return
            val count = minOf(CHUNK_BYTES, pending)
            val sentOk = ws.send(AUDIO_HEAD + audio.toByteString(sent, count).base64() + AUDIO_TAIL)
            // A refused send means the socket is closing: its callback decides what happens next.
            if (!sentOk) return
            sent += count
        }
    }

    /** Called on IO after the capture loop has stopped. */
    fun finish() {
        val next: (() -> Unit)? = synchronized(this) {
            if (cancelled || finishing || phase == Phase.RESCUE || phase == Phase.DONE) return
            finishing = true
            if (audioLen == 0) { fail("No speech heard. Try again."); return }
            val ws = socket
            val healthy = phase == Phase.STREAMING && ws != null && now() >= caughtUpAt && audioLen - sent <= BEHIND_LIMIT_BYTES
            if (healthy) pump(all = true)
            if (healthy && sent == audioLen && ws?.send(ACTIVITY_END) == true) {
                phase = Phase.ENDING
                log("live release sentBytes=$sent reconnects=$reconnects")
                null
            } else startRescue(if (healthy) "send_refused" else "not_ready_${phase.name.lowercase()}")
        }
        next?.invoke()
    }

    /**
     * The Live final is late: take the final that arrived, or start `gemini-transcribe-1` on the same audio and keep
     * listening. The first of the two transcripts ends the session.
     */
    fun timeout() {
        val next: (() -> Unit)? = synchronized(this) {
            if (cancelled || phase != Phase.ENDING || racing) return
            if (finalAfterEnd && !unfinished) { complete(committed); null } else startRescue("no_final", race = true)
        }
        next?.invoke()
    }

    fun cancel() {
        val (ws, engine) = synchronized(this) {
            if (cancelled) return
            cancelled = true
            val held = socket to rescue
            socket = null; rescue = null
            held.second?.abandon()
            wipe()
            held
        }
        // A TLS close can write to the network, so it stays off the caller, which is often the UI thread.
        if (ws != null || engine != null) background { ws?.cancel(); engine?.cancel() }
    }

    private fun received(id: Int, webSocket: WebSocket, text: String) {
        val next: (() -> Unit)? = synchronized(this) {
            if (!current(id)) return
            val message = try { JSONObject(text) } catch (_: Exception) { return@synchronized drop(id, "invalid_message") }
            if (message.has("error")) return@synchronized drop(id, "server_error")
            if (message.has("setupComplete") && phase == Phase.CONNECTING) {
                if (!webSocket.send(ACTIVITY_START)) return
                phase = Phase.STREAMING
                sent = 0
                // The whole recording is sent again, so the new socket transcribes it from the first word.
                committed = ""
                // The server transcribes a replay faster than real time, but not at once (measured: about four times).
                caughtUpAt = now() + audioLen / 32L * 1_000_000L / REPLAY_SPEED
                log("live streaming afterOpenMs=${(now() - openedAt) / 1_000_000} replayBytes=$audioLen reconnects=$reconnects")
                pump(all = false)
            }
            val content = message.optJSONObject("serverContent") ?: return
            val final = content.optJSONObject("inputTranscription")?.optString("text").orEmpty().trim()
            val interim = content.optJSONObject("interimInputTranscription")?.optString("text").orEmpty().trim()
            if (final.isNotEmpty()) {
                committed = join(committed, final)
                if (committed.length > MAX_TEXT) { fail("Transcript limit reached."); return }
                if (phase == Phase.ENDING) { finalAfterEnd = true; unfinished = false } else show(committed)
            } else if (interim.isNotEmpty()) {
                if (phase == Phase.ENDING) unfinished = true
                show(join(committed, interim))
            }
            if (phase == Phase.ENDING) {
                if (content.optBoolean("generationComplete") || content.optBoolean("turnComplete")) turnDone = true
                if (finalAfterEnd && turnDone) complete(committed)
                else if (final.isNotEmpty() || interim.isNotEmpty()) {
                    val mark = ++heard
                    // The turn signal normally arrives with the final. Without it, a quiet period after the last
                    // final ends the turn; any later words start the wait again.
                    if (final.isNotEmpty()) return@synchronized { later(SETTLE_MS) { settle(id, mark) } }
                }
            }
            null
        }
        next?.invoke()
    }

    @Synchronized private fun settle(id: Int, mark: Int) {
        if (current(id) && phase == Phase.ENDING && finalAfterEnd && !unfinished && mark == heard) complete(committed)
    }

    /** The current socket said something unusable: treat it as lost. */
    private fun drop(id: Int, why: String): (() -> Unit)? {
        socket?.cancel()
        return lostLocked(id, why, null, null)
    }

    private fun lost(id: Int, why: String, http: Int? = null, close: Int? = null, offline: Boolean = false, said: String = "") {
        val next = synchronized(this) { lostLocked(id, why, http, close, offline, said) }
        next?.invoke()
    }

    private fun lostLocked(id: Int, why: String, http: Int?, close: Int?, offline: Boolean = false, said: String = ""): (() -> Unit)? {
        if (!current(id)) return null
        socket = null
        log("live lost why=$why http=$http close=$close phase=${phase.name.lowercase()} reconnects=$reconnects sentBytes=$sent")
        return when {
            // The key, the project or the model is wrong: a new socket or another model with the same key cannot help.
            http != null && http in 400..499 && http != 408 && http != 429 -> {
                fail(DirectVoiceTransport.providerError("Gemini Live", http)); null
            }
            close != null && googleRefusesKey(close, said) -> { fail(DirectVoiceTransport.providerError("Gemini Live", close, said)); null }
            phase == Phase.ENDING && !racing -> startRescue("lost_after_release")
            // The rescue already runs: it finishes alone, or it has failed and nothing is left to wait for.
            phase == Phase.ENDING -> { val failed = rescueError; if (failed != null) fail(failed) else phase = Phase.RESCUE; null }
            // Out of quota, a refused setup, or no reconnects left: stop trying Live and keep recording.
            http == 429 || close == 1007 || close == 1008 || reconnects >= RECONNECT_DELAYS_MS.size -> {
                phase = Phase.DEGRADED
                emit(JSONObject().put("type", "notice").put("text", "${if (offline) "No connection" else "Live is busy"}. Your words will appear when you finish."))
                null
            }
            else -> {
                phase = Phase.WAITING
                holding = shown.isNotEmpty()
                val wait = RECONNECT_DELAYS_MS[reconnects++]
                ({ later(wait) { reconnect(id) } })
            }
        }
    }

    private fun reconnect(id: Int) {
        val next = synchronized(this) {
            if (cancelled || phase != Phase.WAITING || id != generation) return
            phase = Phase.CONNECTING
            ++generation
        }
        connect(next)
    }

    /**
     * Returns the step that transcribes the buffered audio. It leaves Live for good, unless [race] keeps the socket open
     * for a late final. Call with the lock held; run the result without it.
     */
    private fun startRescue(why: String, race: Boolean = false): () -> Unit {
        racing = race
        if (!race) phase = Phase.RESCUE
        val ws = if (race) null else socket
        if (!race) socket = null
        val engine = rescuer()
        rescue = engine
        val pcm = audio
        val count = audioLen
        log("live rescue why=$why pcmBytes=$count reconnects=$reconnects")
        return {
            background {
                ws?.cancel()
                // The session may have ended while this waited for a thread: then no request starts.
                if (synchronized(this) { cancelled || rescue !== engine }) return@background
                val started = now()
                val failure = try {
                    val text = engine.transcribe(pcm, count)
                    log("live rescue done ms=${(now() - started) / 1_000_000}")
                    // No words is no transcript: an open socket may still deliver its final, as after a failed rescue.
                    if (text.isBlank()) "No speech heard. Try again." else {
                        synchronized(this) {
                            if (!cancelled && rescue === engine && (phase == Phase.RESCUE || phase == Phase.ENDING)) { rescue = null; complete(text) }
                        }
                        null
                    }
                } catch (e: ProviderFailure) {
                    e.message ?: "Provider request failed."
                } catch (e: Exception) {
                    log("live rescue failed: ${e.javaClass.simpleName}")
                    "Provider connection failed. Check your internet connection and try again."
                }
                if (failure != null) rescueFailed(engine, failure)
            }
        }
    }

    /** A failed rescue ends the session, unless the socket is still open: then the Live final gets [LATE_FINAL_MS] more. */
    private fun rescueFailed(engine: GeminiTranscriber, message: String) {
        synchronized(this) {
            if (cancelled || rescue !== engine) return
            rescue = null
            if (phase != Phase.ENDING || socket == null) { fail(message); return }
            rescueError = message
            log("live rescue failed first, waiting for the live final")
        }
        later(LATE_FINAL_MS) { synchronized(this) { if (phase == Phase.ENDING) fail(message) } }
    }

    /** The session is over: a rescue request that is still running has nothing left to deliver. */
    private fun endRescue() {
        val engine = rescue ?: return
        rescue = null
        engine.abandon()
        background { engine.cancel() }
    }

    private fun show(text: String) {
        val display = hinglish(text)
        if (holding) { if (display.length < shown.length) return; holding = false }
        if (display.isEmpty() || display == shown) return
        shown = display
        emit(JSONObject().put("type", "interim").put("text", display))
    }

    private fun complete(text: String) {
        if (cancelled || phase == Phase.DONE) return
        val output = hinglish(text.trim())
        if (output.isBlank()) { fail("No speech heard. Try again."); return }
        phase = Phase.DONE
        endRescue()
        emit(JSONObject().put("type", "final").put("text", output))
        emit(JSONObject().put("type", "result").put("operationId", operation).put("editorSession", editor)
            .put("text", output).put("transcript", output))
        socket?.close(1000, null); socket = null
        wipe()
    }

    private fun fail(message: String) {
        if (cancelled || phase == Phase.DONE) return
        phase = Phase.DONE
        endRescue()
        emit(JSONObject().put("type", "error").put("message", message))
        socket?.cancel(); socket = null
        wipe()
    }

    private fun wipe() {
        audio.fill(0)
        audio = EMPTY
        audioLen = 0; sent = 0; committed = ""; shown = ""
    }

    private fun hinglish(text: String) = if (hinglishOutput) HinglishTransliterator.toHinglish(text) else text

    private fun emit(value: JSONObject) { if (!cancelled) event(value) }

    companion object {
        const val MODEL = "gemini-transcribe-live-1"
        const val ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        /** Waits before the second, third and fourth socket of one session. */
        val RECONNECT_DELAYS_MS = longArrayOf(150, 400, 900)
        /** 100 ms of 16 kHz 16-bit mono. */
        private const val CHUNK_BYTES = 3_200
        /** OkHttp closes a socket with more than 16 MiB queued; a slow link stops far below that and keeps its backlog here. */
        private const val QUEUE_LIMIT_BYTES = 512 * 1024L
        /** More than two seconds not yet handed to the socket at release: the link is behind, so the rescue is faster. */
        private const val BEHIND_LIMIT_BYTES = 64_000
        private const val REPLAY_SPEED = 3L
        private const val SETTLE_MS = 250L
        /** After a failed rescue, how much longer an open socket may still deliver its final. */
        private const val LATE_FINAL_MS = 3_000L
        private const val MAX_TEXT = 100_000
        private const val INITIAL_BYTES = 256 * 1024
        private const val ACTIVITY_START = "{\"realtimeInput\":{\"activityStart\":{}}}"
        private const val ACTIVITY_END = "{\"realtimeInput\":{\"activityEnd\":{}}}"
        private const val AUDIO_HEAD = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\""
        private const val AUDIO_TAIL = "\"}}}"
        private val EMPTY = ByteArray(0)
        private val timer: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "odicto-live-timer").apply { isDaemon = true } }
        }
        internal val BACKGROUND: (() -> Unit) -> Unit = { task -> HttpClients.shared.dispatcher.executorService.execute(task) }
        internal val LATER: (Long, () -> Unit) -> Unit = { ms, task -> timer.schedule(task, ms, TimeUnit.MILLISECONDS) }

        /**
         * Manual activity detection (the app marks the start and the end), Smart transcription, text only.
         * [languages] are BCP-47 codes from Google's table; empty means automatic detection.
         */
        fun setup(model: String, languages: List<String> = emptyList(), vocabulary: List<String> = emptyList()): JSONObject {
            val transcription = JSONObject().put("mode", "SMART").put("languageCodes", JSONArray(languages))
            if (vocabulary.isNotEmpty()) transcription.put("customVocabulary", JSONArray(vocabulary))
            return JSONObject().put("setup", JSONObject()
                .put("model", "models/$model").put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
                .put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", true)))
                .put("inputAudioTranscription", transcription))
        }

        /**
         * A final is one finished segment, and an interim is the text of the segment still being spoken, so both go
         * after the finals before them. Measured: one manual activity gives one final, after `activityEnd`.
         */
        internal fun join(before: String, next: String): String = when {
            before.isEmpty() -> next
            next.isEmpty() -> before
            else -> "$before $next"
        }
    }
}
