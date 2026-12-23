package app.odicto.mobile

import app.odicto.mobile.dictation.PromptMode
import app.odicto.mobile.network.*
import okhttp3.*
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit

class DirectVoiceTransportTest {
    private val hindi = "आज मौसम बहुत अच्छा है"
    private val geminiAnswer = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"revised\"}]}}]}"
    private val routerAnswer = "{\"choices\":[{\"message\":{\"content\":\"revised\"}}]}"

    /** What one dictation did: the requests the fake provider saw, the events, the log, the waits before repeats. */
    private class Run(val requests: List<Seen>, val events: List<JSONObject>, val logs: List<String>, val pauses: List<Long>) {
        fun types() = events.map { it.getString("type") }
        fun of(type: String) = events.filter { it.getString("type") == type }
    }

    /**
     * One Raw or AI dictation through the transport with a fake provider that answers [replies] in request order. The first
     * request is the streamed speech upload; an AI answer is the second.
     */
    private fun run(config: DirectVoiceConfig, vararg replies: Reply, audio: Boolean = true): Run {
        val api = FakeApi(*replies)
        val events: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
        val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pauses: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val transport = DirectVoiceTransport(config, "operation", 17, { events.add(it) }, api.client, null, { logs.add(it) }, { _ -> },
            { pauses.add(it) }, { it() }, { _, _ -> })
        transport.open()
        assertEquals("ready", events.first().getString("type"))
        if (audio) assertTrue(transport.sendAudio(noisePcm(3200), 3200))
        transport.finish()
        transport.cancel()
        return Run(api.seen.toList(), events.toList(), logs.toList(), pauses.toList())
    }

    private fun speechConfig(mode: String = "raw", provider: String = "gemini", model: String = "", language: String = "", hinglish: Boolean = false,
                             vocabulary: List<String> = emptyList(), selected: String = "", prompt: String = "", promptMode: PromptMode = PromptMode.APPEND) =
        DirectVoiceConfig(mode, provider, model, speechKey = "speech-key", answerKey = "answer-key", spokenLanguage = language, hinglishOutput = hinglish,
            vocabularyHints = vocabulary, selectedText = selected, systemPrompt = prompt, systemPromptMode = promptMode)

    private fun codes(of: Seen): List<String>? = of.transcription().optJSONArray("languageCodes")?.let { a -> (0 until a.length()).map { a.getString(it) } }

    @Test fun deniedAccessDoesNotClaimTheApiKeyIsInvalid() {
        val message = DirectVoiceTransport.providerError("Gemini", 403)
        assertTrue(message.contains("billing"))
        assertFalse(message, message.contains("does not work"))
    }

    // ---- configuration ----

    private fun rejects(config: DirectVoiceConfig, message: String) {
        val transport = DirectVoiceTransport(config, "op", 1, { fail("a rejected setting became ready") }, FakeApi(speech("x")).client)
        try { transport.open(); fail("accepted: $message") } catch (e: VoiceConfigurationException) { assertEquals(message, e.message) } finally { transport.cancel() }
    }

    @Test fun configurationErrorsAreRaisedByOpenInEveryMode() {
        rejects(DirectVoiceConfig("bogus", speechKey = "k"), "Choose Raw, AI, or Live.")
        rejects(DirectVoiceConfig("", speechKey = "k"), "Choose Raw, AI, or Live.")
        for (mode in listOf("raw", "ai", "live")) {
            rejects(DirectVoiceConfig(mode, speechKey = "k", answerKey = "k", liveKey = "k", spokenLanguage = "xx"), "Choose a supported spoken language or Automatic.")
            rejects(DirectVoiceConfig(mode, speechKey = "k", answerKey = "k", liveKey = "k", vocabularyHints = listOf("x".repeat(225))), "Keep vocabulary hints short.")
        }
        rejects(DirectVoiceConfig("raw"), "Open Odicto and add your Gemini key.")
        rejects(DirectVoiceConfig("raw", speechKey = "  "), "Open Odicto and add your Gemini key.")
        rejects(DirectVoiceConfig("raw", answerKey = "answer-only"), "Open Odicto and add your Gemini key.")
        rejects(DirectVoiceConfig("ai", answerKey = "k"), "Open Odicto and add your Gemini key.")
    }

    @Test fun aiAndLiveKeepTheirOwnChecks() {
        rejects(DirectVoiceConfig("ai", speechKey = "k"), "Open Odicto and add your Gemini key.")
        rejects(DirectVoiceConfig("ai", "openrouter", "m", speechKey = "k"), "Open Odicto and add your OpenRouter key.")
        rejects(DirectVoiceConfig("ai", "openrouter", "", speechKey = "k", answerKey = "k"), "Open Odicto and choose an OpenRouter model.")
        rejects(DirectVoiceConfig("ai", "bogus", "m", speechKey = "k", answerKey = "k"), "Choose Gemini or OpenRouter for AI.")
        rejects(DirectVoiceConfig("ai", speechKey = "k", answerKey = "k", selectedText = "a".repeat(20_001)), "Selection or system prompt is too long.")
        rejects(DirectVoiceConfig("ai", speechKey = "k", answerKey = "k", systemPrompt = "a".repeat(8_001)), "Selection or system prompt is too long.")
        rejects(DirectVoiceConfig("live"), "Open Odicto and add your Gemini key.")
        rejects(DirectVoiceConfig("live", liveProvider = "openai"), "Open Odicto and add your OpenAI key.")
        rejects(DirectVoiceConfig("live", liveProvider = "bogus", liveKey = "k"), "Choose Gemini or OpenAI for Live.")
        rejects(DirectVoiceConfig("live", liveProvider = "openai", liveKey = "k", openaiLiveModel = "whisper-x"), "Choose a supported OpenAI Live model.")
    }

