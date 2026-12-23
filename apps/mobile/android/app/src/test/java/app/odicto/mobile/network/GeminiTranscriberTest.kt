package app.odicto.mobile.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/** `gemini-transcribe-1` for Raw and AI speech: streamed upload, whole-body repeats, no text in logs. */
class GeminiTranscriberTest {
    private val key = "AIzaSy-secret-key-123"

    private class Rig(
        val api: FakeApi,
        languages: List<String> = emptyList(),
        vocabulary: List<String> = emptyList(),
        pauseBody: (Long, GeminiTranscriber?) -> Unit = { _, _ -> },
        key: String,
        slowAfter: Long? = null,
    ) {
        val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pauses: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val notices: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val retries get() = notices.size
        lateinit var transcriber: GeminiTranscriber
        init {
            transcriber = GeminiTranscriber(key, languages, vocabulary, api.client, api.client, log = { logs.add(it) },
                notice = { notices.add(it) }, pause = { pauses.add(it); pauseBody(it, transcriber) }, slowAfter = slowAfter,
                // A pause takes no time in a test, but the clock of the transcriber still moves by it.
                now = { System.nanoTime() + synchronized(pauses) { pauses.sum() } * 1_000_000 })
        }
    }

    private fun rig(vararg replies: Reply, languages: List<String> = emptyList(), vocabulary: List<String> = emptyList(),
                    pauseBody: (Long, GeminiTranscriber?) -> Unit = { _, _ -> }, slowAfter: Long? = null) =
        Rig(FakeApi(*replies), languages, vocabulary, pauseBody, key, slowAfter)

    private fun fails(block: () -> Unit): ProviderFailure =
        try { block(); throw AssertionError("expected a ProviderFailure") } catch (e: ProviderFailure) { e }

    // ---- the streamed request ----

    @Test fun startOpensOneStreamingPostToGeminiTranscribeWithTheKeyHeader() {
        val r = rig(speech("hello"))
        try {
            r.transcriber.start(); r.transcriber.start()
            r.transcriber.append(noisePcm(3200), 3200)
            assertTrue("the request opens while the recording is still running", r.api.awaitCount(1))
            assertEquals(GeminiTranscriber.MODEL, "gemini-transcribe-1")
            assertEquals("hello", r.transcriber.finish())
            assertEquals("one request, however often start() is called", 1, r.api.count)
            val request = r.api.seen[0].request
            assertEquals("POST", request.method)
            assertEquals("generativelanguage.googleapis.com", request.url.host)
            assertEquals("/v1beta/models/gemini-transcribe-1:generateContent", request.url.encodedPath)
            assertEquals(key, request.header("x-goog-api-key"))
            assertNull("the key goes in a header, never the URL", request.url.queryParameter("key"))
            assertEquals(-1L, r.api.seen[0].declaredLength)
        } finally { r.transcriber.cancel() }
    }

    @Test fun streamedBodyIsValidJsonAndBase64DecodesToTheWholeFlacStream() {
        val residues = mutableSetOf<Int>()
        for (appends in intArrayOf(1, 2, 3, 5, 8, 13, 21, 34)) {
            val pcm = noisePcm(1280 * appends, seed = appends.toLong())
            val reference = flacOf(pcm)
            residues += reference.size % 3
            val r = rig(speech("ok"))
            try {
                r.transcriber.start()
                for (i in 0 until appends) assertTrue(r.transcriber.append(pcm.copyOfRange(i * 1280, (i + 1) * 1280), 1280))
                assertEquals("ok", r.transcriber.finish())
                val streamed = r.api.seen[0].flac()
                assertEquals("fLaC", String(streamed, 0, 4, Charsets.US_ASCII))
                assertEquals("$appends appends: same length as the complete file", reference.size, streamed.size)
                assertArrayEquals("$appends appends: same frames after the 42-byte header",
                    reference.copyOfRange(42, reference.size), streamed.copyOfRange(42, streamed.size))
                assertEquals("the stream starts with the unknown-length header", Triple(0, 0, 0L), streamInfo(streamed))
            } finally { r.transcriber.cancel() }
        }
        assertTrue("the base64 carry needs lengths that are not a multiple of 3: $residues", residues.containsAll(setOf(1, 2)))
    }

