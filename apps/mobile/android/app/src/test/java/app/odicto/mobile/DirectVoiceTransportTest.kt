package app.odicto.mobile

import app.odicto.mobile.dictation.PromptMode
import app.odicto.mobile.network.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okio.ByteString.Companion.encodeUtf8
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

class DirectVoiceTransportTest {
    @Test fun deniedAccessDoesNotClaimTheApiKeyIsInvalid() {
        val message = DirectVoiceTransport.providerError("Gemini", 403)
        assertTrue(message.contains("billing"))
        assertFalse(message.contains("rejected the API key"))
    }
    @Test fun finalizedLiveTextBeforeReleaseCompletesThroughFallbackOnce() {
        val events = mutableListOf<JSONObject>()
        lateinit var listener: WebSocketListener
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, { events.add(it) },
            socketFactory = WebSocket.Factory { _, callback -> listener = callback; ws })
        try {
            transport.open()
            listener.onMessage(ws, "{\"setupComplete\":{}}")
            listener.onMessage(ws, "{\"serverContent\":{\"inputTranscription\":{\"text\":\"Finished sentence\"}}}")
            assertFalse(events.any { it.optString("type") == "result" })
            transport.finish(); transport.finishLiveFallback(); transport.finishLiveFallback()
            assertEquals(1, events.count { it.optString("type") == "result" })
            assertEquals("Finished sentence", events.last().getString("text"))
        } finally { transport.cancel() }
    }
    @Test fun aTurnCompleteBeforeTheLastTranscriptionWaitsForTheFinalWordsAndInterimsAreTrimmed() {
        val events = mutableListOf<JSONObject>()
        lateinit var listener: WebSocketListener
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, { events.add(it) },
            socketFactory = WebSocket.Factory { _, callback -> listener = callback; ws })
        try {
            transport.open()
            listener.onMessage(ws, "{\"setupComplete\":{}}")
            listener.onMessage(ws, "{\"serverContent\":{\"interimInputTranscription\":{\"text\":\" Hello there \"}}}")
            assertEquals("interim text is trimmed", "Hello there", events.last().getString("text"))
            transport.finish()
            listener.onMessage(ws, "{\"serverContent\":{\"turnComplete\":true}}")
            assertFalse("an early turnComplete is not the result", events.any { it.optString("type") in setOf("result", "error") })
            listener.onMessage(ws, "{\"serverContent\":{\"inputTranscription\":{\"text\":\"Hello there friend\"}}}")
            assertEquals(1, events.count { it.optString("type") == "result" })
            assertEquals("Hello there friend", events.last().getString("text"))
            transport.finishLiveFallback()
            assertEquals(1, events.count { it.optString("type") == "result" })
        } finally { transport.cancel() }

        // Silence: the early turnComplete still waits, and the timeout fallback reports that nothing was heard.
        events.clear()
        val silent = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 2, { events.add(it) },
            socketFactory = WebSocket.Factory { _, callback -> listener = callback; ws })
        try {
            silent.open()
            listener.onMessage(ws, "{\"setupComplete\":{}}")
            silent.finish()
            listener.onMessage(ws, "{\"serverContent\":{\"turnComplete\":true}}")
            assertFalse(events.any { it.optString("type") in setOf("result", "error") })
            silent.finishLiveFallback()
            assertEquals("No speech heard. Try again.", events.single { it.optString("type") == "error" }.getString("message"))
            assertFalse(events.any { it.optString("type") == "result" })
        } finally { silent.cancel() }
    }
    @Test fun aiSendsSelectionAndCustomPromptOnlyToAnswerProvider() {
        for (provider in listOf("gemini", "openrouter")) {
            val reply = if (provider == "gemini") "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"revised\"}]}}]}"
                else "{\"choices\":[{\"message\":{\"content\":\"revised\"}}]}"
            val (requests, events) = runRequest(DirectVoiceConfig("ai", provider, "test-model", groqKey = "test", answerKey = "answer",
                selectedText = "Original \"quoted\" text\nSecond line", systemPrompt = "Use British English.", systemPromptMode = PromptMode.REPLACE),
                listOf(200 to "{\"text\":\"Refactor this\"}", 200 to reply))
            val buffer = okio.Buffer(); requests[1].body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            val system = if (provider == "gemini") body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(0).getString("content")
            val user = if (provider == "gemini") body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(system.startsWith("Use British English."))
            assertEquals("Refactor this", user)
            assertEquals("Original \"quoted\" text\nSecond line", JSONObject(system.substringAfterLast('\n')).getString("selectedText"))
            val groq = okio.Buffer(); requests[0].body!!.writeTo(groq)
            val groqBody = groq.readUtf8()
            assertFalse(groqBody.contains("Original")); assertFalse(groqBody.contains("British"))
            assertEquals("revised", events.last().getString("text"))
        }
    }
    @Test fun truncatedAiResultsNeverReplaceSelection() {
        for ((provider, reply) in listOf("gemini" to "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\",\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}",
            "openrouter" to "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}]}")) {
            val (_, events) = runRequest(DirectVoiceConfig("ai", provider, "model", groqKey = "test", answerKey = "test", selectedText = "original"),
                listOf(200 to "{\"text\":\"Refactor this\"}", 200 to reply))
            assertFalse(events.any { it.optString("type") == "result" })
            assertTrue(events.last().getString("message").contains("Nothing replaced"))
        }
    }
    @Test fun aiWithoutSelectionUsesPlainInstructionAndPromptDefaultOrOverride() {
        for (prompt in listOf("", "Write very briefly.")) {
            val (requests, _) = runRequest(DirectVoiceConfig("ai", groqKey = "test", answerKey = "test", systemPrompt = prompt, systemPromptMode = PromptMode.REPLACE),
                listOf(200 to "{\"text\":\"Write a greeting\"}", 200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hello\"}]}}]}"))
            val buffer = okio.Buffer(); requests[1].body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            assertEquals("Write a greeting", body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
            val system = body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
            if (prompt.isEmpty()) assertTrue(system.startsWith(DirectVoiceTransport.ANSWER_PROMPT)) else assertEquals(prompt, system)
        }
    }
    @Test fun appendModeSendsOurRulesFirstThenTheUsersNotesToBothProviders() {
        for (provider in listOf("gemini", "openrouter")) {
            val reply = if (provider == "gemini") "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hello\"}]}}]}"
                else "{\"choices\":[{\"message\":{\"content\":\"Hello\"}}]}"
            val (requests, _) = runRequest(DirectVoiceConfig("ai", provider, "test-model", groqKey = "test", answerKey = "answer",
                systemPrompt = "I am Asha, a designer. Keep it warm.", systemPromptMode = PromptMode.APPEND),
                listOf(200 to "{\"text\":\"Write a greeting\"}", 200 to reply))
            val buffer = okio.Buffer(); requests[1].body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            val system = if (provider == "gemini") body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(0).getString("content")
            assertTrue("$provider: our rules come first", system.startsWith(DirectVoiceTransport.ANSWER_PROMPT))
            assertTrue("$provider: then the notes", system.endsWith("I am Asha, a designer. Keep it warm."))
            assertTrue(system.contains(app.odicto.mobile.dictation.PromptComposer.AI_NOTES_INTRO))
        }
    }    @Test fun aiRejectsOversizedContextBeforeRecording() {
        for (config in listOf(DirectVoiceConfig("ai", groqKey = "test", answerKey = "test", selectedText = "a".repeat(20_001)),
            DirectVoiceConfig("ai", groqKey = "test", answerKey = "test", systemPrompt = "a".repeat(8_001)))) {
            val transport = DirectVoiceTransport(config, "op", 1, { fail("Oversized request became ready") })
            try { transport.open(); fail("Oversized context accepted") } catch (_: VoiceConfigurationException) {} finally { transport.cancel() }
        }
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
        assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertNotSame("TLS close must not run on the service/UI caller", caller, cleanupThread.get())
        assertEquals(1, closures.get())
        assertFalse("the shared dispatcher keeps serving the next dictation", client.dispatcher.executorService.isShutdown)
    }
    @Test fun aSecondDictationReusesTheFirstOnesConnection() {
        LocalHttpServer("{\"text\":\"Hello\"}").use { server ->
            val client = OkHttpClient.Builder()
                .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.port}/").build()) }.build()
            repeat(2) {
                val events = mutableListOf<JSONObject>()
                val transport = DirectVoiceTransport(DirectVoiceConfig("raw", groqKey = "test"), "op$it", 1, { event -> events.add(event) }, client)
                transport.open(); transport.sendAudio(ByteArray(3200), 3200); transport.finish(); transport.cancel()
                assertEquals("Hello", events.last().getString("text"))
            }
            assertEquals("the second dictation skips DNS, TCP and TLS", 1, server.connections.get())
        }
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
    @Test fun cancelStopsAnInFlightRawCallWithoutAResult() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.countDown()
            val deadline = System.currentTimeMillis() + 3_000
            while (!chain.call().isCanceled() && System.currentTimeMillis() < deadline) Thread.sleep(5)
            if (chain.call().isCanceled()) throw java.io.IOException("Canceled")
            fail("the call kept running after cancel"); throw AssertionError()
        }.build()
        val events = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val transport = DirectVoiceTransport(DirectVoiceConfig("raw", groqKey = "test"), "op", 1, { events.add(it) }, client)
        transport.open(); transport.sendAudio(ByteArray(3200), 3200)
        val finishing = Thread { transport.finish() }.apply { start() }
        assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
        transport.cancel()
        finishing.join(3_000)
        assertFalse(finishing.isAlive)
        assertFalse(events.any { it.optString("type") == "result" })
        assertFalse("a cancelled call reports no failure either", events.any { it.optString("type") == "error" })
        assertFalse("the shared dispatcher stays up", client.dispatcher.executorService.isShutdown)
    }
    @Test fun liveAcceptsBinaryJsonFramesLikeTheDesktopClient() {
        val events = mutableListOf<JSONObject>()
        lateinit var listener: WebSocketListener
        val request = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
        val ws = object : WebSocket {
            override fun request() = request
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val factory = WebSocket.Factory { _, callback -> listener = callback; ws }
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 9, { events.add(it) }, socketFactory = factory)
        try {
            transport.open()
            listener.onMessage(ws, "{\"setupComplete\":{}}".encodeUtf8())
            assertEquals("ready", events.single().getString("type"))
            transport.finish()
            listener.onMessage(ws, "{\"serverContent\":{\"inputTranscription\":{\"text\":\"Live works\"}}}".encodeUtf8())
            assertEquals("Live works", events.last().getString("text"))
            assertEquals("result", events.last().getString("type"))
            transport.finishLiveFallback()
            assertEquals(1, events.count { it.optString("type") == "result" })
        } finally { transport.cancel() }
    }
    /** Replies in order; a code of [TIMEOUT] throws the way a call timeout does. */
    private fun runRequest(config: DirectVoiceConfig, responses: List<Pair<Int, String>>, logs: MutableList<String>? = null): Pair<List<Request>, List<JSONObject>> {
        val requests = mutableListOf<Request>()
        val events = mutableListOf<JSONObject>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            if (chain.request().url.encodedPath == "/openai/v1/audio/transcriptions") {
                val file = (chain.request().body as MultipartBody).parts.last()
                assertTrue(file.headers!!["Content-Disposition"]!!.contains("filename=\"recording.flac\""))
                assertEquals("audio/flac", file.body.contentType().toString())
                val buffer = okio.Buffer(); file.body.writeTo(buffer)
                val flac = buffer.readByteArray()
                assertEquals("fLaC", String(flac, 0, 4, Charsets.US_ASCII))
                // STREAMINFO total samples: the low 36 bits of bytes 21-25. 3200 bytes of 16-bit PCM are 1600 samples.
                val total = ((flac[21].toLong() and 0x0F) shl 32) or (ByteBuffer.wrap(flac, 22, 4).int.toLong() and 0xFFFFFFFFL)
                assertEquals(1600L, total)
            }
            val response = responses[requests.lastIndex]
            if (response.first == TIMEOUT) throw java.io.InterruptedIOException("timeout")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(response.first).message("test")
                .body(response.second.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val transport = DirectVoiceTransport(config, "operation", 17, { events.add(it) }, client, log = { logs?.add(it) })
        transport.open()
        assertEquals("ready", events.first().getString("type"))
        assertTrue(transport.sendAudio(ByteArray(3200), 3200))
        transport.finish()
        transport.cancel()
        return requests to events
    }
    @Test fun vocabularyIsOnlySentToGroqAndOmittedWhenEmpty() {
        for (mode in listOf("raw", "ai")) {
            for (terms in listOf(emptyList(), listOf("Odicto", "Gargeya", "नमस्ते"))) {
                val responses = mutableListOf(200 to "{\"text\":\"Hello\"}")
                if (mode == "ai") responses.add(200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}]}")
                val (requests, _) = runRequest(DirectVoiceConfig(mode, groqKey = "test", answerKey = "test", vocabularyHints = terms), responses)
                val parts = (requests.first().body as MultipartBody).parts
                val prompts = parts.filter { it.headers!!["Content-Disposition"]!!.contains("name=\"prompt\"") }
                assertEquals(if (terms.isEmpty()) 0 else 1, prompts.size)
                if (terms.isNotEmpty()) {
                    val buffer = okio.Buffer(); prompts.single().body.writeTo(buffer)
                    assertEquals("Odicto, Gargeya, नमस्ते", buffer.readUtf8())
                }
                if (mode == "ai") {
                    val buffer = okio.Buffer(); requests[1].body!!.writeTo(buffer)
                    val body = buffer.readUtf8()
                    assertFalse(body.contains("Gargeya"))
                    assertFalse(body.contains("नमस्ते"))
                }
            }
        }
        val rejected = DirectVoiceTransport(DirectVoiceConfig("raw", groqKey = "test", vocabularyHints = listOf("x".repeat(225))), "op", 1, {})
        try { rejected.open(); fail("Oversized prompt accepted") } catch (_: IllegalArgumentException) {} finally { rejected.cancel() }
        assertFalse(DirectVoiceTransport.liveSetup("gemini-3.5-transcribe-live").toString().contains("vocabularyHints"))
    }

    @Test fun spokenLanguageIsIncludedOnlyWhenSelectedForRawAndAi() {
        for (mode in listOf("raw", "ai")) {
            for (language in listOf("", "hi", "en")) {
                val responses = mutableListOf(200 to "{\"text\":\"Hello\"}")
                if (mode == "ai") responses.add(200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}]}")
                val (requests, _) = runRequest(DirectVoiceConfig(mode, groqKey = "test", answerKey = "test", spokenLanguage = language), responses)
                val parts = (requests.first().body as MultipartBody).parts
                val languageParts = parts.filter { it.headers!!["Content-Disposition"]!!.contains("name=\"language\"") }
                assertEquals(if (language.isEmpty()) 0 else 1, languageParts.size)
                if (language.isNotEmpty()) {
                    val buffer = okio.Buffer(); languageParts.single().body.writeTo(buffer)
                    assertEquals(language, buffer.readUtf8())
                }
            }
        }
    }

    @Test fun rawCallsOnlyGroqAndKeepsEditorIdentity() {
        val (requests, events) = runRequest(DirectVoiceConfig("raw", groqKey = "groq-test"), listOf(200 to "{\"text\":\"Hello world\"}"))
        assertEquals(1, requests.size)
        assertEquals("api.groq.com", requests[0].url.host)
        assertEquals("Bearer groq-test", requests[0].header("Authorization"))
        assertEquals(17, events.last().getInt("editorSession"))
        assertEquals("Hello world", events.last().getString("text"))
        assertEquals(listOf("ready", "final", "result"), events.map { it.getString("type") })
    }
    @Test fun aiUsesGroqThenGeminiWithSeparateKeys() {
        val (requests, events) = runRequest(DirectVoiceConfig("ai", groqKey = "groq-test", answerKey = "gemini-test"),
            listOf(200 to "{\"text\":\"Write a greeting\"}", 200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Happy birthday!\"}]}}]}"))
        assertEquals(listOf("api.groq.com", "generativelanguage.googleapis.com"), requests.map { it.url.host })
        assertEquals("gemini-test", requests[1].header("x-goog-api-key"))
        assertNull(requests[1].header("Authorization"))
        assertEquals("Happy birthday!", events.last().getString("text"))
        assertEquals("the user sees the answer step start", listOf("ready", "final", "processing", "result"), events.map { it.getString("type") })
    }
    @Test fun aiUsesOpenRouterAndDoesNotInsertQuestionOnFailure() {
        val (requests, events) = runRequest(DirectVoiceConfig("ai", "openrouter", "test/model", groqKey = "groq-test", answerKey = "router-test"),
            listOf(200 to "{\"text\":\"Write a greeting\"}", 429 to "{}"))
        assertEquals("openrouter.ai", requests[1].url.host)
        assertEquals("Bearer router-test", requests[1].header("Authorization"))
        val bodyBuffer = okio.Buffer(); requests[1].body!!.writeTo(bodyBuffer)
        val body = JSONObject(bodyBuffer.readUtf8())
        assertEquals("latency", body.getJSONObject("provider").getString("sort"))
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        assertTrue(body.getJSONObject("reasoning").getBoolean("exclude"))
        assertTrue(events.last().getString("message").contains("quota"))
        assertFalse(events.any { it.optString("type") == "result" })
        assertTrue(events.any { it.optString("type") == "final" })
    }
    @Test fun geminiFlashAndProThinkLowWhileFlashLiteAndOlderModelsKeepTheirDefault() {
        val reply = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}]}"
        for ((model, level) in listOf("gemini-3.7-flash" to "low", "gemini-3.1-pro-preview" to "low", "" to "low", "gemini-4-carbon" to "low",
                "gemini-4-neon" to "low", "gemini-3.5-flash-lite" to null, "gemini-4-flash-lite" to null, "gemini-2.5-flash" to null)) {
            val (requests, _) = runRequest(DirectVoiceConfig("ai", "gemini", model, groqKey = "test", answerKey = "test"),
                listOf(200 to "{\"text\":\"Say hi\"}", 200 to reply))
            val buffer = okio.Buffer(); requests[1].body!!.writeTo(buffer)
            if (model.isEmpty()) assertTrue("blank uses the free-tier Flash", requests[1].url.encodedPath.endsWith("/models/gemini-3.8-flash:generateContent"))
            val config = JSONObject(buffer.readUtf8()).getJSONObject("generationConfig")
            assertEquals("model '$model'", level, config.optJSONObject("thinkingConfig")?.getString("thinkingLevel"))
            assertEquals(2048, config.getInt("maxOutputTokens"))
        }
    }
    @Test fun freeAndRetiredOpenRouterSlugsUseGemmaFourWithoutReasoning() {
        for (chosen in listOf("openrouter/free", "poolside/laguna-xs-2.1", "poolside/laguna-xs-2.1:free")) {
            val (requests, _) = runRequest(DirectVoiceConfig("ai", "openrouter", chosen, groqKey = "test", answerKey = "test"),
                listOf(200 to "{\"text\":\"Say hi\"}", 200 to "{\"choices\":[{\"message\":{\"content\":\"Hi\"}}]}"))
            val buffer = okio.Buffer(); requests[1].body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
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
    @Test fun cancelledAudioNeverReachesProvider() {
        val client = OkHttpClient.Builder().addInterceptor { throw AssertionError("Cancelled audio was sent") }.build()
        val events = mutableListOf<JSONObject>()
        val transport = DirectVoiceTransport(DirectVoiceConfig("raw", groqKey = "test"), "op", 1, { events.add(it) }, client)
        transport.open(); transport.sendAudio(ByteArray(3200), 3200); transport.cancel(); transport.finish()
        assertEquals(1, events.size)
    }
    @Test fun missingKeysFailBeforeRecordingAndLiveUsesTranscriptionSetup() {
        val transport = DirectVoiceTransport(DirectVoiceConfig("raw"), "op", 1, {})
        try { transport.open(); fail("Missing key accepted") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("Groq")) } finally { transport.cancel() }
        val setup = DirectVoiceTransport.liveSetup("gemini-3.5-transcribe-live").getJSONObject("setup")
        assertEquals("models/gemini-3.5-transcribe-live", setup.getString("model"))
        assertEquals("SMART", setup.getJSONObject("inputAudioTranscription").getString("mode"))
        assertTrue(setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getBoolean("disabled"))
    }

    // ---- Groq request shape, formatting pass, Hinglish, warm-up ----

    private fun formPart(request: Request, name: String): String? {
        val part = (request.body as MultipartBody).parts.firstOrNull { it.headers!!["Content-Disposition"]!!.contains("name=\"$name\"") } ?: return null
        val buffer = okio.Buffer(); part.body.writeTo(buffer); return buffer.readUtf8()
    }
    private fun jsonBody(request: Request): JSONObject { val buffer = okio.Buffer(); request.body!!.writeTo(buffer); return JSONObject(buffer.readUtf8()) }
    private fun groqChat(content: String, finish: String = "stop") =
        JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("finish_reason", finish).put("message", JSONObject().put("content", content)))).toString()

    @Test fun groqTranscriptionAlwaysDecodesGreedily() {
        for (mode in listOf("raw", "ai")) {
            val responses = mutableListOf(200 to "{\"text\":\"Hello\"}")
            if (mode == "ai") responses.add(200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}]}")
            val (requests, _) = runRequest(DirectVoiceConfig(mode, groqKey = "test", answerKey = "test"), responses)
            assertEquals("0", formPart(requests.first(), "temperature"))
            assertEquals("the full free-tier Whisper, not the pruned turbo", "whisper-large-v3", formPart(requests.first(), "model"))
        }
    }

    @Test fun rawFormattingUsesGptOss120bWithLowReasoningOverTheSameKey() {
        val timeouts = mutableListOf<Long>()
        val requests = mutableListOf<Request>()
        val events = mutableListOf<JSONObject>()
        val replies = listOf("{\"text\":\"hello how are you doing today\"}", groqChat("Hello, how are you doing today?"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request()); timeouts.add(chain.call().timeout().timeoutNanos())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(200).message("ok")
                .body(replies[requests.lastIndex].toResponseBody("application/json".toMediaType())).build()
        }.build()
        val logs = mutableListOf<String>()
        val transport = DirectVoiceTransport(DirectVoiceConfig("raw", groqKey = "groq-test", groqSmartPunctuation = true), "op", 3, { events.add(it) }, client, log = { logs.add(it) })
        transport.open(); transport.sendAudio(ByteArray(3200), 3200); transport.finish(); transport.cancel()
        assertEquals(2, requests.size)
        val chat = requests[1]
        assertEquals("https://api.groq.com/openai/v1/chat/completions", chat.url.toString())
        assertEquals("Bearer groq-test", chat.header("Authorization"))
        assertEquals(5_500L, DirectVoiceTransport.FORMAT_TIMEOUT_MS)
        assertEquals("a hard 5.5-second cap", TimeUnit.MILLISECONDS.toNanos(DirectVoiceTransport.FORMAT_TIMEOUT_MS), timeouts[1])
        val body = jsonBody(chat)
        assertEquals("openai/gpt-oss-120b", body.getString("model"))
        assertEquals("low", body.getString("reasoning_effort"))
        assertEquals(0, body.getInt("temperature"))
        assertEquals("room for reasoning plus the text", 1024, body.getInt("max_tokens"))
        val system = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertEquals(DirectVoiceTransport.FORMAT_PROMPT, system)
        assertTrue(body.getJSONArray("messages").getJSONObject(1).getString("content").contains("hello how are you doing today"))
        assertEquals(listOf("ready", "final", "result"), events.map { it.getString("type") })
        assertEquals("Hello, how are you doing today?", events.last().getString("text"))
        assertEquals("history keeps what Whisper heard", "hello how are you doing today", events.last().getString("transcript"))
        val punctuate = logs.single { it.startsWith("punctuate ") }
        assertTrue(punctuate, punctuate.endsWith("outcome=ok"))
        assertFalse("the log never carries the words", logs.any { it.contains("hello") || it.contains("Hello") })
    }

    @Test fun formatMaxTokensLeavesReasoningHeadroomWithinTheCap() {
        assertEquals(1024, DirectVoiceTransport.formatMaxTokens("hi"))
        assertEquals(1024, DirectVoiceTransport.formatMaxTokens("x".repeat(256)))
        assertEquals(1112, DirectVoiceTransport.formatMaxTokens("x".repeat(300)))
        assertEquals(2048, DirectVoiceTransport.formatMaxTokens("x".repeat(5_000)))
    }

    @Test fun anyFormattingProblemFallsBackToTheWhisperTranscript() {
        val heard = "so the plan is we ship on monday"
        val long = "x".repeat(heard.length * 2 + 41)
        // Each case: the reply, and the outcome the content-free debug log must name.
        val cases = listOf(
            "server error" to ((500 to "{}") to "http_500"),
            "retired model" to ((404 to "{}") to "http_404"),
            "rate limit" to ((429 to "{}") to "http_429"),
            "bad request" to ((400 to "{}") to "http_400"),
            "timeout" to ((TIMEOUT to "") to "InterruptedIOException"),
            "truncated" to ((200 to groqChat("So the plan is we ship", finish = "length")) to "truncated"),
            "blank" to ((200 to groqChat("   ")) to "empty"),
            "hallucinated length" to ((200 to groqChat(long)) to "unfaithful"),
            "an answer instead of the words" to ((200 to groqChat("Sounds great! Monday works for everyone.")) to "unfaithful"),
            "not JSON" to ((200 to "<html>") to "JSONException"),
        )
        for ((name, case) in cases) {
            val (reply, outcome) = case
            val logs = mutableListOf<String>()
            val (requests, events) = runRequest(DirectVoiceConfig("raw", groqKey = "test", groqSmartPunctuation = true), listOf(200 to "{\"text\":\"$heard\"}", reply), logs)
            assertEquals("$name: one formatting call, never retried or cascaded", 2, requests.size)
            assertFalse(name, events.any { it.optString("type") == "error" })
            assertEquals(name, heard, events.last().getString("text"))
            assertEquals(name, "result", events.last().getString("type"))
            val punctuate = logs.single { it.startsWith("punctuate ") }
            assertTrue("$name: $punctuate", punctuate.endsWith("outcome=$outcome"))
            assertFalse("$name: the log never carries the words", logs.any { it.contains("plan") || it.contains("monday") })
        }
    }

    @Test fun formattingIsSkippedWhenOffOrForASingleWord() {
        val (off, _) = runRequest(DirectVoiceConfig("raw", groqKey = "test", groqSmartPunctuation = false), listOf(200 to "{\"text\":\"hello there friend\"}"))
        assertEquals(1, off.size)
        val (single, events) = runRequest(DirectVoiceConfig("raw", groqKey = "test", groqSmartPunctuation = true), listOf(200 to "{\"text\":\"Hello.\"}"))
        assertEquals(1, single.size)
        assertEquals("Hello.", events.last().getString("text"))
        val (ai, _) = runRequest(DirectVoiceConfig("ai", groqKey = "test", answerKey = "test", groqSmartPunctuation = true),
            listOf(200 to "{\"text\":\"write a greeting please\"}", 200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}]}"))
        assertEquals("AI mode never runs the formatting pass", listOf("api.groq.com", "generativelanguage.googleapis.com"), ai.map { it.url.host })
        assertTrue(DirectVoiceTransport.worthFormatting("मैं", hinglish = true))
        assertFalse(DirectVoiceTransport.worthFormatting("मैं", hinglish = false))
    }

    @Test fun hinglishRawKeepsHindiLanguageSendsNoEnglishPromptAndNeverReturnsDevanagari() {
        val (requests, events) = runRequest(DirectVoiceConfig("raw", groqKey = "test", spokenLanguage = "hi", hinglishOutput = true),
            listOf(200 to "{\"text\":\"मैं ठीक हूँ, और तुम?\"}"))
        assertEquals("language=hi keeps Whisper transcribing Hindi, never translating it", "hi", formPart(requests.single(), "language"))
        assertNull("no English style sentence in Whisper's prompt", formPart(requests.single(), "prompt"))
        assertEquals("Main theek hoon, aur tum?", events.last().getString("text"))
        assertEquals("Main theek hoon, aur tum?", events.first { it.getString("type") == "final" }.getString("text"))
        val (english, _) = runRequest(DirectVoiceConfig("raw", groqKey = "test", spokenLanguage = "en", hinglishOutput = true), listOf(200 to "{\"text\":\"Hi\"}"))
        assertNull("language=en would translate Hindi speech into English", formPart(english.single(), "language"))
        assertNull(formPart(english.single(), "prompt"))
        val (vocabulary, _) = runRequest(DirectVoiceConfig("raw", groqKey = "test", hinglishOutput = true, vocabularyHints = listOf("Odicto")), listOf(200 to "{\"text\":\"Hi\"}"))
        assertEquals("only the user's vocabulary is sent", "Odicto", formPart(vocabulary.single(), "prompt"))
        val (plain, _) = runRequest(DirectVoiceConfig("raw", groqKey = "test", spokenLanguage = "en"), listOf(200 to "{\"text\":\"Hi\"}"))
        assertEquals("without Hinglish the chosen language is sent", "en", formPart(plain.single(), "language"))
    }

    @Test fun hinglishFormattingAsksForLatinAndStillTransliteratesWhatComesBack() {
        val (requests, events) = runRequest(DirectVoiceConfig("raw", groqKey = "test", hinglishOutput = true, groqSmartPunctuation = true),
            listOf(200 to "{\"text\":\"मुझे यह meeting कल चाहिए\"}", 200 to groqChat("मुझे यह meeting कल चाहिए।")))
        val system = jsonBody(requests[1]).getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(system.endsWith(DirectVoiceTransport.FORMAT_HINGLISH_RULE))
        assertTrue(DirectVoiceTransport.FORMAT_HINGLISH_RULE.contains("NEVER translate"))
        assertEquals("Mujhe yeh meeting kal chahiye.", events.last().getString("text"))
        val (_, romanized) = runRequest(DirectVoiceConfig("raw", groqKey = "test", hinglishOutput = true, groqSmartPunctuation = true),
            listOf(200 to "{\"text\":\"मुझे यह meeting कल चाहिए\"}", 200 to groqChat("Mujhe yeh meeting kal chahiye.")))
        assertEquals("a Hinglish reply from the model is used", "Mujhe yeh meeting kal chahiye.", romanized.last().getString("text"))
        val (_, translated) = runRequest(DirectVoiceConfig("raw", groqKey = "test", hinglishOutput = true, groqSmartPunctuation = true),
            listOf(200 to "{\"text\":\"मुझे यह meeting कल चाहिए\"}", 200 to groqChat("I need this meeting tomorrow.")))
        assertEquals("an English translation fails the guard", "Mujhe yeh meeting kal chahiye", translated.last().getString("text"))
        val (_, fallback) = runRequest(DirectVoiceConfig("raw", groqKey = "test", hinglishOutput = true, groqSmartPunctuation = true),
            listOf(200 to "{\"text\":\"मुझे यह meeting कल चाहिए\"}", 500 to "{}"))
        assertEquals("the fallback is transliterated too", "Mujhe yeh meeting kal chahiye", fallback.last().getString("text"))
    }

    @Test fun whisperPromptIsOnlyTheVocabularyAndHinglishNeverForcesEnglish() {
        assertEquals("", DirectVoiceTransport.whisperPrompt(emptyList()))
        assertEquals("Odicto, Gargeya", DirectVoiceTransport.whisperPrompt(listOf("Odicto", "Gargeya")))
        for (hints in listOf(emptyList(), listOf("नमस्ते", "Odicto"), listOf("y".repeat(150))))
            assertTrue(DirectVoiceTransport.whisperPrompt(hints).toByteArray(Charsets.UTF_8).size <= 224)
        assertNull(DirectVoiceTransport.whisperLanguage("", true))
        assertNull(DirectVoiceTransport.whisperLanguage("", false))
        assertEquals("hi", DirectVoiceTransport.whisperLanguage("hi", true))
        assertEquals("hi", DirectVoiceTransport.whisperLanguage("hi", false))
        assertNull(DirectVoiceTransport.whisperLanguage("en", true))
        assertEquals("en", DirectVoiceTransport.whisperLanguage("en", false))
    }

    @Test fun formatPromptForbidsDashesAndCleanFormattedStripsStrayEmAndEnDashes() {
        assertTrue(DirectVoiceTransport.FORMAT_PROMPT.contains("em-dashes"))
        assertTrue(DirectVoiceTransport.FORMAT_PROMPT.contains("en-dashes"))
        assertEquals("First thought, second thought.", DirectVoiceTransport.cleanFormatted("First thought — second thought."))
        assertEquals("First thought, second thought.", DirectVoiceTransport.cleanFormatted("First thought—second thought."))
        assertEquals("Expect 10-20 minutes, maybe less.", DirectVoiceTransport.cleanFormatted("Expect 10–20 minutes – maybe less."))
    }

    @Test fun hinglishAiModeAddsTheRuleButSendsTheOriginalWordsToTheAnswerModel() {
        for (provider in listOf("gemini", "openrouter")) {
            val reply = if (provider == "gemini") "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Theek hai\"}]}}]}"
                else "{\"choices\":[{\"message\":{\"content\":\"Theek hai\"}}]}"
            val (requests, events) = runRequest(DirectVoiceConfig("ai", provider, "test-model", groqKey = "test", answerKey = "test", hinglishOutput = true),
                listOf(200 to "{\"text\":\"एक जवाब लिखो\"}", 200 to reply))
            val body = jsonBody(requests[1])
            val system = if (provider == "gemini") body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(0).getString("content")
            val user = if (provider == "gemini") body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                else body.getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(system.endsWith(DirectVoiceTransport.HINGLISH_ANSWER_RULE))
            assertEquals("एक जवाब लिखो", user)
            assertFalse(HinglishTransliterator.containsDevanagari(events.first { it.getString("type") == "final" }.getString("text")))
            assertEquals("Theek hai", events.last().getString("text"))
        }
        val (requests, _) = runRequest(DirectVoiceConfig("ai", groqKey = "test", answerKey = "test"),
            listOf(200 to "{\"text\":\"Write\"}", 200 to "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}]}"))
        assertFalse(jsonBody(requests[1]).toString().contains("Hinglish"))
    }

    @Test fun geminiLiveSendsVocabularyAndKeepsLanguageCodesAutomatic() {
        val transcription = DirectVoiceTransport.liveSetup("gemini-3.5-transcribe-live", listOf("Odicto", " Gargeya ", "odicto"))
            .getJSONObject("setup").getJSONObject("inputAudioTranscription")
        assertEquals("SMART", transcription.getString("mode"))
        assertEquals(0, transcription.getJSONArray("languageCodes").length())
        assertEquals(listOf("Odicto", "Gargeya"), (0 until transcription.getJSONArray("customVocabulary").length()).map { transcription.getJSONArray("customVocabulary").getString(it) })
        assertFalse(DirectVoiceTransport.liveSetup("gemini-3.5-transcribe-live").getJSONObject("setup").getJSONObject("inputAudioTranscription").has("customVocabulary"))
        val sent = mutableListOf<String>()
        lateinit var listener: WebSocketListener
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String): Boolean { sent.add(text); return true }
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test", vocabularyHints = listOf("Odicto")), "op", 1, {},
            socketFactory = WebSocket.Factory { request, callback -> listener = callback; ws })
        try {
            transport.open()
            listener.onOpen(ws, Response.Builder().request(ws.request()).protocol(Protocol.HTTP_1_1).code(101).message("test").build())
            assertTrue(JSONObject(sent.first()).getJSONObject("setup").getJSONObject("inputAudioTranscription").getJSONArray("customVocabulary").toString().contains("Odicto"))
        } finally { transport.cancel() }
    }

    @Test fun hinglishGeminiLiveTransliteratesInterimAndFinalAsOneText() {
        val events = mutableListOf<JSONObject>()
        lateinit var listener: WebSocketListener
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val transport = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test", hinglishOutput = true), "op", 1, { events.add(it) },
            socketFactory = WebSocket.Factory { _, callback -> listener = callback; ws })
        try {
            transport.open()
            listener.onMessage(ws, "{\"setupComplete\":{}}")
            listener.onMessage(ws, "{\"serverContent\":{\"interimInputTranscription\":{\"text\":\"मैं ठीक\"}}}")
            assertEquals("Main theek", events.last().getString("text"))
            listener.onMessage(ws, "{\"serverContent\":{\"inputTranscription\":{\"text\":\"मैं ठीक हूँ\"}}}")
            assertEquals("Main theek hoon", events.last().getString("text"))
            listener.onMessage(ws, "{\"serverContent\":{\"interimInputTranscription\":{\"text\":\"और तुम\"}}}")
            assertEquals("a continuing segment is not capitalized", "aur tum", events.last().getString("text"))
            listener.onMessage(ws, "{\"serverContent\":{\"inputTranscription\":{\"text\":\"और तुम?\"}}}")
            transport.finish()
            listener.onMessage(ws, "{\"serverContent\":{\"turnComplete\":true}}")
            assertEquals("result", events.last().getString("type"))
            assertEquals("Main theek hoon aur tum?", events.last().getString("text"))
            assertFalse(events.any { HinglishTransliterator.containsDevanagari(it.optString("text")) })
        } finally { transport.cancel() }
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

    @Test fun startingARecordingWarmsOnlyTheProvidersThatModeWillCall() {
        val cases = listOf(
            DirectVoiceConfig("raw", groqKey = "test") to listOf(ConnectionPrewarmer.GROQ),
            DirectVoiceConfig("ai", groqKey = "test", answerKey = "test") to listOf(ConnectionPrewarmer.GROQ, ConnectionPrewarmer.GEMINI),
            DirectVoiceConfig("ai", "openrouter", "m", groqKey = "test", answerKey = "test") to listOf(ConnectionPrewarmer.GROQ, ConnectionPrewarmer.OPENROUTER),
        )
        for ((config, expected) in cases) {
            val warmed = mutableListOf<List<String>>()
            val transport = DirectVoiceTransport(config, "op", 1, {}, OkHttpClient(), prewarm = { warmed.add(it) })
            transport.open(); transport.cancel()
            assertEquals(config.mode + "/" + config.provider, listOf(expected), warmed)
        }
        val warmed = mutableListOf<List<String>>()
        val invalid = DirectVoiceTransport(DirectVoiceConfig("raw"), "op", 1, {}, OkHttpClient(), prewarm = { warmed.add(it) })
        try { invalid.open(); fail("Missing key accepted") } catch (_: VoiceConfigurationException) {} finally { invalid.cancel() }
        val ws = object : WebSocket {
            override fun request() = Request.Builder().url("https://generativelanguage.googleapis.com/").build()
            override fun queueSize() = 0L
            override fun send(text: String) = true
            override fun send(bytes: okio.ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() {}
        }
        val live = DirectVoiceTransport(DirectVoiceConfig("live", liveKey = "test"), "op", 1, {}, OkHttpClient(), WebSocket.Factory { _, _ -> ws }, prewarm = { warmed.add(it) })
        live.open(); live.cancel()
        assertTrue("no warm-up for a rejected config or Live (its socket opens at once)", warmed.isEmpty())
        val throwing = DirectVoiceTransport(DirectVoiceConfig("raw", groqKey = "test"), "op", 1, {}, OkHttpClient(), prewarm = { throw IllegalStateException() })
        throwing.open(); throwing.cancel()
    }

    @Test fun faithfulnessGuardAcceptsFormattingAndRejectsAnswers() {
        assertTrue(DirectVoiceTransport.faithful("um so i i think we should go", "So I think we should go."))
        assertTrue(DirectVoiceTransport.faithful("hi", "Hi."))
        assertTrue(DirectVoiceTransport.faithful("what's up", "What's up?"))
        assertFalse("2-word conversational answer is rejected", DirectVoiceTransport.faithful("what's up", "Not much, how about you?"))
        assertFalse(DirectVoiceTransport.faithful("what is the capital of france", "Paris is the capital."))
        assertFalse(DirectVoiceTransport.faithful("hello there", "hello there " + "and more ".repeat(10)))
        assertTrue("Devanagari words may come back in Latin", DirectVoiceTransport.faithful("मुझे यह meeting कल चाहिए", "Mujhe yeh meeting kal chahiye."))
        assertTrue("natural Hinglish spelling variations pass", DirectVoiceTransport.faithful("मैं कल आऊंगा", "Main kal aaunga."))
        assertFalse("English translation of Hindi is rejected", DirectVoiceTransport.faithful("मैं कल आऊंगा", "I will come tomorrow."))
        assertFalse("chatbot reply to Hindi is rejected", DirectVoiceTransport.faithful("क्या हाल है", "I am doing great, thank you!"))
        assertEquals("Hello.", DirectVoiceTransport.cleanFormatted("<transcript>\n\"Hello.\"\n</transcript>"))
    }

    private companion object { const val TIMEOUT = -1 }
}