    @Test fun aiRejectsOversizedContextBeforeRecording() {
        for (config in listOf(DirectVoiceConfig("ai", speechKey = "test", answerKey = "test", selectedText = "a".repeat(20_001)),
            DirectVoiceConfig("ai", speechKey = "test", answerKey = "test", systemPrompt = "a".repeat(8_001)))) {
            val transport = DirectVoiceTransport(config, "op", 1, { fail("Oversized request became ready") })
            try { transport.open(); fail("Oversized context accepted") } catch (_: VoiceConfigurationException) {} finally { transport.cancel() }
        }
    }

    // ---- Raw ----

    @Test fun rawMakesOneRequestToGeminiTranscribeWithTheSpeechKeyAndKeepsEditorIdentity() {
        val r = run(DirectVoiceConfig("raw", speechKey = "speech-key", answerKey = "other", liveKey = "other"), speech("Hello world"))
        assertEquals(1, r.requests.size)
        val request = r.requests[0].request
        assertEquals("generativelanguage.googleapis.com", request.url.host)
        assertEquals("/v1beta/models/gemini-transcribe-1:generateContent", request.url.encodedPath)
        assertEquals("speech-key", request.header("x-goog-api-key"))
        assertNull(request.header("Authorization"))
        assertTrue("nothing goes to Groq while Gemini is the speech provider", r.requests.none { it.request.url.host.contains("groq") })
        assertEquals(listOf("ready", "final", "result"), r.types())
        val result = r.of("result").single()
        assertEquals(17, result.getInt("editorSession"))
        assertEquals("operation", result.getString("operationId"))
        assertEquals("Hello world", result.getString("text"))
        assertEquals("Hello world", r.of("final").single().getString("text"))
        assertEquals("Hello world", result.getString("transcript"))
    }

    @Test fun languageCodesFollowTheSpokenLanguageAndHinglishInRawAndAi() {
        val cases: List<Triple<String, Boolean, List<String>?>> = listOf(
            Triple("", false, null),
            Triple("hi", false, listOf("hi-IN")),
            Triple("en", false, listOf("en-US")),
            Triple("ta", false, null),
            Triple("fr", false, listOf("fr-FR")),
            Triple("", true, listOf("hi-IN", "en-IN")),
            Triple("hi", true, listOf("hi-IN", "en-IN")),
            Triple("en", true, listOf("hi-IN", "en-IN")),
            Triple("fr", true, listOf("fr-FR")),
            Triple("ta", true, null),
        )
        for (mode in listOf("raw", "ai")) for ((language, hinglish, expected) in cases) {
            val replies = if (mode == "ai") arrayOf(speech("Say hi"), Reply.Http(200, geminiAnswer)) else arrayOf(speech("Hi"))
            val r = run(speechConfig(mode, language = language, hinglish = hinglish), *replies)
            assertEquals("$mode language='$language' hinglish=$hinglish", expected, codes(r.requests[0]))
            if (expected == null) assertFalse(r.requests[0].transcription().has("languageCodes"))
            assertEquals("SMART", r.requests[0].transcription().getString("mode"))
        }
    }

    @Test fun vocabularyHintsAreSentAsNormalizedCustomVocabularyToTheSpeechRequestOnly() {
        for (mode in listOf("raw", "ai")) {
            val replies = if (mode == "ai") arrayOf(speech("Say hi"), Reply.Http(200, geminiAnswer)) else arrayOf(speech("Hi"))
            val none = run(speechConfig(mode), *replies)
            assertFalse(none.requests[0].transcription().has("customVocabulary"))
            val terms = listOf("Odicto", " Gargeya ", "odicto, नमस्ते", "")
            val r = run(speechConfig(mode, vocabulary = terms), *replies)
            val sent = r.requests[0].transcription().getJSONArray("customVocabulary")
            assertEquals(listOf("Odicto", "Gargeya", "नमस्ते"), (0 until sent.length()).map { sent.getString(it) })
            if (mode == "ai") {
                val answer = r.requests[1].awaitBody().body
                assertFalse(answer.contains("Gargeya")); assertFalse(answer.contains("नमस्ते"))
            }
        }
    }

    @Test fun tidyTurnsLongDashesIntoCommasOrHyphensAndCurlyQuotesIntoStraightOnes() {
        assertEquals("First thought, second thought", DirectVoiceTransport.tidy("First thought — second thought"))
        assertEquals("First thought, second thought", DirectVoiceTransport.tidy("First thought—second thought"))
        assertEquals("Wait, what", DirectVoiceTransport.tidy("Wait – what"))
        assertEquals("Expect 10-20 minutes, maybe less", DirectVoiceTransport.tidy("Expect 10–20 minutes – maybe less"))
        assertEquals("1914-1918", DirectVoiceTransport.tidy("1914 — 1918"))
        assertEquals("\"quoted\" and 'single' it's", DirectVoiceTransport.tidy("“quoted” and ‘single’ it’s"))
        for (same in listOf("well-known 3-4 plain.", "Wait... what?", "नमस्ते दुनिया", "100% sure (really) \"ok\"")) assertEquals(same, DirectVoiceTransport.tidy(same))
    }

    @Test fun aDashThatSeparatesNothingLeavesNoComma() {
        assertEquals("word", DirectVoiceTransport.tidy("word —"))
        assertEquals("word", DirectVoiceTransport.tidy("— word"))
        assertEquals("Wait. What?", DirectVoiceTransport.tidy("Wait —. What —?"))
        assertEquals("Yes, no", DirectVoiceTransport.tidy("Yes, — no"))
        assertEquals("one, two", DirectVoiceTransport.tidy("one —— two"))
    }

    @Test fun theServiceWaitsLongerThanTheSpeechBudget() {
        val raw = DirectVoiceTransport(speechConfig(), "operation", 17, {}, FakeApi(speech("x")).client)
        assertEquals(GeminiTranscriber.budgetMs(0) + 5_000L, raw.finishLimitMs)
        val ai = DirectVoiceTransport(speechConfig(mode = "ai"), "operation", 17, {}, FakeApi(speech("x")).client)
        assertEquals(GeminiTranscriber.budgetMs(0) + 45_000L, ai.finishLimitMs)
        raw.cancel(); ai.cancel()
    }