    @Test fun anOddByteChunkingGivesTheSameStream() {
        val pcm = noisePcm(40_001)
        val reference = flacOf(pcm, 40_000)
        val r = rig(speech("odd"))
        try {
            r.transcriber.start()
            var at = 0
            while (at < pcm.size) { val n = minOf(777, pcm.size - at); assertTrue(r.transcriber.append(pcm.copyOfRange(at, at + n), n)); at += n }
            assertEquals("odd", r.transcriber.finish())
            val streamed = r.api.seen[0].flac()
            assertEquals(reference.size, streamed.size)
            assertArrayEquals(reference.copyOfRange(42, reference.size), streamed.copyOfRange(42, streamed.size))
        } finally { r.transcriber.cancel() }
    }

    @Test fun theBodyCarriesSmartModeAndAddsLanguagesAndVocabularyOnlyWhenTheyExist() {
        val plain = rig(speech("a"))
        plain.transcriber.start(); plain.transcriber.append(noisePcm(3200), 3200); plain.transcriber.finish()
        val bare = plain.api.seen[0].transcription()
        assertEquals("SMART", bare.getString("mode"))
        assertFalse(bare.has("languageCodes")); assertFalse(bare.has("customVocabulary"))
        assertEquals("user", plain.api.seen[0].json.getJSONArray("contents").getJSONObject(0).getString("role"))
        assertEquals("audio/flac", plain.api.seen[0].json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            .getJSONObject(0).getJSONObject("inlineData").getString("mimeType"))

        val full = rig(speech("b"), languages = listOf("hi-IN", "en-IN"), vocabulary = listOf("Odicto", "नमस्ते"))
        full.transcriber.start(); full.transcriber.append(noisePcm(3200), 3200); full.transcriber.finish()
        val config = full.api.seen[0].transcription()
        assertEquals(listOf("hi-IN", "en-IN"), (0 until config.getJSONArray("languageCodes").length()).map { config.getJSONArray("languageCodes").getString(it) })
        assertEquals(listOf("Odicto", "नमस्ते"), (0 until config.getJSONArray("customVocabulary").length()).map { config.getJSONArray("customVocabulary").getString(it) })
    }

    // ---- limits, empty input ----

    @Test fun appendRefusesAfterCancelAndPastTheRecordingLimit() {
        val r = rig(speech("x"))
        val limit = DirectVoiceTransport.MAX_PCM_BYTES
        assertFalse("one call past the limit", r.transcriber.append(ByteArray(limit + 2), limit + 2))
        assertTrue("exactly the limit is allowed", r.transcriber.append(ByteArray(limit), limit))
        assertFalse("anything more is refused", r.transcriber.append(ByteArray(2), 2))
        assertEquals(limit / 2L, r.transcriber.sampleCount)
        r.transcriber.cancel()
        assertFalse(r.transcriber.append(ByteArray(2), 2))
        assertEquals("cancel drops the recording", 0L, r.transcriber.sampleCount)

        val cancelled = rig(speech("x"))
        cancelled.transcriber.cancel()
        assertFalse(cancelled.transcriber.append(ByteArray(3200), 3200))
    }

    @Test fun finishWithNoAudioReturnsBlankWithoutARequest() {
        val r = rig(speech("never"))
        assertEquals("", r.transcriber.finish())
        assertEquals(0, r.api.count)
    }

    @Test fun startWithNoAudioOpensNoRequestAndFinishIsBlank() {
        val r = rig(speech("never"))
        r.transcriber.start()
        assertEquals("", r.transcriber.finish())
        assertFalse("nothing is accepted after finish", r.transcriber.append(noisePcm(3200), 3200))
        assertEquals("", r.transcriber.finish())
        assertEquals("no audio, no request", 0, r.api.count)
        assertTrue("no repeat for a recording with no audio", r.pauses.isEmpty())
    }

    @Test fun aSecondFinishReturnsTheSameTranscriptAndNothingIsAcceptedAfterTheFirst() {
        val r = rig(speech("hello"), speech("again"))
        r.transcriber.start()
        r.transcriber.append(noisePcm(3200), 3200)
        assertTrue(r.api.awaitCount(1))
        assertEquals("hello", r.transcriber.finish())
        assertEquals("the total stays readable", 1600L, r.transcriber.sampleCount)
        assertFalse(r.transcriber.append(noisePcm(3200), 3200))
        assertEquals("hello", r.transcriber.finish())
        assertEquals(1, r.api.count)
    }

    @Test fun theBudgetIsLongerForALongRecordingAndHasALimit() {
        assertEquals(25_000L, GeminiTranscriber.budgetMs(0))
        // Eight seconds of speech: about eight more seconds to send it again at 200 kbit/s.
        assertEquals(25_000L + 7_680L, GeminiTranscriber.budgetMs(256_000))
        assertEquals(55_000L, GeminiTranscriber.budgetMs(DirectVoiceTransport.MAX_PCM_BYTES.toLong()))
    }

