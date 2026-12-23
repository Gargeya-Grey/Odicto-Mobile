package app.odicto.mobile.network

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A provider answered with an error, or the request could not be made. [status] is the HTTP status when there was one. */
internal class ProviderFailure(message: String, val status: Int? = null) : Exception(message)

/**
 * Speech to text for Raw and AI with `gemini-transcribe-1`, in Smart mode (punctuation, capitals, numbers, fillers
 * removed), so no second formatting request is needed.
 *
 * The recording uploads while the user is still speaking. [start] opens one `generateContent` request whose JSON body
 * is written as the audio arrives: lossless FLAC, base64 inside `inlineData`. On release only the last fraction of a
 * second is left to send, and the connection was opened during speech, so the wait after release is the model's own
 * time. Measured on a phone on 11 Dec 2026: about 0.5 s after the last byte for 8 s of speech.
 *
 * The same audio stays in memory until the transcript is back. When the streamed request fails for a reason that a
 * repeat can cure (HTTP 500, 502, 503, 504, or a network error), the whole recording is posted again, at most
 * [RETRY_DELAYS_MS] times with a short wait before each. No text exists until a request succeeds, so a repeat can
 * never insert words twice. A key, quota, model or request error (401, 403, 404, 429, 400) fails at once.
 *
 * A request that never left the phone completely does not count: without a connection ([NoConnection]) the recording is
 * tried again until the time budget ends.
 *
 * [finish] has one time budget ([budgetMs]) for the streamed request and every repeat. A slow link gets the time to
 * send a long recording; a request that makes no progress is dropped after [ANSWER_WAIT_MS], and no repeat starts
 * when too little time is left for it, so the caller always gets the provider's own error before its own timeout.
 *
 * A request the provider holds without an answer does not make the user wait for that limit. When a request is
 * completely sent and silent for [slowAfterMs], the same recording goes out again beside it, and the first transcript
 * wins. Measured on 11 Dec 2026: Google held one request for 17 s and answered the next one in 1 s. At most
 * [MAX_OPEN] requests are open at once, and they count toward the same five requests a recording may use.
 *
 * Request-scoped: nothing touches disk, every buffer is zeroed when the result is back or on [cancel], and the log
 * carries durations, sizes, status codes and attempt counts only.
 */