    @Test fun rawResultIsTidied() {
        val r = run(speechConfig(), speech("Wait — what? It’s 10–20 “minutes”."))
        assertEquals("Wait, what? It's 10-20 \"minutes\".", r.of("final").single().getString("text"))
        assertEquals("Wait, what? It's 10-20 \"minutes\".", r.of("result").single().getString("text"))
    }

    @Test fun hinglishRawNeverReturnsDevanagariInFinalOrResult() {
        val r = run(speechConfig(hinglish = true, language = "hi"), speech(hindi))
        assertEquals(listOf("ready", "final", "result"), r.types())
        for (type in listOf("final", "result")) {
            val text = r.of(type).single().getString("text")
            assertFalse("$type: $text", hasDevanagari(text))
            assertTrue(text.isNotBlank())
        }
        assertFalse(hasDevanagari(r.of("result").single().getString("transcript")))
        val plain = run(speechConfig(language = "hi"), speech(hindi))
        assertEquals("without Hinglish the words stay as Google wrote them", hindi, plain.of("result").single().getString("text"))
    }

    @Test fun aBusyProviderIsRepeatedAfterOneNotice() {
        val r = run(speechConfig(), Reply.Http(503), speech("after the retry"))
        assertEquals(listOf("ready", "notice", "final", "result"), r.types())
        assertEquals("Gemini is busy. Retrying.", r.of("notice").single().getString("text"))
        assertEquals(2, r.requests.size)
        assertEquals(listOf(200L), r.pauses)
        assertEquals("after the retry", r.of("result").single().getString("text"))
        assertEquals("only one result, so only one insertion", 1, r.of("result").size)
    }

    @Test fun everyRepeatFailingEndsWithOneOverloadedError() {
        val r = run(speechConfig(), Reply.Http(503))
        assertEquals(listOf("ready", "notice", "notice", "notice", "notice", "error"), r.types())
        assertEquals(5, r.requests.size)
        assertEquals(listOf(200L, 500L, 1000L, 1800L), r.pauses)
        assertTrue(r.of("error").single().getString("message").contains("overloaded", ignoreCase = true))
        assertTrue(r.of("result").isEmpty())
    }

    @Test fun aRejectedKeyFailsAtOnceWithTheProviderMessageAndNoResult() {
        val r = run(speechConfig(), Reply.Http(401))
        assertEquals(listOf("ready", "error"), r.types())
        assertEquals("Your Gemini key does not work. Check it in Odicto.", r.of("error").single().getString("message"))
        assertEquals(1, r.requests.size)
        assertTrue(r.pauses.isEmpty())
    }

    @Test fun aWrongGeminiKeyIsNamedInRawAndInTheAiAnswer() {
        val raw = run(speechConfig(), Reply.Http(400, GOOGLE_WRONG_KEY))
        assertEquals(listOf("ready", "error"), raw.types())
        assertEquals("Your Gemini key does not work. Check it in Odicto.", raw.of("error").single().getString("message"))
        val ai = run(speechConfig("ai"), speech("write a note"), Reply.Http(400, GOOGLE_WRONG_KEY))
        assertEquals("Your Gemini key does not work. Check it in Odicto.", ai.of("error").single().getString("message"))
        assertEquals("one request for the words and one for the answer", 2, ai.requests.size)
    }

    @Test fun anotherBadRequestDoesNotBlameTheKey() {
        val r = run(speechConfig(), Reply.Http(400, "{\"error\":{\"status\":\"INVALID_ARGUMENT\"}}"))
        assertEquals("Gemini request failed (HTTP 400). Try again.", r.of("error").single().getString("message"))
    }

    @Test fun noAudioAndABlankTranscriptBothReportNoSpeech() {
        val silent = run(speechConfig(), speech("never used"), audio = false)
        assertEquals(listOf("ready", "error"), silent.types())
        assertEquals("No speech heard. Try again.", silent.of("error").single().getString("message"))
        for (request in silent.requests) assertFalse("no recording was ever finished or sent", request.awaitBody().body.contains("generationConfig"))

        val blank = run(speechConfig(), speech("   "))
        assertEquals(listOf("ready", "error"), blank.types())
        assertEquals("No speech heard. Try again.", blank.of("error").single().getString("message"))
        val empty = run(speechConfig(), Reply.Http(200, "{}"))
        assertEquals("No speech heard. Try again.", empty.of("error").single().getString("message"))
    }

    @Test fun anInvalidSpeechAnswerIsOneErrorWithoutARepeat() {
        val r = run(speechConfig(), Reply.Http(200, "<html>"))
        assertEquals(listOf("ready", "error"), r.types())
        assertEquals("Invalid Gemini response. Try again.", r.of("error").single().getString("message"))
        assertEquals(1, r.requests.size)
    }

    @Test fun sendAudioIsRefusedBeforeOpenAfterFinishAndPastTheLimit() {
        val api = FakeApi(speech("x"))
        val transport = DirectVoiceTransport(speechConfig(), "op", 1, {}, api.client)
        assertFalse("before open()", transport.sendAudio(ByteArray(2), 2))
        transport.open()
        assertTrue(transport.sendAudio(ByteArray(2), 2))
        val limit = DirectVoiceTransport.MAX_PCM_BYTES
        assertFalse(transport.sendAudio(ByteArray(limit), limit))
        transport.finish()
        assertFalse("after finish()", transport.sendAudio(ByteArray(2), 2))
        transport.cancel()
        assertFalse("after cancel()", transport.sendAudio(ByteArray(2), 2))
    }

    @Test fun logLinesNameNeitherTheKeyNorTheWords() {
        val r = run(speechConfig("ai", "gemini"), speech("confidential words"), Reply.Http(200, geminiAnswer))
        assertTrue(r.logs.isNotEmpty())
        for (line in r.logs) {
            assertFalse(line, line.contains("speech-key")); assertFalse(line, line.contains("answer-key"))
            assertFalse(line, line.contains("confidential")); assertFalse(line, line.contains("revised"))
        }
    }