    @Test fun cancelBeforeStartMakesNoRequestAndFinishThrows() {
        val r = rig(speech("never"))
        r.transcriber.cancel(); r.transcriber.start()
        assertEquals(0, r.api.count)
        fails { r.transcriber.finish() }
    }

    // ---- the transcript ----

    @Test fun partsAreJoinedWithOneSpaceUnlessWhiteSpaceIsThereAndThoughtsAreSkipped() {
        fun text(vararg parts: String) = GeminiTranscriber.transcriptOf(JSONObject(candidates(*parts)))
        assertEquals("Hello world", text("Hello", "world"))
        assertEquals("Hello world", text("Hello ", "world"))
        assertEquals("Hello world", text("Hello", " world"))
        assertEquals("a b c", text("a", "b", "c"))
        assertEquals("trimmed", text("  trimmed \n"))
        assertEquals("", text(""))
        assertEquals("", text("   "))
        val thought = JSONObject("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"private reasoning\",\"thought\":true},{\"text\":\"Spoken words\"}]}}]}")
        assertEquals("Spoken words", GeminiTranscriber.transcriptOf(thought))
        assertEquals("no candidate, no block", "", GeminiTranscriber.transcriptOf(JSONObject("{}")))
        assertEquals("a candidate with no parts", "", GeminiTranscriber.transcriptOf(JSONObject("{\"candidates\":[{\"finishReason\":\"STOP\"}]}")))
    }

    @Test fun partBoundariesInsideUnspacedScriptsAndBeforePunctuationGetNoSpace() {
        fun text(vararg parts: String) = GeminiTranscriber.transcriptOf(JSONObject(candidates(*parts)))
        assertEquals("\u5317\u4eac\u5927\u5b66", text("\u5317\u4eac", "\u5927\u5b66"))
        assertEquals("Hello, world", text("Hello", ", world"))
        assertEquals("a Devanagari word that ends in a vowel sign still gets its space", "\u0915\u0940 meeting", text("\u0915\u0940", "meeting"))
        assertEquals("meeting \u0915\u093e", text("meeting", "\u0915\u093e"))
    }

    @Test fun aPartThatEndsInClosingPunctuationIsSeparatedFromTheNextWord() {
        // Found by review on 11 Dec 2026: "Hello," + "world" came out as "Hello,world".
        fun text(vararg parts: String) = GeminiTranscriber.transcriptOf(JSONObject(candidates(*parts)))
        assertEquals("Hello, world", text("Hello,", "world"))
        assertEquals("Done. Next one", text("Done.", "Next one"))
        assertEquals("Really? Yes! Fine", text("Really?", "Yes!", "Fine"))
        assertEquals("\u0920\u0940\u0915 \u0939\u0948\u0964 meeting", text("\u0920\u0940\u0915 \u0939\u0948\u0964", "meeting"))
        assertEquals("a number split at its point stays one number", "3.5 and 1,000", text("3.", "5 and 1,", "000"))
        assertEquals("an opening bracket keeps its word", "see (this)", text("see (", "this)"))
        assertEquals("\u4f60\u597d\uff0c\u4e16\u754c", text("\u4f60\u597d\uff0c", "\u4e16\u754c"))
    }

    @Test fun aTranscriptCutAtTheTokenLimitIsAFailureAndIsNotRepeated() {
        val cut = "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\",\"content\":{\"parts\":[{\"text\":\"half a sent\"}]}}]}"
        val r = rig(Reply.Http(200, cut), speech("never"))
        try {
            r.transcriber.start()
            r.transcriber.append(noisePcm(3200), 3200)
            val error = fails { r.transcriber.finish() }
            assertTrue(error.message, error.message!!.contains("cut the transcript short"))
            assertEquals(1, r.api.count)
        } finally { r.transcriber.cancel() }
    }

    @Test fun aRecordingOfDigitalSilenceSendsNothingWhileRecordingOrAfter() {
        val quiet = ByteArray(32_000)
        for (i in quiet.indices step 2) quiet[i] = (i % 59).toByte()
        val streamed = rig(speech("never"))
        try {
            streamed.transcriber.start()
            for (i in 0 until 10) assertTrue(streamed.transcriber.append(quiet.copyOfRange(i * 3200, (i + 1) * 3200), 3200))
            assertEquals("", streamed.transcriber.finish())
            assertEquals(16_000L, streamed.transcriber.sampleCount)
            assertEquals("no request was opened", 0, streamed.api.count)
        } finally { streamed.transcriber.cancel() }
        val whole = rig(speech("never"))
        assertEquals("", whole.transcriber.transcribe(quiet, quiet.size))
        assertEquals(0, whole.api.count)
    }