internal class GeminiTranscriber(
    private val key: String,
    private val languages: List<String>,
    private val vocabulary: List<String>,
    /** No call timeout: the streamed request lasts as long as the recording. */
    private val streamClient: OkHttpClient,
    private val retryClient: OkHttpClient,
    private val log: (String) -> Unit = {},
    /** One short line for the user whenever a wait changes its reason. */
    private val notice: (String) -> Unit = {},
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val url: String = ENDPOINT,
    /** Replaces [slowAfterMs] in tests. */
    private val slowAfter: Long? = null,
    private val now: () -> Long = System::nanoTime,
) : SpeechEngine {
    private val queue = LinkedBlockingQueue<ByteArray>()
    /** One entry for each request that ended, in the order they ended. */
    private val answers = LinkedBlockingQueue<Outcome>()
    private val posts = ArrayList<Call>()
    private var encoder: FlacEncoder? = null
    @Volatile private var streamCall: Call? = null
    @Volatile private var streaming = false
    @Volatile private var cancelled = false
    /** When the streamed request's body was completely written; 0 until then. */
    @Volatile private var bodySentAt = 0L
    private var finished = false
    private var finishedSamples = 0L
    /** [start] was called: the request may open. */
    private var wanted = false
    /** The recording holds a sound. Pure digital silence (a muted microphone) is never sent, streamed or whole. */
    private var heard = false
    private var result = ""
    private var startedAt = 0L

    /** PCM samples accepted so far; the total once [finish] has taken the recording. */
    override val sampleCount: Long get() = synchronized(this) { encoder?.sampleCount ?: finishedSamples }
    override val finishBudgetMs: Long get() = budgetMs(sampleCount * 2)

    /**
     * Allows the streamed request. It opens with the first audio that holds a sound, so the connection and the request
     * headers go out while the user speaks, and a recording of digital silence sends nothing at all.
     */
    override fun start() {
        synchronized(this) {
            if (cancelled || wanted) return
            wanted = true
            if (heard) begin()
        }
    }

    private fun begin() {
        synchronized(this) {
            if (cancelled || streamCall != null) return
            startedAt = now()
            val call = streamClient.newCall(request(StreamBody()))
            streamCall = call
            streaming = true
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = streamEnded(Outcome(error = e, sent = bodySentAt != 0L))
                override fun onResponse(call: Call, response: Response) = streamEnded(read(response))
            })
        }
    }

    private fun streamEnded(outcome: Outcome) {
        streaming = false
        // Nobody reads the queue any more: the complete file in the encoder is what a repeat sends.
        queue.clear()
        // Said while the user still speaks, so nobody finds out only after a long dictation.
        if (NoConnection.isWhy(outcome.error) && synchronized(this) { !finished && !cancelled }) notice("No connection yet. Trying again when you finish.")
        answers.put(outcome)
    }

    /** Adds PCM (16 kHz, 16-bit, mono). False when the recording limit is reached or the session is over. */
    override fun append(pcm: ByteArray, count: Int): Boolean = synchronized(this) {
        if (cancelled || finished) return false
        val flac = encoder ?: FlacEncoder().also { encoder = it }
        if (flac.sampleCount * 2 + count > DirectVoiceTransport.MAX_PCM_BYTES) return false
        flac.append(pcm, 0, count)
        if (!heard && loud(pcm, count)) { heard = true; if (wanted) begin() }
        if (streaming) flac.drain().takeIf { it.isNotEmpty() }?.let(queue::put)
        true
    }

    /**
     * Ends the recording and returns the transcript (blank when nothing was said). Blocks; call it off the main thread.
     * Throws [ProviderFailure] with a message the user can act on.
     */
    override fun finish(): String {
        var pcmBytes = 0L
        val file = synchronized(this) {
            if (cancelled) throw ProviderFailure("Cancelled")
            // A second call gets the first call's transcript; the audio is gone by then.
            if (finished) return result
            finished = true
            val flac = encoder
            if (flac == null) {
                // Nothing was recorded: the open request has no audio to wait for.
                queue.offer(ABORT); streamCall?.cancel()
                return ""
            }
            finishedSamples = flac.sampleCount
            pcmBytes = finishedSamples * 2
            if (!heard) {
                // Digital silence: nothing was sent while recording, and nothing is sent now.
                flac.clear(); encoder = null
                return ""
            }
            flac.end()
            val tail = flac.drain()
            val whole = flac.file()
            flac.clear(); encoder = null
            if (streaming) { if (tail.isNotEmpty()) queue.put(tail); queue.put(END) }
            whole
        }
        try {
            val released = now()
            val deadline = released + budgetMs(pcmBytes) * 1_000_000
            val slowNanos = (slowAfter ?: slowAfterMs(pcmBytes)) * 1_000_000
            val streamed = streamCall != null
            // When the newest request was completely sent; 0 while it is still going out.
            var newestSentAt: () -> Long = if (streamed) ({ bodySentAt }) else post(file, deadline)
            var open = 1
            var requests = 1
            var repeats = 0
            var last: Outcome? = null
            // An answer that no repeat can change (a quota, a bad key). It ends the recording once no request is open.
            var refusal: Outcome? = null
            // A request answered with no words. Like a refusal, it decides only once no request is open.
            var blank = false
            while (true) {
                val outcome = answers.poll(POLL_MS, TimeUnit.MILLISECONDS)
                if (cancelled) throw ProviderFailure("Cancelled")
                val time = now()
                if (outcome == null) {
                    if (time >= deadline) throw (refusal ?: last ?: Outcome(error = IOException("no reply in time"))).failure()
                    val streamSent = bodySentAt
                    // Its callback reports the end, like any other failed request.
                    if (streaming && streamSent != 0L && time - streamSent >= ANSWER_WAIT_MS * 1_000_000) streamCall?.cancel()
                    val sent = newestSentAt()
                    if (refusal == null && !blank && sent != 0L && time - sent >= slowNanos && open < MAX_OPEN && requests <= RETRY_DELAYS_MS.size &&
                        remainingMs(deadline) >= MIN_ATTEMPT_MS) {
                        notice(BUSY)
                        newestSentAt = post(file, deadline)
                        open++; requests++
                        log("speech request=$requests why=slow open=$open afterReleaseMs=${elapsedMs(released)}")
                    }
                    continue
                }
                open--
                log("speech reply status=${outcome.label} streamed=${streamed && requests == 1} requests=$requests open=$open afterReleaseMs=${elapsedMs(released)}")
                if (!outcome.sent) requests--
                // Only words end the recording while another request is open: that request may still hold the transcript.
                val text = outcome.text
                if (!text.isNullOrBlank()) { synchronized(this) { result = text }; return text }
                when {
                    text != null -> blank = true
                    outcome.retryable -> last = outcome
                    refusal == null -> refusal = outcome
                }
                if (open > 0) continue
                if (blank) return ""
                refusal?.let { throw it.failure() }
                if (requests > RETRY_DELAYS_MS.size) throw outcome.failure()
                val wait = RETRY_DELAYS_MS[minOf(repeats++, RETRY_DELAYS_MS.lastIndex)]
                // A repeat that cannot finish in the time left only delays the error.
                if (remainingMs(deadline) < wait + MIN_ATTEMPT_MS) throw outcome.failure()
                notice(if (NoConnection.isWhy(outcome.error)) NoConnection.WAITING else BUSY)
                pause(wait)
                if (cancelled) throw ProviderFailure("Cancelled")
                newestSentAt = post(file, deadline)
                open++; requests++
                log("speech request=$requests why=repeat afterReleaseMs=${elapsedMs(released)}")
            }
        } finally {
            // A request that lost the race is still open here.
            endCalls()
            file.fill(0)
        }
    }

    /** One recording that is already complete, with the same repeats. Used when a Live session cannot finish. */
    fun transcribe(pcm: ByteArray, count: Int): String {
        val taken = synchronized(this) {
            if (cancelled) throw ProviderFailure("Cancelled")
            finished
        }
        if (!taken) {
            // Compressing a long recording takes time. It runs outside the lock, so [abandon] never waits for it.
            val flac = FlacEncoder().also { it.append(pcm, 0, count) }
            val sound = loud(pcm, count)
            synchronized(this) {
                if (cancelled) { flac.clear(); throw ProviderFailure("Cancelled") }
                if (finished) flac.clear() else { encoder = flac; heard = sound }
            }
        }
        return finish()
    }

    /** Ends the session without touching the network: no request starts after this. Safe on any thread. */
    override fun abandon() {
        synchronized(this) {
            if (cancelled) return
            cancelled = true
            encoder?.clear(); encoder = null
        }
    }

    /** [abandon], and ends a request that is running. Closing a socket can block, so call it off the main thread. */
    override fun cancel() {
        abandon()
        queue.clear(); queue.offer(ABORT)
        endCalls()
    }

    private fun endCalls() {
        streamCall?.cancel()
        synchronized(posts) { posts.toList() }.forEach(Call::cancel)
    }

    /**
     * Sends the whole recording as one more request; its end arrives in [answers]. Returns the reader of the time its
     * body was completely written.
     */
    private fun post(file: ByteArray, deadline: Long): () -> Long {
        val body = WholeBody(file)
        val call = retryClient.newCall(request(body))
        // One request may use the time to send the file on a slow link, and never more than what is left.
        val limit = minOf(remainingMs(deadline), ANSWER_WAIT_MS + uploadAllowanceMs(file.size * 2L))
        call.timeout().timeout(maxOf(1L, limit), TimeUnit.MILLISECONDS)
        synchronized(posts) { posts.add(call) }
        if (cancelled) { answers.put(Outcome(error = IOException("Canceled"))); return { 0L } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { answers.put(Outcome(error = e, sent = body.sentAt != 0L)) }
            override fun onResponse(call: Call, response: Response) { answers.put(read(response)) }
        })
        return { body.sentAt }
    }

    private fun remainingMs(deadline: Long) = (deadline - now()) / 1_000_000
    private fun elapsedMs(startNanos: Long) = (now() - startNanos) / 1_000_000

    private fun request(body: RequestBody) = Request.Builder().url(url).header("x-goog-api-key", key).post(body).build()

    private fun read(response: Response): Outcome = response.use {
        val body = try { it.body?.string().orEmpty() } catch (e: IOException) { return Outcome(error = e) }
        if (!it.isSuccessful) return Outcome(status = it.code, said = body)
        try { Outcome(status = it.code, text = transcriptOf(JSONObject(body))) }
        catch (e: ProviderFailure) { Outcome(status = it.code, failure = e) }
        catch (_: Exception) { Outcome(status = it.code, failure = ProviderFailure("Invalid Gemini response. Try again.")) }
    }

    private fun tail(): String {
        val transcription = JSONObject().put("mode", "SMART")
        if (languages.isNotEmpty()) transcription.put("languageCodes", JSONArray(languages))
        if (vocabulary.isNotEmpty()) transcription.put("customVocabulary", JSONArray(vocabulary))
        return "\"}}]}],\"generationConfig\":" + JSONObject().put("audioTranscriptionConfig", transcription) + "}"
    }

    /** The JSON body written piece by piece as FLAC bytes arrive. Base64 needs groups of three bytes, so a remainder waits for the next piece. */
    private inner class StreamBody : RequestBody() {
        override fun contentType(): MediaType = JSON
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(HEAD); sink.flush()
            var carry = EMPTY
            var uploaded = 0L
            while (true) {
                val chunk = try { queue.poll(STALL_MS, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }
                    ?: throw IOException("the recording stalled")
                if (chunk === ABORT) throw IOException("Canceled")
                if (chunk === END) break
                val joined = if (carry.isEmpty()) chunk else carry + chunk
                val usable = joined.size - joined.size % 3
                if (usable > 0) { sink.writeUtf8(joined.toByteString(0, usable).base64()); sink.flush(); uploaded += usable }
                carry = if (usable == joined.size) EMPTY else joined.copyOfRange(usable, joined.size)
                chunk.fill(0); if (joined !== chunk) joined.fill(0)
            }
            if (carry.isNotEmpty()) sink.writeUtf8(carry.toByteString().base64())
            sink.writeUtf8(tail())
            sink.flush()
            bodySentAt = now()
            log("speech stream uploaded flacBytes=${uploaded + carry.size} whileRecordingMs=${elapsedMs(startedAt)}")
        }
    }

    /** The complete recording in one request, with a known length so it can be sent again. */
    private inner class WholeBody(private val file: ByteArray) : RequestBody() {
        private val end = tail()
        @Volatile var sentAt = 0L
        override fun contentType(): MediaType = JSON
        override fun contentLength(): Long = HEAD.length + (file.size + 2) / 3 * 4L + end.toByteArray().size
        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(HEAD)
            var offset = 0
            while (offset < file.size) {
                val count = minOf(SLICE_BYTES, file.size - offset)
                sink.writeUtf8(file.toByteString(offset, count).base64())
                offset += count
            }
            sink.writeUtf8(end)
            sentAt = now()
        }
    }

    /** How one request ended. [sent] is false when it failed before its whole body had left the phone; [said] is an error answer. */
    private class Outcome(val status: Int? = null, val text: String? = null, val error: IOException? = null, val sent: Boolean = true,
                          private val failure: ProviderFailure? = null, private val said: String = "") {
        val retryable: Boolean get() = text == null && failure == null && (error != null || status in RETRYABLE_STATUS)
        val label: String get() = when { text != null -> "ok"; status != null -> "http_$status"; else -> error?.javaClass?.simpleName ?: "failed" }
        fun failure(): ProviderFailure = failure ?: when {
            status in RETRYABLE_STATUS -> ProviderFailure("Gemini is overloaded right now. Try again in a moment.", status)
            status != null -> ProviderFailure(DirectVoiceTransport.providerError("Gemini", status, said), status)
            !sent && (NoConnection.isWhy(error) || error is SocketTimeoutException) -> ProviderFailure(NoConnection.GAVE_UP)
            else -> ProviderFailure("Provider connection failed. Check your internet connection and try again.")
        }
    }

    companion object {
        const val MODEL = "gemini-transcribe-1"
        private const val BUSY = "Gemini is busy. Retrying."
        const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent"
        /** Waits before the second, third, fourth and fifth request for one recording. */
        val RETRY_DELAYS_MS = longArrayOf(200, 500, 1_000, 1_800)
        private val RETRYABLE_STATUS = setOf(500, 502, 503, 504)
        /**
         * How long the model may take once a request body is sent. Measured: 0.5 to 1.5 s for recordings of up to
         * 36 s, so twelve seconds without an answer is a dead request.
         */
        private const val ANSWER_WAIT_MS = 12_000L
        /** Time for the model and the repeats of a short recording. */
        private const val BASE_BUDGET_MS = 25_000L
        /** A repeat with less time than this left cannot succeed. */
        private const val MIN_ATTEMPT_MS = 2_500L
        private const val POLL_MS = 50L
        /** Requests for one recording that may be open at the same time. */
        private const val MAX_OPEN = 3
        /**
         * How long a completely sent request may stay silent before the recording goes out again beside it. Measured
         * answers: 0.5 to 2.5 s for recordings of up to 36 s, and 2.6 s for 198 s.
         */
        internal fun slowAfterMs(pcmBytes: Long): Long = 3_000L + pcmBytes / 32L * 20L / 1_000L
        /** The slowest link a long recording is still sent again on: 25 kB a second (200 kbit/s). */
        private const val SLOW_LINK_BYTES_PER_SECOND = 25_000L
        private const val MAX_UPLOAD_ALLOWANCE_MS = 30_000L

        /** Time to send a recording of [pcmBytes] on the slowest supported link. FLAC in base64 is about 0.75 of the PCM size. */
        private fun uploadAllowanceMs(pcmBytes: Long): Long = minOf(MAX_UPLOAD_ALLOWANCE_MS, pcmBytes * 3 / 4 * 1_000 / SLOW_LINK_BYTES_PER_SECOND)

        /**
         * The longest [finish] takes for a recording of [pcmBytes] before it returns or throws. Callers set their own
         * timeout a little above this, so the user sees the provider's error and not a generic one.
         */
        fun budgetMs(pcmBytes: Long): Long = BASE_BUDGET_MS + uploadAllowanceMs(pcmBytes)
        /** A recording produces a FLAC block about four times a second; this long without one means the capture died. */
        private const val STALL_MS = 20_000L
        /** A multiple of three, so base64 slices join without padding. */
        private const val SLICE_BYTES = 48 * 1024
        private const val HEAD = "{\"contents\":[{\"role\":\"user\",\"parts\":[{\"inlineData\":{\"mimeType\":\"audio/flac\",\"data\":\""
        private val JSON = "application/json".toMediaType()
        private val EMPTY = ByteArray(0)
        private val END = ByteArray(0)
        private val ABORT = ByteArray(0)

        /** True when 16-bit PCM holds a sample at or above the digital-silence threshold. */
        private fun loud(pcm: ByteArray, count: Int): Boolean {
            val limit = app.odicto.mobile.recording.CaptureTail.SILENCE_PEAK
            var i = 0
            while (i + 1 < count) {
                val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)
                if (sample >= limit || sample <= -limit) return true
                i += 2
            }
            return false
        }

        /**
         * Scripts that write words without spaces (Thai, Lao, Myanmar, Khmer, Japanese kana, Chinese): a part boundary
         * inside them is not a word boundary. By code range, because `Character.UnicodeScript` needs Android 7 and
         * the app runs on Android 6.
         */
        private fun unspaced(c: Char): Boolean {
            val code = c.code
            return code in 0x0E00..0x0EFF || code in 0x1000..0x109F || code in 0x1780..0x17FF || code in 0x3040..0x30FF ||
                code in 0x3400..0x4DBF || code in 0x4E00..0x9FFF || code in 0xF900..0xFAFF || code in 0xFF66..0xFF9F
        }
        private fun startsWord(c: Char) = Character.isLetterOrDigit(c) && !unspaced(c)
        /** A Devanagari word can end in a vowel sign, which is a mark and not a letter. */
        private fun endsWord(c: Char) = (Character.isLetterOrDigit(c) || Character.getType(c).toByte() == Character.NON_SPACING_MARK ||
            Character.getType(c).toByte() == Character.COMBINING_SPACING_MARK) && !unspaced(c)
        /** Marks that close what is before them, so a word after them stands apart. Quotes are left out: they open too. */
        private const val CLOSERS = ",.!?;:)]}%\u0964\u0965\u2026"

        /** One space belongs between [before] and a part that starts with [next]. */
        private fun parted(before: CharSequence, next: Char): Boolean {
            if (!startsWord(next)) return false
            val last = before.last()
            if (endsWord(last)) return true
            if (last !in CLOSERS) return false
            // "3." and "5", "1," and "000": one number that the reply split at its point.
            val digitBefore = before.length >= 2 && Character.isDigit(before[before.length - 2])
            return !(digitBefore && Character.isDigit(next) && last in ".,:")
        }

        /**
         * The transcript in a `generateContent` reply. A code-switched reply can span several parts with no space
         * between them, so one space joins two parts where a word or a closing mark ends one and a word starts the
         * next. Other punctuation, white space and scripts that write no spaces (Chinese, Japanese, Thai) are joined
         * as they are.
         */
        internal fun transcriptOf(response: JSONObject): String {
            val candidate = response.optJSONArray("candidates")?.optJSONObject(0)
            // A transcript that stops at the token limit is missing its end: inserting it would drop words silently.
            if (candidate?.optString("finishReason") == "MAX_TOKENS")
                throw ProviderFailure("Gemini cut the transcript short. Try a shorter recording.")
            // Words that come with one of these reasons are a part of the transcript at best.
            if (candidate?.optString("finishReason").orEmpty() in DirectVoiceTransport.STOPPED_BY_PROVIDER ||
                candidate == null && response.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty().isNotEmpty())
                throw ProviderFailure("Gemini did not transcribe this recording. Try again.")
            val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
            val text = StringBuilder()
            for (i in 0 until (parts?.length() ?: 0)) {
                val part = parts?.optJSONObject(i)?.takeUnless { it.optBoolean("thought") }?.optString("text").orEmpty()
                if (part.isEmpty()) continue
                if (text.isNotEmpty() && parted(text, part.first())) text.append(' ')
                text.append(part)
            }
            return text.toString().trim()
        }
    }
}
