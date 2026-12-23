package app.odicto.mobile

import app.odicto.mobile.network.*
import app.odicto.mobile.storage.SpeechProvider
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Raw and AI with Groq chosen as the speech provider: Whisper for the words, and in Raw one formatting request. */
class GroqSpeechTest {
    private class Run(val requests: List<Request>, val events: List<JSONObject>, val logs: List<String>, val warmed: List<List<String>>) {
        fun types() = events.map { it.getString("type") }
        fun of(type: String) = events.filter { it.getString("type") == type }
        fun hosts() = requests.map { it.url.host }
    }

    private fun run(config: DirectVoiceConfig, vararg replies: Reply): Run = run(config, FakeApi(*replies))

    private fun run(config: DirectVoiceConfig, api: FakeApi): Run {
        val events: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
        val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val warmed: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())
        val transport = DirectVoiceTransport(config, "operation", 17, { events.add(it) }, api.client, null, { logs.add(it) }, { warmed.add(it) },
            { _ -> }, { it() }, { _, _ -> })
        transport.open()
        assertEquals("ready", events.first().getString("type"))
        assertTrue(transport.sendAudio(noisePcm(3200), 3200))
        transport.finish()
        transport.cancel()
        return Run(api.seen.map { it.request }, events.toList(), logs.toList(), warmed.toList())
    }

    private fun groq(mode: String = "raw", provider: String = "gemini", model: String = "", language: String = "", hinglish: Boolean = false,
                     vocabulary: List<String> = emptyList()) =
        DirectVoiceConfig(mode, provider, model, speechProvider = SpeechProvider.GROQ, speechKey = "groq-key", answerKey = "answer-key",
            spokenLanguage = language, hinglishOutput = hinglish, vocabularyHints = vocabulary)

    private fun heard(text: String) = Reply.Http(200, JSONObject().put("text", text).toString())
    private fun chat(content: String, finish: String = "stop") = Reply.Http(200, JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("finish_reason", finish).put("message", JSONObject().put("content", content)))).toString())
    private val geminiAnswer = Reply.Http(200, candidates("revised"))

    private fun part(request: Request, name: String): MultipartBody.Part? =
        (request.body as MultipartBody).parts.firstOrNull { it.headers!!["Content-Disposition"]!!.contains("name=\"$name\"") }
    private fun field(request: Request, name: String): String? = part(request, name)?.let { okio.Buffer().also { b -> it.body.writeTo(b) }.readUtf8() }
    private fun json(request: Request) = JSONObject(okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8())

    @Test fun rawSendsOneFlacFileToWhisperWithTheGroqKeyAndNothingToGoogle() {
        // The server reads the file while the request is open: the recording is zeroed when the answer is back.
        var flac = ByteArray(0)
        val r = run(groq(), FakeApi { _, seen ->
            flac = okio.Buffer().also { part(seen.request, "file")!!.body.writeTo(it) }.readByteArray()
            heard("Hello.")
        })
        val request = r.requests.single()
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", request.url.toString())
        assertEquals("Bearer groq-key", request.header("Authorization"))
        assertNull(request.header("x-goog-api-key"))
        assertEquals("whisper-large-v3", field(request, "model"))
        assertEquals("greedy decoding", "0", field(request, "temperature"))
        val file = part(request, "file")!!
        assertTrue(file.headers!!["Content-Disposition"]!!.contains("filename=\"recording.flac\""))
        assertEquals("audio/flac", file.body.contentType().toString())
        assertEquals("fLaC", String(flac, 0, 4, Charsets.US_ASCII))
        assertTrue("the recording is zeroed after the answer", okio.Buffer().also { file.body.writeTo(it) }.readByteArray().all { it == 0.toByte() })
        assertEquals("3200 bytes of 16-bit PCM are 1600 samples", 1600L, streamInfo(flac).third)
        assertEquals(listOf("ready", "final", "result"), r.types())
        val result = r.of("result").single()
        assertEquals(17, result.getInt("editorSession"))
        assertEquals("operation", result.getString("operationId"))
        assertEquals("Hello.", result.getString("text"))
    }

    @Test fun rawFormatsTheWhisperWordsOnceOnGroqAndKeepsThemAsTheTranscript() {
        val r = run(groq(), heard("hello how are you doing today"), chat("Hello, how are you doing today?"))
        assertEquals(listOf("api.groq.com", "api.groq.com"), r.hosts())
        val format = r.requests[1]
        assertEquals("https://api.groq.com/openai/v1/chat/completions", format.url.toString())
        assertEquals("Bearer groq-key", format.header("Authorization"))
        val body = json(format)
        assertEquals("openai/gpt-oss-120b", body.getString("model"))
        assertEquals("low", body.getString("reasoning_effort"))
        assertEquals(0, body.getInt("temperature"))
        assertEquals(1024, body.getInt("max_tokens"))
        assertEquals(GroqTranscriber.FORMAT_PROMPT, body.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertTrue(body.getJSONArray("messages").getJSONObject(1).getString("content").contains("hello how are you doing today"))
        assertEquals(listOf("ready", "final", "result"), r.types())
        assertEquals("Hello, how are you doing today?", r.of("result").single().getString("text"))
        assertEquals("history keeps what Whisper heard", "hello how are you doing today", r.of("result").single().getString("transcript"))
        assertTrue(r.logs.single { it.startsWith("punctuate ") }.endsWith("outcome=ok"))
        assertFalse("the log never carries the words", r.logs.any { it.contains("hello", ignoreCase = true) })
    }

    @Test fun theFormattingRequestHasAHardTimeLimit() {
        val timeouts = mutableListOf<Long>()
        val replies = listOf("{\"text\":\"hello how are you\"}", "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Hello, how are you?\"}}]}")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val index = synchronized(timeouts) { timeouts.add(chain.call().timeout().timeoutNanos()); timeouts.size - 1 }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(200).message("ok")
                .body(replies[index].toResponseBody("application/json".toMediaType())).build()
        }.build()
        val transport = DirectVoiceTransport(groq(), "op", 3, {}, client)
        transport.open(); transport.sendAudio(noisePcm(3200), 3200); transport.finish(); transport.cancel()
        assertEquals(5_500L, GroqTranscriber.FORMAT_TIMEOUT_MS)
        assertEquals(TimeUnit.MILLISECONDS.toNanos(GroqTranscriber.FORMAT_TIMEOUT_MS), timeouts[1])
    }

    @Test fun anyFormattingProblemKeepsTheWhisperWordsWithoutAnErrorOrARepeat() {
        val words = "so the plan is we ship on monday"
        val cases = listOf(
            "server error" to (Reply.Http(500) to "http_500"),
            "retired model" to (Reply.Http(404) to "http_404"),
            "rate limit" to (Reply.Http(429) to "http_429"),
            "timeout" to (Reply.Fail(java.io.InterruptedIOException("timeout")) to "InterruptedIOException"),
            "truncated" to (chat("So the plan is we ship", finish = "length") to "truncated"),
            "blank" to (chat("   ") to "empty"),
            "too long" to (chat("x".repeat(words.length * 2 + 41)) to "changed"),
            "an answer instead of the words" to (chat("Sounds great! Monday works for everyone.") to "changed"),
            "a changed word" to (chat("So the plan is we ship on Tuesday.") to "changed"),
            "an added word" to (chat("So the plan is that we ship on Monday.") to "changed"),
            "not JSON" to (Reply.Http(200, "<html>") to "JSONException"),
        )
        for ((name, case) in cases) {
            val r = run(groq(), heard(words), case.first)
            assertEquals("$name: one formatting request", 2, r.requests.size)
            assertEquals(name, listOf("ready", "final", "result"), r.types())
            assertEquals(name, words, r.of("result").single().getString("text"))
            val line = r.logs.single { it.startsWith("punctuate ") }
            assertTrue("$name: $line", line.endsWith("outcome=${case.second}"))
            assertFalse("$name: the log never carries the words", r.logs.any { it.contains("plan") || it.contains("monday") })
        }
    }

    @Test fun aSingleWordIsNotFormatted() {
        assertEquals(1, run(groq(), heard("Hello.")).requests.size)
        assertEquals("one Hinglish word is written on the phone", 1, run(groq(hinglish = true), heard("मीटिंग")).requests.size)
        assertFalse(GroqTranscriber.worthFormatting("मैं"))
        assertTrue(GroqTranscriber.worthFormatting("मैं ठीक"))
    }

    @Test fun aiSendsTheWhisperWordsToTheAnswerProviderAndNeverFormats() {
        val r = run(groq("ai"), heard("write a greeting please"), geminiAnswer)
        assertEquals(listOf("api.groq.com", "generativelanguage.googleapis.com"), r.hosts())
        assertEquals("answer-key", r.requests[1].header("x-goog-api-key"))
        assertNull(r.requests[1].header("Authorization"))
        assertEquals(listOf("ready", "final", "processing", "result"), r.types())
        assertEquals("revised", r.of("result").single().getString("text"))
        assertEquals("write a greeting please", r.of("result").single().getString("transcript"))
    }

    @Test fun languageAndVocabularyGoToWhisperOnly() {
        for (language in listOf("", "hi", "en")) {
            val r = run(groq(language = language), heard("Hi"))
            assertEquals(language.ifEmpty { null }, field(r.requests.single(), "language"))
        }
        assertNull("no prompt without vocabulary", field(run(groq(), heard("Hi")).requests.single(), "prompt"))
        val r = run(groq("ai", vocabulary = listOf("Odicto", "Gargeya", "नमस्ते")), heard("Hello"), geminiAnswer)
        assertEquals("Odicto, Gargeya, नमस्ते", field(r.requests[0], "prompt"))
        val answer = okio.Buffer().also { r.requests[1].body!!.writeTo(it) }.readUtf8()
        assertFalse(answer.contains("Gargeya"))
    }

    @Test fun hinglishKeepsHindiForWhisperAndNeverReturnsDevanagari() {
        val hindi = run(groq(language = "hi", hinglish = true), heard("मैं ठीक हूँ, और तुम?"), Reply.Http(500))
        assertEquals("language=hi keeps Whisper writing Hindi", "hi", field(hindi.requests[0], "language"))
        for (event in hindi.of("final") + hindi.of("result")) assertFalse(event.toString(), hasDevanagari(event.getString("text")))
        assertNull("language=en would translate Hindi speech", field(run(groq(language = "en", hinglish = true), heard("Hi")).requests.single(), "language"))
        val devanagariReply = run(groq(hinglish = true), heard("मुझे यह meeting कल चाहिए"), chat("मुझे यह meeting कल चाहिए।"))
        assertFalse(hasDevanagari(devanagariReply.of("result").single().getString("text")))
    }

    /** The owner's defect: an English word that the speech model wrote in Devanagari came out as its sound ("miting"). */
    @Test fun hinglishEnglishWordsGetEnglishSpellingOnThePhoneAndGroqCannotRespellThem() {
        val whisper = "मुझे कल मीटिंग का ईमेल भेजना है और फाइल अपलोड करनी है"
        val phone = HinglishTransliterator.toHinglish(whisper)
        for (word in listOf("meeting", "email", "file", "upload")) assertTrue("$word in: $phone", phone.lowercase().split(" ").contains(word))
        assertFalse(hasDevanagari(phone))

        val punctuated = phone.replace(" aur ", ", aur ") + "."
        val good = run(groq(language = "hi", hinglish = true), heard(whisper), chat(punctuated))
        val messages = json(good.requests[1]).getJSONArray("messages")
        assertTrue(messages.getJSONObject(0).getString("content").endsWith(GroqTranscriber.FORMAT_HINGLISH_RULE))
        assertEquals("Groq formats the text the phone wrote, not Devanagari", "<transcript>\n$phone\n</transcript>", messages.getJSONObject(1).getString("content"))
        assertEquals("punctuation and capitals may change", punctuated, good.of("result").single().getString("text"))
        assertEquals(phone, good.of("final").single().getString("text"))

        val replies = mapOf(
            "a word spelled by its sound" to punctuated.replace("meeting", "miting"),
            "another sound spelling" to punctuated.replace("email", "imel"),
            "a corrected Hindi word" to punctuated.replace("Mujhe", "Mujhko"),
            "a translation" to "I have to send the meeting email tomorrow and upload the file.",
            "an added word" to "Ji, $punctuated",
            "a dropped word" to punctuated.replace(" upload", ""),
            "Devanagari" to "$whisper।",
        )
        for ((name, reply) in replies) {
            assertNotEquals(name, punctuated, reply)
            val r = run(groq(language = "hi", hinglish = true), heard(whisper), chat(reply))
            assertEquals("$name: the phone's text is kept", phone, r.of("result").single().getString("text"))
            assertTrue(name, r.logs.single { it.startsWith("punctuate ") }.endsWith("outcome=changed"))
            assertEquals("$name: no error", listOf("ready", "final", "result"), r.types())
        }
        assertEquals("a failed formatting request keeps the phone's text", phone,
            run(groq(language = "hi", hinglish = true), heard(whisper), Reply.Http(503)).of("result").single().getString("text"))

        assertTrue(GroqTranscriber.sameWords("kal meeting hai", "Kal meeting hai."))
        assertTrue("fillers and a stutter may go", GroqTranscriber.sameWords("um kal kal meeting hai", "Kal meeting hai."))
        assertTrue(GroqTranscriber.sameWords("don't worry", "Don't worry."))
        assertFalse(GroqTranscriber.sameWords("kal meeting hai", "Kal miting hai."))
        assertFalse(GroqTranscriber.sameWords("kal meeting hai", "Meeting kal hai."))
        assertFalse(GroqTranscriber.sameWords("", ""))
    }

    @Test fun aMissingGroqKeyIsRefusedBeforeRecording() {
        val transport = DirectVoiceTransport(DirectVoiceConfig("raw", speechProvider = SpeechProvider.GROQ), "op", 1, {})
        try { transport.open(); fail("a missing key was accepted") }
        catch (e: VoiceConfigurationException) { assertEquals("Add your Groq key in Voice settings.", e.message) }
        finally { transport.cancel() }
    }

    @Test fun aRejectedGroqKeyIsOneErrorWithTheProviderMessage() {
        val r = run(groq(), Reply.Http(401))
        assertEquals(listOf("ready", "error"), r.types())
        assertEquals("Groq rejected the API key. Check Voice settings.", r.of("error").single().getString("message"))
        assertEquals(1, r.requests.size)
    }

    @Test fun withoutAConnectionTheRecordingWaitsForItAndIsSentOnce() {
        val r = run(groq(), Reply.Offline, Reply.Offline, heard("Hello"))
        assertEquals(listOf("ready", "notice", "notice", "final", "result"), r.types())
        assertEquals("No connection. Trying again…", r.of("notice").last().getString("text"))
        assertEquals("Hello", r.of("result").single().getString("text"))
        assertEquals("two that never left the phone, and the one that Groq answered", 3, r.requests.size)
    }

    @Test fun withoutAnyConnectionGroqGivesUpAfterAWhileAndSaysWhy() {
        var waited = 0L
        val engine = GroqTranscriber("groq-key", "", false, emptyList(), FakeApi(Reply.Offline).client, FakeApi(Reply.Offline).client,
            pause = { waited += it }, now = { waited * 1_000_000 })
        engine.append(noisePcm(3200), 3200)
        val failure = try { engine.finish(); null } catch (e: ProviderFailure) { e }
        assertEquals("No internet connection. Connect and dictate again.", failure?.message)
        assertTrue("$waited ms", waited in 18_000..25_000)
        assertTrue("the service waits longer than that", engine.finishBudgetMs > waited + GroqTranscriber.requestLimitMs(3200))
    }

    @Test fun aRequestThatGroqMayHaveReceivedIsNotSentAgain() {
        val r = run(groq(), Reply.Fail())
        assertEquals(listOf("ready", "error"), r.types())
        assertEquals(1, r.requests.size)
    }

    @Test fun aBlankWhisperAnswerReportsNoSpeech() {
        val r = run(groq(), heard("  "))
        assertEquals("No speech heard. Try again.", r.of("error").single().getString("message"))
    }

    @Test fun aGroqRecordingWarmsGroqAndAnOpenRouterAnswerWarmsThatToo() {
        assertEquals(listOf(listOf(ConnectionPrewarmer.GROQ)), run(groq(), heard("Hi")).warmed)
        assertEquals(listOf(listOf(ConnectionPrewarmer.GROQ)), run(groq("ai"), heard("Hi"), geminiAnswer).warmed)
        assertEquals(listOf(listOf(ConnectionPrewarmer.GROQ, ConnectionPrewarmer.OPENROUTER)),
            run(groq("ai", "openrouter", "vendor/model"), heard("Hi"), Reply.Http(200, "{\"choices\":[{\"message\":{\"content\":\"revised\"}}]}")).warmed)
    }

    @Test fun cancelStopsAnInFlightGroqRequestWithoutAResultOrAnError() {
        val api = FakeApi(Reply.Hang)
        val events: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
        val transport = DirectVoiceTransport(groq(), "op", 1, { events.add(it) }, api.client)
        transport.open(); transport.sendAudio(noisePcm(3200), 3200)
        val finishing = Thread { transport.finish() }.also { it.start() }
        assertTrue(api.hung.await(5, TimeUnit.SECONDS))
        transport.cancel()
        finishing.join(5_000)
        assertFalse(finishing.isAlive)
        assertEquals(listOf("ready"), events.map { it.getString("type") })
    }

    @Test fun geminiStaysTheProviderWhenNoneIsNamed() {
        val r = run(DirectVoiceConfig("raw", speechKey = "gemini-key"), speech("Hello world"))
        assertEquals(listOf("generativelanguage.googleapis.com"), r.hosts())
        assertTrue(r.warmed.isEmpty())
    }

    @Test fun whisperLanguageTokenLimitAndCleanUpRules() {
        assertNull(GroqTranscriber.whisperLanguage("", true))
        assertEquals("hi", GroqTranscriber.whisperLanguage("hi", true))
        assertNull(GroqTranscriber.whisperLanguage("en", true))
        assertEquals("en", GroqTranscriber.whisperLanguage("en", false))
        assertEquals(1024, GroqTranscriber.formatMaxTokens("hi"))
        assertEquals(1112, GroqTranscriber.formatMaxTokens("x".repeat(300)))
        assertEquals(2048, GroqTranscriber.formatMaxTokens("x".repeat(5_000)))
        assertEquals("First thought, second thought.", GroqTranscriber.cleanFormatted("First thought — second thought."))
        assertEquals("Expect 10-20 minutes, maybe less.", GroqTranscriber.cleanFormatted("Expect 10–20 minutes – maybe less."))
        assertEquals("Hello.", GroqTranscriber.cleanFormatted("<transcript>\n\"Hello.\"\n</transcript>"))
    }

    /** The formatting model may punctuate. It can never change what was said, in any script. */
    @Test fun aFormattingReplyIsUsedOnlyWhenEveryWordAndNumberIsTheSame() {
        val same = GroqTranscriber::sameWords
        assertTrue(same("um so i i think we should go", "So I think we should go."))
        assertTrue(same("what's up", "What's up?"))
        assertTrue(same("first point second point", "First point.\n\nSecond point."))
        assertTrue(same("it costs 1000 dollars", "It costs 1,000 dollars."))
        assertFalse("a changed amount", same("Send 100 to Alice today", "Send 1000 to Alice today."))
        assertFalse("a changed name", same("Send 100 to Alice today", "Send 100 to Alicia today."))
        assertFalse(same("what's up", "Not much, how about you?"))
        assertFalse(same("what is the capital of france", "Paris is the capital."))
        assertFalse(same("hello there", "hello there " + "and more ".repeat(10)))
        assertFalse("a dropped word", same("do not send it", "Do send it."))
        assertTrue("Cyrillic", same("привет как дела", "Привет, как дела?"))
        assertFalse(same("привет как дела", "Привет, как твои дела?"))
        assertTrue("Arabic", same("مرحبا كيف حالك", "مرحبا، كيف حالك؟"))
        assertFalse(same("مرحبا كيف حالك", "مرحبا، كيف الحال؟"))
        assertTrue("Devanagari stays Devanagari without Hinglish", same("मैं कल आऊंगा", "मैं कल आऊंगा।"))
        assertFalse("a translation", same("मैं कल आऊंगा", "I will come tomorrow."))
        assertTrue("a script without spaces", same("今天天气很好我们去公园", "今天天气很好，我们去公园。"))
        assertFalse(same("今天天气很好我们去公园", "今天天气不好，我们去公园。"))
        assertFalse("nothing to compare", same("...", "..."))

        val changed = run(groq(), heard("Send 100 to Alice today"), chat("Send 1000 to Alice today."))
        assertEquals("the Whisper words are inserted", "Send 100 to Alice today", changed.of("result").single().getString("text"))
        assertTrue(changed.logs.single { it.startsWith("punctuate ") }.endsWith("outcome=changed"))
        val russian = run(groq(language = "ru"), heard("привет как дела"), chat("Привет, как твои дела?"))
        assertEquals("привет как дела", russian.of("result").single().getString("text"))
        assertTrue(GroqTranscriber.FORMAT_PROMPT.contains("never add, replace, correct, translate or reorder a word"))
    }

    @Test fun aLongRecordingGetsMoreTimeToUploadAndTheServiceWaitsThatLong() {
        assertEquals(40_000L, GroqTranscriber.requestLimitMs(0))
        assertEquals("30 s of speech", 68_800L, GroqTranscriber.requestLimitMs(30L * 32_000))
        assertTrue("the longest recording gets minutes, not 40 s", GroqTranscriber.requestLimitMs(DirectVoiceTransport.MAX_PCM_BYTES.toLong()) > 300_000L)
        val api = FakeApi(heard("Hello there"), chat("Hello there."))
        val transport = DirectVoiceTransport(groq(), "operation", 17, {}, api.client, null, {}, {}, { _ -> }, { it() }, { _, _ -> })
        transport.open()
        val quiet = transport.finishLimitMs
        val pcm = noisePcm(320_000)
        assertTrue(transport.sendAudio(pcm, pcm.size))
        val loaded = transport.finishLimitMs
        assertEquals("10 s of audio adds the upload time of 10 s of audio", GroqTranscriber.requestLimitMs(320_000) - GroqTranscriber.requestLimitMs(0), loaded - quiet)
        assertTrue(loaded >= GroqTranscriber.requestLimitMs(320_000) + GroqTranscriber.FORMAT_TIMEOUT_MS)
        transport.finish()
        transport.cancel()
    }

    @Test fun aPhoneWithOnlyAGroqKeyKeepsGroqUntilTheUserChooses() {
        assertEquals(SpeechProvider.GEMINI, SpeechProvider.effective("", geminiKey = false, groqKey = false))
        assertEquals(SpeechProvider.GEMINI, SpeechProvider.effective(null, geminiKey = true, groqKey = true))
        assertEquals(SpeechProvider.GEMINI, SpeechProvider.effective("", geminiKey = true, groqKey = false))
        assertEquals("an older user's phone", SpeechProvider.GROQ, SpeechProvider.effective("", geminiKey = false, groqKey = true))
        assertEquals("a choice always wins", SpeechProvider.GEMINI, SpeechProvider.effective("gemini", geminiKey = false, groqKey = true))
        assertEquals(SpeechProvider.GROQ, SpeechProvider.effective("groq", geminiKey = true, groqKey = false))
        assertEquals("an unknown stored value is no choice", SpeechProvider.GEMINI, SpeechProvider.effective("whisper", geminiKey = true, groqKey = true))
        assertEquals("", SpeechProvider.forStored("whisper"))
    }

    @Test fun aRecordingGetsTheProviderOfTheRuleWithItsOwnKeyAndReadsNoKeyItDoesNotNeed() {
        for (stored in listOf(null, "", "whisper", "gemini", "groq")) for (gemini in listOf(null, "", "g-key")) for (groq in listOf(null, "", "q-key")) {
            val read = mutableListOf<String>()
            val (provider, key) = SpeechProvider.resolve(stored) { read.add(it); if (it == "gemini") gemini else groq }
            val case = "stored=$stored gemini=$gemini groq=$groq"
            assertEquals(case, SpeechProvider.effective(stored, !gemini.isNullOrEmpty(), !groq.isNullOrEmpty()), provider)
            assertEquals(case, (if (provider == "groq") groq else gemini).orEmpty(), key)
            assertEquals("each key is read at most once: $case", read.distinct(), read)
            if (stored == "gemini" || stored == "groq") assertEquals("a choice reads only its own key: $case", listOf(stored), read)
        }
    }
}