    @Test fun theRequestOpensWithTheFirstSoundAndCarriesTheQuietAudioBeforeIt() {
        val quiet = ByteArray(6_400)
        val pcm = quiet + noisePcm(6_400)
        val r = rig(speech("ok"))
        try {
            r.transcriber.start()
            r.transcriber.append(quiet, quiet.size)
            assertEquals("nothing goes out for silence", 0, r.api.count)
            r.transcriber.append(pcm, quiet.size)
            assertEquals(0, r.api.count)
            val loud = pcm.copyOfRange(6_400, 12_800)
            r.transcriber.append(loud, loud.size)
            assertTrue(r.api.awaitCount(1))
            assertEquals("ok", r.transcriber.finish())
            val reference = flacOf(quiet + quiet + loud)
            val streamed = r.api.seen[0].flac()
            assertEquals("the stream holds the whole recording", reference.size, streamed.size)
            assertArrayEquals("the same frames after the header", reference.copyOfRange(42, reference.size), streamed.copyOfRange(42, streamed.size))
        } finally { r.transcriber.cancel() }
    }

    @Test fun aBlockReasonWithNoCandidateIsAProviderFailureAndIsNeverRepeated() {
        val r = rig(Reply.Http(200, "{\"promptFeedback\":{\"blockReason\":\"OTHER\"}}"))
        r.transcriber.append(noisePcm(3200), 3200)
        val failure = fails { r.transcriber.finish() }
        assertNotNull(failure.message)
        assertEquals(1, r.api.count)
        assertEquals(0, r.retries)
        assertTrue(r.pauses.isEmpty())
        // The same feedback next to a real candidate is not a failure.
        assertEquals("fine", GeminiTranscriber.transcriptOf(JSONObject(
            "{\"promptFeedback\":{\"blockReason\":\"OTHER\"},\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"fine\"}]}}]}")))
    }

    @Test fun aBlankTranscriptComesBackBlank() {
        val r = rig(Reply.Http(200, "{\"candidates\":[{\"content\":{\"parts\":[]}}]}"))
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("", r.transcriber.finish())
        assertEquals(1, r.api.count)
    }

    // ---- repeats ----

    @Test fun serverErrorsRepeatTheWholeRecordingAsKnownLengthRequestsUpToFourTimes() {
        assertArrayEquals(longArrayOf(200, 500, 1000, 1800), GeminiTranscriber.RETRY_DELAYS_MS)
        for (code in intArrayOf(500, 502, 503, 504)) {
            val pcm = noisePcm(1280 * 9, seed = code.toLong())
            val reference = flacOf(pcm)
            val r = rig(Reply.Http(code, "{\"error\":{\"message\":\"overloaded\"}}"))
            r.transcriber.start()
            for (i in 0 until 9) r.transcriber.append(pcm.copyOfRange(i * 1280, (i + 1) * 1280), 1280)
            val failure = fails { r.transcriber.finish() }
            assertEquals("HTTP $code: the first request and four repeats", 5, r.api.count)
            assertEquals("HTTP $code", listOf(200L, 500L, 1000L, 1800L), r.pauses.toList())
            assertEquals("HTTP $code: onRetry once before each repeat", 4, r.retries)
            assertEquals(code, failure.status)
            assertTrue("HTTP $code: ${failure.message}", failure.message!!.contains("overloaded", ignoreCase = true))
            assertEquals(-1L, r.api.seen[0].declaredLength)
            for (i in 1..4) {
                val repeat = r.api.seen[i]
                assertTrue("HTTP $code repeat $i has a known length", repeat.declaredLength > 0)
                assertEquals("the declared length is the real length", repeat.declaredLength, repeat.writtenBytes)
                assertArrayEquals("HTTP $code repeat $i sends the whole file with the true header", reference, repeat.flac())
                assertEquals(key, repeat.header)
            }
        }
    }

    @Test fun networkErrorsRepeatTooAndEndWithAConnectionMessage() {
        val r = rig(Reply.Fail(IOException("unreachable")))
        r.transcriber.start(); r.transcriber.append(noisePcm(6400), 6400)
        val failure = fails { r.transcriber.finish() }
        assertEquals(5, r.api.count)
        assertEquals(listOf(200L, 500L, 1000L, 1800L), r.pauses.toList())
        assertEquals(4, r.retries)
        assertNull(failure.status)
        assertTrue(failure.message, failure.message!!.contains("connection failed", ignoreCase = true))
        assertFalse("the log and the message never carry the exception text", failure.message!!.contains("unreachable"))
    }