    @Test fun aSecondDictationReusesTheFirstOnesConnection() {
        WireServer(listOf(200 to candidates("Hello"))).use { server ->
            val client = OkHttpClient.Builder()
                .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().url(server.url).build()) }.build()
            repeat(2) {
                val events = mutableListOf<JSONObject>()
                val transport = DirectVoiceTransport(DirectVoiceConfig("raw", speechKey = "test"), "op$it", 1, { event -> events.add(event) }, client)
                transport.open(); transport.sendAudio(noisePcm(3200), 3200); transport.finish(); transport.cancel()
                assertEquals("Hello", events.last().getString("text"))
            }
            assertEquals(2, server.requests.size)
            assertEquals("the second dictation skips DNS, TCP and TLS", 1, server.connections.get())
        }
    }

    // ---- AI ----

    @Test fun aiSpeechThenOneAnswerWithTheTranscriptAsGeminiWroteIt() {
        val r = run(speechConfig("ai"), speech("Write a greeting"), Reply.Http(200, "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Happy birthday!\"}]}}]}"))
        assertEquals(listOf("ready", "final", "processing", "result"), r.types())
        assertEquals(listOf("generativelanguage.googleapis.com", "generativelanguage.googleapis.com"), r.requests.map { it.request.url.host })
        assertEquals("/v1beta/models/gemini-transcribe-1:generateContent", r.requests[0].request.url.encodedPath)
        assertEquals("speech-key", r.requests[0].request.header("x-goog-api-key"))
        assertEquals("answer-key", r.requests[1].request.header("x-goog-api-key"))
        assertNull(r.requests[1].request.header("Authorization"))
        assertTrue(r.requests[1].request.url.encodedPath.endsWith(":generateContent"))
        assertTrue(r.requests[1].json.has("systemInstruction"))
        assertEquals("Write a greeting", r.requests[1].json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        val result = r.of("result").single()
        assertEquals("Happy birthday!", result.getString("text"))
        assertEquals("Write a greeting", result.getString("transcript"))
        assertEquals(17, result.getInt("editorSession"))
    }

    @Test fun aiSendsSelectionAndCustomPromptOnlyToAnswerProvider() {
        for (provider in listOf("gemini", "openrouter")) {
            val r = run(speechConfig("ai", provider, "test-model", selected = "Original \"quoted\" text\nSecond line", prompt = "Use British English.", promptMode = PromptMode.REPLACE),
                speech("Refactor this"), Reply.Http(200, if (provider == "gemini") geminiAnswer else routerAnswer))
            val body = r.requests[1].json
            val system = if (provider == "gemini") body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(0).getString("content")
            val user = if (provider == "gemini") body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(system.startsWith("Use British English."))
            assertEquals("Refactor this", user)
            assertEquals("Original \"quoted\" text\nSecond line", JSONObject(system.substringAfterLast('\n')).getString("selectedText"))
            val speechBody = r.requests[0].awaitBody().body
            assertFalse("the selection never reaches the speech request", speechBody.contains("Original")); assertFalse(speechBody.contains("British"))
            assertEquals("revised", r.events.last().getString("text"))
        }
    }

    @Test fun truncatedAiResultsNeverReplaceSelection() {
        for ((provider, reply) in listOf("gemini" to "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\",\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}",
            "openrouter" to "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}]}")) {
            val r = run(speechConfig("ai", provider, "model", selected = "original"), speech("Refactor this"), Reply.Http(200, reply))
            assertFalse(r.types().contains("result"))
            assertTrue(r.events.last().getString("message").contains("Nothing replaced"))
        }
    }

    @Test fun anAnswerTheProviderStoppedNeverReplacesTheSelection() {
        for ((provider, reply) in listOf("gemini" to "{\"candidates\":[{\"finishReason\":\"SAFETY\",\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}",
            "openrouter" to "{\"choices\":[{\"finish_reason\":\"content_filter\",\"message\":{\"content\":\"partial\"}}]}")) {
            val r = run(speechConfig("ai", provider, "model", selected = "original"), speech("Refactor this"), Reply.Http(200, reply))
            assertFalse(provider, r.types().contains("result"))
            assertTrue(provider, r.events.last().getString("message").contains("did not finish"))
        }
    }

    @Test fun aCancelBetweenRepeatsSendsNothingMoreEvenBeforeTheTeardownRuns() {
        // Found by review on 11 Dec 2026: cancel left the speech engine running until a pool thread closed it.
        val api = FakeApi(Reply.Http(503), speech("too late"))
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        val held = Collections.synchronizedList(mutableListOf<Runnable>())
        val hold = java.util.concurrent.atomic.AtomicBoolean()
        val executor = object : java.util.concurrent.AbstractExecutorService() {
            override fun execute(command: Runnable) { if (hold.get()) held.add(command) else pool.execute(command) }
            override fun shutdown() = pool.shutdown()
            override fun shutdownNow(): MutableList<Runnable> = pool.shutdownNow()
            override fun isShutdown() = pool.isShutdown
            override fun isTerminated() = pool.isTerminated
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = pool.awaitTermination(timeout, unit)
        }
        val client = api.client.newBuilder().dispatcher(Dispatcher(executor)).build()
        lateinit var transport: DirectVoiceTransport
        transport = DirectVoiceTransport(speechConfig(), "op", 1, {}, client, null, {}, { _ -> },
            { hold.set(true); transport.cancel(); hold.set(false) }, { it() }, { _, _ -> })
        try {
            transport.open()
            assertTrue(transport.sendAudio(noisePcm(3200), 3200))
            transport.finish()
            assertEquals("the teardown still waits for a thread", 1, held.size)
            assertEquals("no request after the cancel", 1, api.count)
        } finally { held.toList().forEach(Runnable::run); pool.shutdown() }
    }

    @Test fun aBusyAnswerProviderIsAskedAgainAndTheAnswerArrivesOnce() {
        val answer = Reply.Http(200, "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Happy birthday!\"}]}}]}")
        val r = run(speechConfig("ai"), speech("Write a greeting"), Reply.Http(503), answer)
        assertEquals(listOf("ready", "final", "processing", "notice", "result"), r.types())
        assertEquals("Gemini is busy. Retrying.", r.of("notice").single().getString("text"))
        assertEquals("one speech request and two answer requests", 3, r.requests.size)
        assertEquals(listOf(300L), r.pauses)
        assertEquals("Happy birthday!", r.of("result").single().getString("text"))
    }

    @Test fun anAnswerProviderThatStaysBusyEndsWithItsOwnMessageAndKeepsTheTranscript() {
        val r = run(speechConfig("ai"), speech("Write a greeting"), Reply.Http(503), Reply.Http(500), Reply.Http(504))
        assertEquals(listOf("ready", "final", "processing", "notice", "notice", "error"), r.types())
        assertEquals(4, r.requests.size)
        assertEquals(listOf(300L, 900L), r.pauses)
        val message = r.of("error").single().getString("message")
        assertTrue(message, message.contains("overloaded") && message.contains("transcript"))
        assertEquals("Write a greeting", r.of("final").single().getString("text"))
    }

    @Test fun anAnswerThatTimesOutIsNotAskedAgain() {
        val r = run(speechConfig("ai"), speech("Write a greeting"), Reply.Fail(java.net.SocketTimeoutException("timeout")))
        assertEquals(listOf("ready", "final", "processing", "error"), r.types())
        assertEquals(2, r.requests.size)
        assertTrue(r.pauses.isEmpty())
        assertTrue(r.of("error").single().getString("message").contains("did not answer in time"))
    }

    @Test fun anEmptyAnswerIsAnErrorThatKeepsTheTranscriptAvailable() {
        for (provider in listOf("gemini", "openrouter")) {
            val reply = if (provider == "gemini") "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"  \"}]}}]}" else "{\"choices\":[{\"message\":{\"content\":\"\"}}]}"
            val r = run(speechConfig("ai", provider, "model"), speech("Say something"), Reply.Http(200, reply))
            assertEquals(listOf("ready", "final", "processing", "error"), r.types())
            assertTrue(r.of("error").single().getString("message").contains("no answer"))
        }
    }

    @Test fun aiWithoutSelectionUsesPlainInstructionAndPromptDefaultOrOverride() {
        for (prompt in listOf("", "Write very briefly.")) {
            val r = run(speechConfig("ai", prompt = prompt, promptMode = PromptMode.REPLACE), speech("Write a greeting"), Reply.Http(200, geminiAnswer))
            val body = r.requests[1].json
            assertEquals("Write a greeting", body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
            val system = body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
            if (prompt.isEmpty()) assertTrue(system.startsWith(DirectVoiceTransport.ANSWER_PROMPT)) else assertEquals(prompt, system)
        }
    }

    @Test fun appendModeSendsOurRulesFirstThenTheUsersNotesToBothProviders() {
        for (provider in listOf("gemini", "openrouter")) {
            val r = run(speechConfig("ai", provider, "test-model", prompt = "I am Asha, a designer. Keep it warm.", promptMode = PromptMode.APPEND),
                speech("Write a greeting"), Reply.Http(200, if (provider == "gemini") geminiAnswer else routerAnswer))
            val body = r.requests[1].json
            val system = if (provider == "gemini") body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(0).getString("content")
            assertTrue("$provider: our rules come first", system.startsWith(DirectVoiceTransport.ANSWER_PROMPT))
            assertTrue("$provider: then the notes", system.endsWith("I am Asha, a designer. Keep it warm."))
            assertTrue(system.contains(app.odicto.mobile.dictation.PromptComposer.AI_NOTES_INTRO))
        }
    }

    @Test fun aiUsesOpenRouterAndDoesNotInsertQuestionOnFailure() {
        val r = run(speechConfig("ai", "openrouter", "test/model"), speech("Write a greeting"), Reply.Http(429))
        assertEquals("openrouter.ai", r.requests[1].request.url.host)
        assertEquals("Bearer answer-key", r.requests[1].request.header("Authorization"))
        assertNull(r.requests[1].request.header("x-goog-api-key"))
        assertEquals("speech-key", r.requests[0].request.header("x-goog-api-key"))
        val body = r.requests[1].json
        assertEquals("latency", body.getJSONObject("provider").getString("sort"))
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        assertTrue(body.getJSONObject("reasoning").getBoolean("exclude"))
        assertEquals(2048, body.getInt("max_tokens"))
        assertTrue(r.events.last().getString("message").contains("quota"))
        assertFalse(r.types().contains("result"))
        assertTrue(r.types().contains("final"))
    }

    @Test fun geminiFlashAndProThinkLowWhileFlashLiteAndOlderModelsKeepTheirDefault() {
        for ((model, level) in listOf("gemini-3.7-flash" to "low", "gemini-3.1-pro-preview" to "low", "" to "low", "gemini-4-carbon" to "low",
                "gemini-4-neon" to "low", "gemini-3.5-flash-lite" to null, "gemini-4-flash-lite" to null, "gemini-2.5-flash" to null)) {
            val r = run(speechConfig("ai", "gemini", model), speech("Say hi"), Reply.Http(200, geminiAnswer))
            if (model.isEmpty()) assertTrue("blank uses the free-tier Flash", r.requests[1].request.url.encodedPath.endsWith("/models/gemini-3.8-flash:generateContent"))
            val config = r.requests[1].json.getJSONObject("generationConfig")
            assertEquals("model '$model'", level, config.optJSONObject("thinkingConfig")?.getString("thinkingLevel"))
            assertEquals(2048, config.getInt("maxOutputTokens"))
        }
    }

    @Test fun freeAndRetiredOpenRouterSlugsUseGemmaFourWithoutReasoning() {
        for (chosen in listOf("openrouter/free", "poolside/laguna-xs-2.1", "poolside/laguna-xs-2.1:free")) {
            val r = run(speechConfig("ai", "openrouter", chosen), speech("Say hi"), Reply.Http(200, routerAnswer))
            val body = r.requests[1].json
            assertEquals(chosen, "google/gemma-4-26b-a4b-it:free", body.getString("model"))
            assertFalse(body.has("reasoning"))
        }
        assertEquals("google/gemma-4-26b-a4b-it:free", DirectVoiceTransport.answerModel(true, ""))
        assertEquals("gemini-3.8-flash", DirectVoiceTransport.answerModel(false, ""))
        assertEquals("a chosen model is kept", "openai/gpt-5-mini", DirectVoiceTransport.answerModel(true, "openai/gpt-5-mini"))
    }

    @Test fun providerOptionsCoverGeminiFourAndGemmaFour() {
        for (model in listOf("gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-3.1-pro-preview"))
            assertEquals(model, "low", ProviderOptions.geminiThinking(model)?.getString("thinkingLevel"))
        for (model in listOf("gemini-3.5-flash-lite", "gemini-4-flash-lite", "gemini-2.5-flash")) assertNull(model, ProviderOptions.geminiThinking(model))
        for (model in listOf("google/gemma-4-26b-a4b-it:free", "google/gemma-4-31b-it", "poolside/laguna-xs-2.1:free")) assertNull(model, ProviderOptions.openRouterReasoning(model))
        val reasoning = ProviderOptions.openRouterReasoning("openai/gpt-5-mini")!!
        assertEquals("low", reasoning.getString("effort")); assertTrue(reasoning.getBoolean("exclude"))
    }

    @Test fun hinglishAiModeAddsTheRuleButSendsTheOriginalWordsToTheAnswerModel() {
        for (provider in listOf("gemini", "openrouter")) {
            val reply = if (provider == "gemini") "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Theek hai\"}]}}]}"
                else "{\"choices\":[{\"message\":{\"content\":\"Theek hai\"}}]}"
            val r = run(speechConfig("ai", provider, "test-model", hinglish = true), speech("एक जवाब लिखो"), Reply.Http(200, reply))
            val body = r.requests[1].json
            val system = if (provider == "gemini") body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(0).getString("content")
            val user = if (provider == "gemini") body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(system.endsWith(DirectVoiceTransport.HINGLISH_ANSWER_RULE))
            assertEquals("Devanagari kept for the answer model", "एक जवाब लिखो", user)
            val final = r.of("final").single().getString("text")
            assertFalse(hasDevanagari(final)); assertTrue(final.isNotBlank())
            val result = r.of("result").single()
            assertEquals("Theek hai", result.getString("text"))
            assertEquals("the transcript is the Hinglish one", final, result.getString("transcript"))
            assertFalse(hasDevanagari(result.getString("transcript")))
        }
        val plain = run(speechConfig("ai"), speech("Write"), Reply.Http(200, geminiAnswer))
        assertFalse(plain.requests[1].json.toString().contains("Hinglish"))
    }

    // ---- warm-up ----

    @Test fun onlyAiWithOpenRouterWarmsAConnectionAndOnlyOpenRouter() {
        val cases = listOf(
            DirectVoiceConfig("raw", speechKey = "test") to emptyList<List<String>>(),
            DirectVoiceConfig("ai", speechKey = "test", answerKey = "test") to emptyList(),
            DirectVoiceConfig("ai", "openrouter", "m", speechKey = "test", answerKey = "test") to listOf(listOf(ConnectionPrewarmer.OPENROUTER)),
        )
        for ((config, expected) in cases) {
            val warmed = mutableListOf<List<String>>()
            val transport = DirectVoiceTransport(config, "op", 1, {}, FakeApi(Reply.Hang).client, prewarm = { warmed.add(it) })
            transport.open(); transport.cancel()
            assertEquals(config.mode + "/" + config.provider, expected, warmed)
        }
        val warmed = mutableListOf<List<String>>()
        val invalid = DirectVoiceTransport(DirectVoiceConfig("raw"), "op", 1, {}, FakeApi(Reply.Hang).client, prewarm = { warmed.add(it) })
        try { invalid.open(); fail("Missing key accepted") } catch (_: VoiceConfigurationException) {} finally { invalid.cancel() }
        val live = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, {}, FakeApi(Reply.Hang).client, FakeSockets(), prewarm = { warmed.add(it) })
        live.open(); live.cancel()
        assertTrue("no warm-up for a rejected config or Live", warmed.isEmpty())
        val throwing = DirectVoiceTransport(DirectVoiceConfig("ai", "openrouter", "m", speechKey = "test", answerKey = "test"), "op", 1, {},
            FakeApi(Reply.Hang).client, prewarm = { throw IllegalStateException() })
        throwing.open(); throwing.cancel()
    }

    // ---- cancel ----

    @Test fun cancelStopsAnInFlightSpeechRequestWithoutAResultOrAnError() {
        val api = FakeApi(Reply.Hang)
        val events = Collections.synchronizedList(mutableListOf<JSONObject>())
        val transport = DirectVoiceTransport(speechConfig(), "op", 1, { events.add(it) }, api.client)
        transport.open(); transport.sendAudio(noisePcm(3200), 3200)
        val finishing = Thread { transport.finish() }.apply { start() }
        assertTrue(api.hung.await(3, TimeUnit.SECONDS))
        transport.cancel()
        finishing.join(3_000)
        assertFalse(finishing.isAlive)
        assertFalse(events.any { it.optString("type") == "result" })
        assertFalse("a cancelled call reports no failure either", events.any { it.optString("type") == "error" })
        assertFalse("the shared dispatcher stays up", api.client.dispatcher.executorService.isShutdown)
        assertEquals("no repeat after a cancel", 1, api.count)
    }

    @Test fun cancelledAudioIsNeverFinishedAndNothingFollowsTheCancel() {
        val api = FakeApi(speech("never"))
        val events = Collections.synchronizedList(mutableListOf<JSONObject>())
        val transport = DirectVoiceTransport(speechConfig(), "op", 1, { events.add(it) }, api.client)
        transport.open()
        transport.sendAudio(noisePcm(3200), 3200)
        assertTrue("the streamed request is open while the user speaks", api.awaitCount(1))
        transport.cancel(); transport.finish()
        assertEquals(listOf("ready"), events.map { it.getString("type") })
        assertFalse("the request body was never ended", api.seen[0].awaitBody().body.contains("generationConfig"))
        assertEquals(1, api.count)
        assertFalse(transport.sendAudio(noisePcm(3200), 3200))
    }

    @Test fun cancellationClosesOnlyThisSessionOffCallerThreadAndKeepsTheSharedClient() {
        val caller = Thread.currentThread()
        val closed = java.util.concurrent.CountDownLatch(1)
        val cleanupThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val closures = java.util.concurrent.atomic.AtomicInteger()
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() { cleanupThread.set(Thread.currentThread()); closures.incrementAndGet(); closed.countDown() }
        }
        val client = OkHttpClient()
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, {}, client,
            socketFactory = WebSocket.Factory { _, _ -> ws })
        transport.open()
        transport.cancel()
        transport.cancel()
        assertFalse(transport.sendAudio(ByteArray(32), 32))
        assertTrue(closed.await(3, TimeUnit.SECONDS))
        assertNotSame("TLS close must not run on the service/UI caller", caller, cleanupThread.get())
        assertEquals(1, closures.get())
        assertFalse("the shared dispatcher keeps serving the next dictation", client.dispatcher.executorService.isShutdown)
    }

    @Test fun aCancelThatLandsWhileLiveOpensClosesTheNewSocket() {
        val cancelled = java.util.concurrent.atomic.AtomicInteger()
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() { cancelled.incrementAndGet() }
        }
        lateinit var transport: DirectVoiceTransport
        // open() runs on IO; the user's cancel arrives while the socket is being created.
        transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, {}, OkHttpClient(),
            socketFactory = WebSocket.Factory { _, _ -> transport.cancel(); ws })
        transport.open()
        assertTrue("the socket created after the cancel is closed", cancelled.get() >= 1)
        var created = 0
        val late = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, {}, OkHttpClient(),
            socketFactory = WebSocket.Factory { _, _ -> created++; ws })
        late.cancel(); late.open()
        assertEquals("a cancel before open() creates no socket and sends no key", 0, created)
    }

    // ---- Live on Gemini ----

    private class LiveRig(config: DirectVoiceConfig, vararg replies: Reply) {
        val sockets = FakeSockets()
        val api = FakeApi(*replies)
        val events: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
        val delayed: MutableList<Pair<Long, () -> Unit>> = Collections.synchronizedList(mutableListOf())
        val transport = DirectVoiceTransport(config, "op", 9, { events.add(it) }, api.client, sockets, {}, { _ -> }, { _ -> }, { it() }, { ms, task -> delayed.add(ms to task) })
        fun types() = events.map { it.getString("type") }
    }

    @Test fun geminiLiveGoesThroughTheLiveSessionFromReadyToResult() {
        val rig = LiveRig(DirectVoiceConfig("live", liveKey = "live-key", spokenLanguage = "hi", vocabularyHints = listOf("Odicto")))
        try {
            rig.transport.open()
            assertEquals(listOf("ready"), rig.types())
            rig.sockets.ready()
            assertTrue(rig.transport.sendAudio(noisePcm(6400), 6400))
            rig.sockets.interim(" Hello there ")
            assertEquals("Hello there", rig.events.last().getString("text"))
            rig.transport.finish()
            rig.sockets.finalText("Hello there friend", true)
            assertEquals(listOf("ready", "interim", "final", "result"), rig.types())
            val result = rig.events.last()
            assertEquals("Hello there friend", result.getString("text"))
            assertEquals(9L, result.getLong("editorSession"))
            assertEquals(0, rig.api.count)
            val setup = rig.sockets.sockets[0].sentJson().first().getJSONObject("setup")
            assertEquals("live-key", rig.sockets.sockets[0].request().header("x-goog-api-key"))
            assertEquals("hi-IN", setup.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes").getString(0))
            assertEquals("Odicto", setup.getJSONObject("inputAudioTranscription").getJSONArray("customVocabulary").getString(0))
            rig.transport.finishLiveFallback()
            assertEquals("the fallback after the result does nothing", 4, rig.events.size)
        } finally { rig.transport.cancel() }
    }

    @Test fun theFallbackFinishesALiveDictationThroughGeminiTranscribe() {
        val rig = LiveRig(DirectVoiceConfig("live", liveKey = "live-key", spokenLanguage = "fr"), speech("Bonjour tout le monde"))
        try {
            rig.transport.open()
            rig.sockets.ready()
            rig.transport.sendAudio(noisePcm(6400), 6400)
            rig.transport.finish()
            assertEquals(listOf("ready"), rig.types())
            rig.transport.finishLiveFallback(); rig.transport.finishLiveFallback()
            assertEquals(listOf("ready", "final", "result"), rig.types())
            assertEquals("Bonjour tout le monde", rig.events.last().getString("text"))
            assertEquals(1, rig.api.count)
            val request = rig.api.seen[0]
            assertEquals("/v1beta/models/gemini-transcribe-1:generateContent", request.request.url.encodedPath)
            assertEquals("the Live key is the rescue key", "live-key", request.request.header("x-goog-api-key"))
            assertEquals("fr-FR", request.transcription().getJSONArray("languageCodes").getString(0))
            assertArrayEquals(flacOf(noisePcm(6400)), request.flac())
        } finally { rig.transport.cancel() }
    }

    @Test fun theRescueNoticeAndRepeatsWorkInsideLiveToo() {
        val rig = LiveRig(DirectVoiceConfig("live", liveKey = "live-key"), Reply.Http(503), speech("second time"))
        try {
            rig.transport.open()
            rig.transport.sendAudio(noisePcm(3200), 3200)
            rig.transport.finish()
            assertEquals(listOf("ready", "notice", "final", "result"), rig.types())
            assertEquals("Gemini is busy. Retrying.", rig.events[1].getString("text"))
            assertEquals(2, rig.api.count)
        } finally { rig.transport.cancel() }
    }

    @Test fun aStoredRetiredLiveModelIsSentAsTheCurrentOne() {
        for (stored in listOf("gemini-3.5-transcribe-live", "", "something-else", "gemini-transcribe-live-1")) {
            val rig = LiveRig(DirectVoiceConfig("live", liveKey = "k", liveModel = stored))
            try {
                rig.transport.open()
                rig.sockets.open()
                assertEquals(stored, "models/gemini-transcribe-live-1", rig.sockets.sockets[0].sentJson().first().getJSONObject("setup").getString("model"))
            } finally { rig.transport.cancel() }
        }
    }

    @Test fun theLiveWaitsDependOnTheProvider() {
        val gemini = LiveRig(DirectVoiceConfig("live", liveKey = "k"))
        assertEquals("the Live final has 1.2 s to itself", 1_200L, gemini.transport.liveFinalizationWaitMs)
        assertEquals("the transcriber's budget, the late-final wait and a margin", GeminiTranscriber.budgetMs(0) + 4_500L, gemini.transport.liveFallbackWaitMs)
        gemini.transport.cancel()
        val openai = LiveRig(DirectVoiceConfig("live", liveProvider = "openai", liveKey = "k"))
        assertEquals(15_000L, openai.transport.liveFinalizationWaitMs)
        assertEquals(1_000L, openai.transport.liveFallbackWaitMs)
        openai.transport.cancel()
    }

    @Test fun finishLiveFallbackIsHarmlessForRawAndAi() {
        val r = run(speechConfig(), speech("x"))
        val transport = DirectVoiceTransport(speechConfig(), "op", 1, {}, FakeApi(speech("x")).client)
        transport.finishLiveFallback()
        assertEquals(listOf("ready", "final", "result"), r.types())
    }

    @Test fun liveAcceptsBinaryJsonFramesLikeTheDesktopClient() {
        val rig = LiveRig(DirectVoiceConfig("live", liveKey = "test"))
        try {
            rig.transport.open()
            rig.sockets.open()
            rig.sockets.listeners[0].onMessage(rig.sockets.sockets[0], "{\"setupComplete\":{}}".encodeUtf8())
            assertEquals("ready", rig.events.single().getString("type"))
            rig.transport.sendAudio(noisePcm(6400), 6400)
            rig.transport.finish()
            rig.sockets.listeners[0].onMessage(rig.sockets.sockets[0], "{\"serverContent\":{\"inputTranscription\":{\"text\":\"Live works\"},\"generationComplete\":true}}".encodeUtf8())
            assertEquals("Live works", rig.events.last().getString("text"))
            assertEquals("result", rig.events.last().getString("type"))
            rig.transport.finishLiveFallback()
            assertEquals(1, rig.events.count { it.optString("type") == "result" })
        } finally { rig.transport.cancel() }
    }

    @Test fun hinglishGeminiLiveLeavesNoDevanagariAndOpenAiLiveTransliteratesToo() {
        val rig = LiveRig(DirectVoiceConfig("live", liveKey = "test", hinglishOutput = true))
        try {
            rig.transport.open()
            rig.sockets.ready()
            rig.transport.sendAudio(noisePcm(3200), 3200)
            rig.sockets.interim(hindi)
            rig.transport.finish()
            rig.sockets.finalText(hindi, true)
            assertEquals(listOf("ready", "interim", "final", "result"), rig.types())
            assertFalse(rig.events.any { hasDevanagari(it.optString("text")) })
        } finally { rig.transport.cancel() }
    }

    @Test fun hinglishOpenAiLivePromptsForLatinAndTransliteratesDeltasAndFinal() {
        val sent = mutableListOf<JSONObject>()
        val events = mutableListOf<JSONObject>()
        lateinit var listener: WebSocketListener
        lateinit var original: Request
        val ws = object : WebSocket {
            override fun request() = original
            override fun queueSize() = 0L
            override fun send(text: String): Boolean { sent.add(JSONObject(text)); return true }
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveProvider = "openai", liveKey = "openai-test", hinglishOutput = true,
            vocabularyHints = listOf("Odicto")), "op", 7, { events.add(it) },
            socketFactory = WebSocket.Factory { request, callback -> original = request; listener = callback; ws })
        try {
            transport.open()
            listener.onOpen(ws, Response.Builder().request(original).protocol(Protocol.HTTP_1_1).code(101).message("test").build())
            val prompt = sent.single().getJSONObject("session").getJSONObject("audio").getJSONObject("input").getJSONObject("transcription").getString("prompt")
            assertTrue(prompt.startsWith(OpenAiLiveSession.HINGLISH_PROMPT))
            assertTrue(prompt.contains("Odicto"))
            listener.onMessage(ws, "{\"type\":\"session.updated\"}")
            assertTrue(transport.sendAudio(ByteArray(3200), 3200))
            listener.onMessage(ws, "{\"type\":\"conversation.item.input_audio_transcription.delta\",\"item_id\":\"a\",\"delta\":\"मैं ठी\"}")
            listener.onMessage(ws, "{\"type\":\"conversation.item.input_audio_transcription.delta\",\"item_id\":\"a\",\"delta\":\"क हूँ\"}")
            assertEquals("deltas are joined before converting", "Main theek hoon", events.last().getString("text"))
            transport.finish()
            listener.onMessage(ws, "{\"type\":\"input_audio_buffer.committed\",\"item_id\":\"a\"}")
            listener.onMessage(ws, "{\"type\":\"conversation.item.input_audio_transcription.completed\",\"item_id\":\"a\",\"transcript\":\"मैं ठीक हूँ।\"}")
            assertEquals("result", events.last().getString("type"))
            assertEquals("Main theek hoon.", events.last().getString("text"))
            assertEquals("Main theek hoon.", events.last().getString("transcript"))
        } finally { transport.cancel() }
        assertEquals("", OpenAiLiveSession.prompt(false, listOf("Odicto")))
        assertFalse(OpenAiLiveSession.setup("m").getJSONObject("session").getJSONObject("audio").getJSONObject("input").getJSONObject("transcription").has("prompt"))
    }
}