    @Test fun aRepeatThatSucceedsReturnsItsTranscriptAfterOneNotice() {
        val pcm = noisePcm(1280 * 7)
        val r = rig(Reply.Http(503), speech("second try"))
        r.transcriber.start()
        for (i in 0 until 7) r.transcriber.append(pcm.copyOfRange(i * 1280, (i + 1) * 1280), 1280)
        assertEquals("second try", r.transcriber.finish())
        assertEquals(2, r.api.count)
        assertEquals(1, r.retries)
        assertEquals(listOf(200L), r.pauses.toList())
        assertTrue(r.api.seen[1].declaredLength > 0)
        assertArrayEquals(flacOf(pcm), r.api.seen[1].flac())
    }

    @Test fun aNetworkErrorThenSuccessAlsoRepeatsOnce() {
        val r = rig(Reply.Fail(), speech("back online"))
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("back online", r.transcriber.finish())
        assertEquals(2, r.api.count)
    }

    // ---- no connection ----

    @Test fun withoutAConnectionItKeepsTryingAndTheWordsArriveWhenItIsBack() {
        val r = rig(*Array<Reply>(8) { Reply.Offline }, speech("out of the lift"))
        r.transcriber.start(); r.transcriber.append(noisePcm(6400), 6400)
        assertEquals("out of the lift", r.transcriber.finish())
        assertEquals(9, r.api.count)
        assertEquals("No connection. Trying again…", r.notices.last())
    }

    @Test fun withoutAnyConnectionItGivesUpInsideItsBudgetAndSaysWhy() {
        val r = rig(Reply.Offline)
        r.transcriber.start(); r.transcriber.append(noisePcm(6400), 6400)
        assertEquals("No internet connection. Connect and dictate again.", fails { r.transcriber.finish() }.message)
        assertTrue("long enough for a lift: ${r.pauses.sum()} ms", r.pauses.sum() >= 18_000)
        assertTrue("inside the 25 s that the service allows: ${r.pauses.sum()} ms", r.pauses.sum() <= 25_000)
    }

    @Test fun onlyRequestsThatWereSentCountTowardTheFive() {
        val r = rig(Reply.Offline, Reply.Offline, Reply.Http(503))
        r.transcriber.start(); r.transcriber.append(noisePcm(6400), 6400)
        assertTrue(fails { r.transcriber.finish() }.message!!.contains("overloaded"))
        assertEquals("two that never left the phone, and five that Gemini refused", 7, r.api.count)
    }

    @Test fun aMissingConnectionIsSaidWhileTheUserStillSpeaks() {
        val r = rig(Reply.Offline, speech("Back"))
        r.transcriber.start(); r.transcriber.append(noisePcm(6400), 6400)
        val deadline = System.currentTimeMillis() + 5_000
        while (r.notices.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(2)
        assertEquals(listOf("No connection yet. Trying again when you finish."), r.notices.toList())
        assertEquals("Back", r.transcriber.finish())
    }

    @Test fun requestAndKeyErrorsAreNeverRepeated() {
        for (code in intArrayOf(400, 401, 403, 404, 429)) {
            val r = rig(Reply.Http(code, "{\"error\":{\"message\":\"nope\"}}"))
            r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
            val failure = fails { r.transcriber.finish() }
            assertEquals("HTTP $code: exactly one request", 1, r.api.count)
            assertEquals(DirectVoiceTransport.providerError("Gemini", code), failure.message)
            assertEquals(code, failure.status)
            assertEquals(0, r.retries)
            assertTrue(r.pauses.isEmpty())
        }
    }

    @Test fun anInvalidJsonAnswerIsNotRepeated() {
        for (body in listOf("<html>bad gateway</html>", "not json", "[]")) {
            val r = rig(Reply.Http(200, body))
            r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
            val failure = fails { r.transcriber.finish() }
            assertEquals(body, 1, r.api.count)
            assertEquals("Invalid Gemini response. Try again.", failure.message)
            assertEquals(0, r.retries)
        }
    }

    // ---- transcribe(): a recording that is already complete ----

    @Test fun transcribeSendsOneWholeBodyRequestWithAKnownLength() {
        val pcm = noisePcm(1280 * 5 + 640)
        val r = rig(speech("whole"), languages = listOf("fr-FR"))
        assertEquals("whole", r.transcriber.transcribe(pcm, pcm.size))
        assertEquals(1, r.api.count)
        val sent = r.api.seen[0]
        assertTrue(sent.declaredLength > 0)
        assertEquals(sent.declaredLength, sent.writtenBytes)
        assertArrayEquals("the true header and every frame", flacOf(pcm), sent.flac())
        assertEquals("fr-FR", sent.transcription().getJSONArray("languageCodes").getString(0))
        assertEquals(key, sent.header)
    }

    @Test fun transcribeUsesOnlyTheCountedBytesAndRepeatsLikeTheStreamedPath() {
        val pcm = noisePcm(12_000)
        val r = rig(Reply.Http(503), Reply.Http(502), speech("third time"))
        assertEquals("third time", r.transcriber.transcribe(pcm, 9_000))
        assertEquals(3, r.api.count)
        assertEquals(listOf(200L, 500L), r.pauses.toList())
        assertEquals(2, r.retries)
        for (i in 0..2) assertArrayEquals("request $i", flacOf(pcm, 9_000), r.api.seen[i].flac())

        val failing = rig(Reply.Http(503))
        val failure = fails { failing.transcriber.transcribe(pcm, pcm.size) }
        assertEquals(5, failing.api.count)
        assertTrue(failure.message!!.contains("overloaded", ignoreCase = true))

        val rejected = rig(Reply.Http(401))
        assertEquals(DirectVoiceTransport.providerError("Gemini", 401), fails { rejected.transcriber.transcribe(pcm, pcm.size) }.message)
        assertEquals(1, rejected.api.count)
    }

    @Test fun declaredLengthMatchesTheBytesOnTheWireForNonAsciiVocabulary() {
        val pcm = noisePcm(1280 * 3 + 2)
        val r = rig(speech("ok"), vocabulary = listOf("नमस्ते", "Gargeya", "naïve café"))
        r.transcriber.transcribe(pcm, pcm.size)
        val sent = r.api.seen[0]
        assertEquals(sent.declaredLength, sent.writtenBytes)
        assertEquals("नमस्ते", sent.transcription().getJSONArray("customVocabulary").getString(0))
    }

    // ---- a request the provider holds without an answer ----

    @Test fun aSilentRequestIsJoinedByASecondOneAndItsTranscriptEndsTheWait() {
        val r = rig(Reply.Hang, speech("from the second request"), slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        val began = System.nanoTime()
        assertEquals("from the second request", r.transcriber.finish())
        assertTrue("the wait ended with the second answer, not with the first request's limit", (System.nanoTime() - began) / 1_000_000 < 3_000)
        assertEquals(2, r.api.count)
        assertEquals("the whole recording, with a known length", r.api.seen[1].writtenBytes, r.api.seen[1].declaredLength)
        assertEquals("the control says the provider is slow", 1, r.retries)
        assertEquals("no pause: the second request starts beside the first", emptyList<Long>(), r.pauses.toList())
    }

    @Test fun theFirstRequestStillWinsWhenItAnswersBeforeTheSecond() {
        val api = FakeApi { index, _ -> if (index == 0) { Thread.sleep(400); speech("from the first request") } else Reply.Hang }
        val r = Rig(api, key = key, slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("from the first request", r.transcriber.finish())
        assertTrue("a second request was opened beside it", r.api.count >= 2)
    }

    @Test fun anAnswerInNormalTimeNeverOpensASecondRequest() {
        val api = FakeApi { _, _ -> Thread.sleep(300); speech("on time") }
        val r = Rig(api, key = key, slowAfter = 2_000)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("on time", r.transcriber.finish())
        assertEquals(1, r.api.count)
        assertEquals(0, r.retries)
    }

    @Test fun atMostThreeRequestsAreOpenForOneRecording() {
        val r = rig(Reply.Hang, slowAfter = 50)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        val worker = Thread { runCatching { r.transcriber.finish() } }.apply { start() }
        assertTrue(r.api.awaitCount(3))
        Thread.sleep(500)
        assertEquals("a fourth request waits for one of the three to end", 3, r.api.count)
        r.transcriber.cancel()
        worker.join(5_000)
        assertFalse(worker.isAlive)
    }

    @Test fun aFailedSecondRequestLeavesTheFirstToAnswer() {
        val api = FakeApi { index, _ -> if (index == 0) { Thread.sleep(600); speech("the first one, late") } else Reply.Http(503) }
        val r = Rig(api, key = key, slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("the first one, late", r.transcriber.finish())
        assertEquals("no pause and no repeat while a request is still open", emptyList<Long>(), r.pauses.toList())
    }

    @Test fun aRefusedSecondRequestDoesNotEndARecordingWhoseFirstRequestIsStillOpen() {
        // Found by review on 11 Dec 2026: a 429 for the parallel request cancelled the first one, which was about to answer.
        val api = FakeApi { index, _ -> if (index == 0) { Thread.sleep(600); speech("the first one, late") } else Reply.Http(429) }
        val r = Rig(api, key = key, slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("the first one, late", r.transcriber.finish())
    }

    @Test fun aRefusalIsStillTheErrorWhenTheOtherRequestFailsTooAndNothingMoreIsSent() {
        val api = FakeApi { index, _ -> if (index == 0) { Thread.sleep(600); Reply.Http(503) } else Reply.Http(429) }
        val r = Rig(api, key = key, slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        fails { r.transcriber.finish() }
        assertEquals("a refusal ends the repeats", 2, r.api.seen.size)
        assertEquals(emptyList<Long>(), r.pauses.toList())
    }

    @Test fun aBlankSecondRequestDoesNotEndARecordingWhoseFirstRequestIsStillOpen() {
        // Found by review on 11 Dec 2026, the same class as the refusal above: only words end a recording while a request is open.
        val blank = Reply.Http(200, "{\"candidates\":[{\"content\":{\"parts\":[]}}]}")
        val api = FakeApi { index, _ -> if (index == 0) { Thread.sleep(600); speech("the first one, late") } else blank }
        val r = Rig(api, key = key, slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("the first one, late", r.transcriber.finish())
    }

    @Test fun aBlankAnswerStandsWhenNoRequestGivesWords() {
        val blank = Reply.Http(200, "{\"candidates\":[{\"content\":{\"parts\":[]}}]}")
        val api = FakeApi { index, _ -> if (index == 0) { Thread.sleep(600); Reply.Http(503) } else blank }
        val r = Rig(api, key = key, slowAfter = 100)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        assertEquals("", r.transcriber.finish())
        assertEquals("a blank answer is an answer: nothing is sent again", 2, r.api.seen.size)
        assertEquals(emptyList<Long>(), r.pauses.toList())
    }

    @Test fun aCandidateThatTheProviderStoppedIsAFailureAndNeverATranscript() {
        for (reason in listOf("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "LANGUAGE", "OTHER")) {
            fails { GeminiTranscriber.transcriptOf(JSONObject("{\"candidates\":[{\"finishReason\":\"$reason\",\"content\":{\"parts\":[{\"text\":\"half a\"}]}}]}")) }
            fails { GeminiTranscriber.transcriptOf(JSONObject("{\"candidates\":[{\"finishReason\":\"$reason\"}]}")) }
        }
        assertEquals("done", GeminiTranscriber.transcriptOf(JSONObject("{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"done\"}]}}]}")))
    }

    @Test fun theWaitBeforeASecondRequestGrowsWithTheRecording() {
        assertEquals(3_000L, GeminiTranscriber.slowAfterMs(0))
        assertEquals(3_160L, GeminiTranscriber.slowAfterMs(8L * 32_000))
        assertEquals(6_960L, GeminiTranscriber.slowAfterMs(198L * 32_000))
    }

    // ---- cancel ----

    @Test fun cancelEndsABlockedStreamedRequestAndFinishThrows() {
        val r = rig(Reply.Hang)
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        val thrown = AtomicReference<Throwable>()
        val worker = Thread { try { r.transcriber.finish() } catch (e: Throwable) { thrown.set(e) } }.apply { start() }
        assertTrue("the request is in flight and waiting", r.api.hung.await(5, java.util.concurrent.TimeUnit.SECONDS))
        r.transcriber.cancel()
        worker.join(5_000)
        assertFalse("finish() returned after the cancel", worker.isAlive)
        assertTrue("finish() throws ProviderFailure, got ${thrown.get()}", thrown.get() is ProviderFailure)
        assertFalse(r.transcriber.append(ByteArray(2), 2))
        r.transcriber.cancel()
        assertEquals("no repeat after a cancel", 1, r.api.count)
    }

    @Test fun cancelBeforeTheFirstRequestEndsEvenWhenNothingWasSent() {
        val r = rig(Reply.Hang)
        r.transcriber.start()
        r.transcriber.append(noisePcm(3200), 3200)
        assertTrue(r.api.awaitCount(1))
        r.transcriber.cancel()
        r.api.seen[0].awaitBody()
        assertFalse("the end of the body (the config) was never written", r.api.seen[0].body.contains("generationConfig"))
        fails { r.transcriber.finish() }
    }

    @Test fun cancelDuringThePauseBetweenRepeatsStopsFurtherRequests() {
        val r = rig(Reply.Http(503), pauseBody = { _, t -> t!!.cancel() })
        r.transcriber.start(); r.transcriber.append(noisePcm(3200), 3200)
        fails { r.transcriber.finish() }
        assertEquals("only the streamed request was made", 1, r.api.count)
        assertEquals(listOf(200L), r.pauses.toList())
    }

    // ---- privacy ----

    @Test fun logLinesNeverCarryTheKeyTheTranscriptOrAudio() {
        val pcm = noisePcm(1280 * 6)
        val secretWords = "private diagnosis words"
        for (replies in listOf(arrayOf<Reply>(speech(secretWords)), arrayOf(Reply.Http(503), speech(secretWords)), arrayOf(Reply.Http(401, "{\"error\":\"$secretWords\"}")))) {
            val r = rig(*replies, vocabulary = listOf("Zanzibar"))
            r.transcriber.start()
            for (i in 0 until 6) r.transcriber.append(pcm.copyOfRange(i * 1280, (i + 1) * 1280), 1280)
            try { r.transcriber.finish() } catch (_: ProviderFailure) {}
            val audio = java.util.Base64.getEncoder().encodeToString(flacOf(pcm).copyOfRange(60, 120))
            assertTrue("something was logged", r.logs.isNotEmpty())
            for (line in r.logs) {
                assertFalse(line, line.contains(key)); assertFalse(line, line.contains("AIza"))
                assertFalse(line, line.contains("private")); assertFalse(line, line.contains("diagnosis"))
                assertFalse(line, line.contains("Zanzibar"))
                assertFalse(line, line.contains(audio.take(24)))
                assertFalse(line, line.contains("fLaC"))
            }
        }
    }

    // ---- over a real socket ----


    @Test fun overARealSocketTheStreamIsChunkedAndTheRepeatCarriesItsExactLength() {
        val pcm = noisePcm(1280 * 11)
        val reference = flacOf(pcm)
        WireServer(listOf(503 to "{}", 200 to candidates("over the wire"))).use { server ->
            val client = okhttp3.OkHttpClient()
            val transcriber = GeminiTranscriber(key, listOf("hi-IN"), listOf("नमस्ते"), client, client, url = server.url, pause = {})
            try {
                transcriber.start()
                for (i in 0 until 11) transcriber.append(pcm.copyOfRange(i * 1280, (i + 1) * 1280), 1280)
                assertEquals("over the wire", transcriber.finish())
            } finally { transcriber.cancel() }
            assertEquals(2, server.requests.size)
            val streamed = server.requests[0]
            assertEquals("chunked", streamed.headers["transfer-encoding"])
            assertNull(streamed.headers["content-length"])
            assertEquals(key, streamed.headers["x-goog-api-key"])
            val first = java.util.Base64.getDecoder().decode(JSONObject(String(streamed.body, Charsets.UTF_8)).getJSONArray("contents")
                .getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
            assertEquals(reference.size, first.size)
            assertArrayEquals(reference.copyOfRange(42, reference.size), first.copyOfRange(42, first.size))
            val repeat = server.requests[1]
            assertNull(repeat.headers["transfer-encoding"])
            assertEquals("the declared Content-Length is the body the server read", repeat.body.size, repeat.headers["content-length"]!!.toInt())
            val second = java.util.Base64.getDecoder().decode(JSONObject(String(repeat.body, Charsets.UTF_8)).getJSONArray("contents")
                .getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
            assertArrayEquals(reference, second)
        }
    }

    @Test fun aServerThatRefusesBeforeReadingTheBodyAndHangsUpStillEndsInATranscript() {
        val pcm = noisePcm(1280 * 40)
        val reference = flacOf(pcm)
        WireServer(listOf(503 to "{}", 200 to candidates("second connection")), answerBeforeBody = setOf(0)).use { server ->
            val client = okhttp3.OkHttpClient()
            val retries = java.util.concurrent.atomic.AtomicInteger()
            val transcriber = GeminiTranscriber(key, emptyList(), emptyList(), client, client, url = server.url, notice = { retries.incrementAndGet() }, pause = {})
            try {
                transcriber.start()
                for (i in 0 until 40) { assertTrue(transcriber.append(pcm.copyOfRange(i * 1280, (i + 1) * 1280), 1280)); if (i % 8 == 0) Thread.sleep(3) }
                assertEquals("second connection", transcriber.finish())
            } finally { transcriber.cancel() }
            assertEquals(1, retries.get())
            assertEquals(2, server.requests.size)
            val repeat = server.requests[1]
            assertEquals(repeat.body.size, repeat.headers["content-length"]!!.toInt())
            val second = java.util.Base64.getDecoder().decode(JSONObject(String(repeat.body, Charsets.UTF_8)).getJSONArray("contents")
                .getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"))
            assertArrayEquals("the repeat carries the whole recording", reference, second)
        }
    }
}
