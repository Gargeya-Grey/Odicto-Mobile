package app.odicto.mobile.network

import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** `gemini-transcribe-live-1`: one manual activity, buffered audio, reconnect with replay, rescue through `gemini-transcribe-1`. */
class GeminiLiveSessionTest {
    private val busy = "Live is busy. Your words will appear when you finish."
    private val hindi = "आज मौसम बहुत अच्छा है"

    private class Rig(
        hinglish: Boolean = false,
        private val languages: List<String> = listOf("hi-IN"),
        private val vocabulary: List<String> = emptyList(),
        rescue: Array<Reply> = arrayOf(speech("rescued words")),
        /** False keeps blocking work in [queued] so a test can run it by hand. */
        inline: Boolean = true,
    ) {
        val events: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
        val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val sockets = FakeSockets()
        val api = FakeApi(*rescue)
        /** (delay in ms, task) in the order [GeminiLiveSession] asked for them. */
        val delayed: MutableList<Pair<Long, () -> Unit>> = Collections.synchronizedList(mutableListOf())
        val queued: MutableList<() -> Unit> = Collections.synchronizedList(mutableListOf())
        @Volatile var clock = 0L
        val rescuers = AtomicInteger()
        private val all = java.io.ByteArrayOutputStream()
        private var seed = 1L

        val session = GeminiLiveSession("live-key-123", GeminiLiveSession.MODEL, languages, vocabulary, hinglish, "op-1", 7L, sockets,
            { events.add(it) },
            rescuer = { rescuers.incrementAndGet(); GeminiTranscriber("live-key-123", languages, vocabulary, api.client, api.client, pause = {}) },
            log = { logs.add(it) },
            background = { task -> if (inline) task() else queued.add(task) },
            later = { ms, task -> delayed.add(ms to task) },
            now = { clock })

        fun types(): List<String> = events.map { it.getString("type") }
        fun of(type: String): List<JSONObject> = events.filter { it.getString("type") == type }
        fun feed(bytes: Int): Boolean {
            val chunk = noisePcm(bytes, seed++)
            val accepted = session.sendAudio(chunk, bytes)
            if (accepted) all.write(chunk)
            return accepted
        }
        fun pcm(): ByteArray = all.toByteArray()
        /** Open the session and the first socket up to the server's setup acknowledgement. */
        fun streaming(): Rig { session.open(); sockets.ready(); return this }
        /** Runs the oldest waiting timer task with this delay. */
        fun runLater(ms: Long) {
            val index = delayed.indexOfFirst { it.first == ms }
            check(index >= 0) { "no task waits ${ms}ms: ${delayed.map { it.first }}" }
            delayed.removeAt(index).second()
        }
        fun delays(): List<Long> = delayed.map { it.first }
        fun rescueAudio(): ByteArray = api.seen.single().flac()
    }

    private fun assertRescuedAll(rig: Rig) {
        assertEquals("exactly one gemini-transcribe-1 request", 1, rig.api.count)
        assertEquals(1, rig.rescuers.get())
        val request = rig.api.seen[0].request
        assertEquals("/v1beta/models/gemini-transcribe-1:generateContent", request.url.encodedPath)
        assertEquals("live-key-123", request.header("x-goog-api-key"))
        assertArrayEquals("the rescue FLAC holds all the recorded audio", flacOf(rig.pcm()), rig.rescueAudio())
        assertEquals(listOf("final", "result"), rig.types().takeLast(2))
        assertEquals("rescued words", rig.events.last().getString("text"))
    }

    // ---- opening and setup ----

    @Test fun openEmitsReadyAtOnceBeforeAnySocketEventAndOpensTheSocketWithTheKeyHeader() {
        val rig = Rig()
        rig.session.open()
        assertEquals(listOf("ready"), rig.types())
        assertEquals("op-1", rig.events[0].getString("operationId"))
        assertEquals(7L, rig.events[0].getLong("editorSession"))
        assertEquals(1, rig.sockets.sockets.size)
        val request = rig.sockets.sockets[0].request()
        assertEquals("generativelanguage.googleapis.com", request.url.host)
        assertTrue(request.url.encodedPath, request.url.encodedPath.endsWith("GenerativeService.BidiGenerateContent"))
        assertEquals("live-key-123", request.header("x-goog-api-key"))
        assertTrue("nothing is sent before the handshake", rig.sockets.sockets[0].sent.isEmpty())
        rig.session.open()
        assertEquals("a second open() does nothing", 1, rig.sockets.sockets.size)
        assertEquals(1, rig.of("ready").size)
    }

    @Test fun theSetupFrameNamesTheLiveModelManualActivityAndSmartTranscription() {
        val rig = Rig(languages = listOf("hi-IN", "en-IN"), vocabulary = listOf("Odicto", "नमस्ते"))
        rig.session.open(); rig.sockets.open()
        val setup = rig.sockets.sockets[0].sentJson().single().getJSONObject("setup")
        assertEquals("models/gemini-transcribe-live-1", setup.getString("model"))
        assertEquals(listOf("TEXT"), setup.getJSONObject("generationConfig").getJSONArray("responseModalities").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertTrue(setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getBoolean("disabled"))
        val transcription = setup.getJSONObject("inputAudioTranscription")
        assertEquals("SMART", transcription.getString("mode"))
        assertEquals(listOf("hi-IN", "en-IN"), transcription.getJSONArray("languageCodes").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals(listOf("Odicto", "नमस्ते"), transcription.getJSONArray("customVocabulary").let { a -> (0 until a.length()).map { a.getString(it) } })

        val plain = Rig(languages = emptyList())
        plain.session.open(); plain.sockets.open()
        val bare = plain.sockets.sockets[0].sentJson().single().getJSONObject("setup").getJSONObject("inputAudioTranscription")
        assertFalse("no vocabulary, no customVocabulary", bare.has("customVocabulary"))
        assertEquals(0, bare.getJSONArray("languageCodes").length())
        assertFalse(GeminiLiveSession.setup("m").getJSONObject("setup").getJSONObject("inputAudioTranscription").has("customVocabulary"))
    }

    // ---- audio ----

    @Test fun audioBeforeSetupCompleteIsKeptAndSentFromTheFirstByteInHundredMillisecondFrames() {
        val rig = Rig()
        rig.session.open()
        assertTrue(rig.feed(7_000))
        rig.sockets.open()
        assertEquals("nothing before the server accepts the setup", listOf("setup"), rig.sockets.sockets[0].controlNames())
        rig.sockets.setupComplete()
        val socket = rig.sockets.sockets[0]
        assertEquals(listOf("setup", "activityStart"), socket.controlNames())
        assertEquals("activityStart comes before the first audio frame", "activityStart", socket.sentJson()[1].getJSONObject("realtimeInput").keys().next())
        assertEquals(listOf(3_200, 3_200), socket.audioFrames().map { it.size })
        assertTrue(rig.feed(2_600))
        assertEquals("600 + 2600 reach 3200 bytes: one more frame", listOf(3_200, 3_200, 3_200), socket.audioFrames().map { it.size })
        assertTrue(rig.feed(100))
        assertEquals("a remainder waits for more audio or for finish()", 3, socket.audioFrames().size)
        rig.clock = 2_000_000_000
        rig.session.finish()
        assertEquals(listOf(3_200, 3_200, 3_200, 100), socket.audioFrames().map { it.size })
        assertArrayEquals("every byte, once, in order", rig.pcm(), socket.audio())
        assertEquals(listOf("setup", "activityStart", "activityEnd"), socket.controlNames())
        assertEquals("activityEnd is the last frame", "activityEnd", socket.sentJson().last().getJSONObject("realtimeInput").keys().next())
        assertEquals(0, rig.api.count)
    }

    @Test fun sendAudioReturnsTrueWhileRecordingInEveryPhaseAndFalseAfterFinishCancelOrTheLimit() {
        // connecting
        val connecting = Rig()
        assertTrue("before open()", connecting.feed(640))
        connecting.session.open()
        assertTrue(connecting.feed(640))
        // streaming
        connecting.sockets.ready()
        assertTrue(connecting.feed(640))
        // waiting to reconnect
        connecting.sockets.fail()
        assertEquals(listOf(150L), connecting.delays())
        assertTrue("waiting", connecting.feed(640))
        // degraded
        val degraded = Rig().streaming()
        degraded.sockets.closing(1007)
        assertEquals(listOf("notice"), degraded.of("notice").map { it.getString("type") })
        assertTrue("degraded", degraded.feed(640))
        // after finish
        val finished = Rig().streaming()
        assertTrue(finished.feed(6_400))
        finished.session.finish()
        assertFalse("after finish()", finished.session.sendAudio(ByteArray(2), 2))
        // after cancel
        val cancelled = Rig().streaming()
        cancelled.session.cancel()
        assertFalse("after cancel()", cancelled.session.sendAudio(ByteArray(2), 2))
        // past the recording limit
        val limit = Rig()
        limit.session.open()
        val max = DirectVoiceTransport.MAX_PCM_BYTES
        assertFalse(limit.session.sendAudio(ByteArray(max + 2), max + 2))
        assertTrue(limit.session.sendAudio(ByteArray(max), max))
        assertFalse(limit.session.sendAudio(ByteArray(2), 2))
    }

    @Test fun aNegativeOrOversizedCountIsRefused() {
        val rig = Rig().streaming()
        assertFalse(rig.session.sendAudio(ByteArray(10), 11))
        assertFalse(rig.session.sendAudio(ByteArray(10), -1))
    }

    // ---- interim ----

    @Test fun interimTextIsTrimmedAndTheSameTextIsEmittedOnce() {
        val rig = Rig().streaming()
        rig.sockets.interim("  Hello there ")
        rig.sockets.interim("Hello there")
        rig.sockets.interim("Hello there friend")
        assertEquals(listOf("ready", "interim", "interim"), rig.types())
        assertEquals("Hello there", rig.events[1].getString("text"))
        assertEquals("Hello there friend", rig.events[2].getString("text"))
    }

    // ---- healthy finish ----

    @Test fun healthyFinishSendsActivityEndThenOneFinalAndOneResultAndClosesTheSocketNormally() {
        val rig = Rig().streaming()
        assertTrue(rig.feed(6_400))
        rig.session.finish()
        assertEquals("activityEnd", rig.sockets.sockets[0].sentJson().last().getJSONObject("realtimeInput").keys().next())
        assertEquals(listOf("ready"), rig.types())
        rig.sockets.finalText("  Hello there friend. ", turnDone = true)
        assertEquals(listOf("ready", "final", "result"), rig.types())
        assertEquals("Hello there friend.", rig.of("final").single().getString("text"))
        val result = rig.of("result").single()
        assertEquals("Hello there friend.", result.getString("text"))
        assertEquals("Hello there friend.", result.getString("transcript"))
        assertEquals("op-1", result.getString("operationId"))
        assertEquals(7L, result.getLong("editorSession"))
        assertEquals(listOf(1000), rig.sockets.sockets[0].closes)
        assertEquals("no rescue request", 0, rig.api.count)
        assertEquals(0, rig.rescuers.get())
        rig.sockets.finalText("late words", turnDone = true)
        rig.session.timeout()
        assertEquals("nothing more after the result", 3, rig.events.size)
    }

    @Test fun theFinalAndTheTurnSignalMayArriveInSeparateMessages() {
        for (signal in listOf("generationComplete", "turnComplete")) {
            val rig = Rig().streaming()
            rig.feed(6_400); rig.session.finish()
            rig.sockets.finalText("Two messages")
            assertEquals("$signal: not complete yet", listOf("ready"), rig.types())
            rig.sockets.say("{\"serverContent\":{\"$signal\":true}}")
            assertEquals(signal, listOf("ready", "final", "result"), rig.types())
            assertEquals("Two messages", rig.of("result").single().getString("text"))
            assertEquals(0, rig.api.count)
        }
    }

    @Test fun aFinalWithoutATurnSignalCompletesAfterTheSettlePeriod() {
        val rig = Rig().streaming()
        rig.feed(6_400); rig.session.finish()
        rig.sockets.finalText("No signal here")
        assertEquals(listOf(250L), rig.delays())
        assertEquals("not before the timer", listOf("ready"), rig.types())
        rig.runLater(250)
        assertEquals(listOf("ready", "final", "result"), rig.types())
        assertEquals("No signal here", rig.of("result").single().getString("text"))
        assertEquals(listOf(1000), rig.sockets.sockets[0].closes)
        assertEquals(0, rig.api.count)
    }

    @Test fun wordsStillBeingWrittenAfterAFinalKeepTheTurnOpen() {
        // Found by review on 11 Dec 2026: the first final after release ended the turn 250 ms later, also while the next sentence was on its way.
        val rig = Rig().streaming()
        rig.feed(6_400); rig.session.finish()
        rig.sockets.finalText("First sentence.")
        rig.sockets.interim("second")
        rig.runLater(250)
        assertEquals("the second sentence is not final yet", 0, rig.of("result").size)
        rig.sockets.finalText("Second sentence.")
        rig.runLater(250)
        assertEquals("First sentence. Second sentence.", rig.of("result").single().getString("text"))
        assertEquals(0, rig.api.count)
    }

    @Test fun eachFinalAfterReleaseStartsTheQuietPeriodAgain() {
        val rig = Rig().streaming()
        rig.feed(6_400); rig.session.finish()
        rig.sockets.finalText("First sentence.")
        rig.sockets.finalText("Second sentence.")
        rig.runLater(250)
        assertEquals("the first timer is out of date", 0, rig.of("result").size)
        rig.runLater(250)
        assertEquals("First sentence. Second sentence.", rig.of("result").single().getString("text"))
    }

    @Test fun aTimeoutWhileWordsAreStillBeingWrittenStartsTheRescueAndDoesNotCutTheTranscript() {
        val rig = Rig().streaming()
        rig.feed(6_400); rig.session.finish()
        rig.sockets.finalText("First sentence.")
        rig.sockets.interim("second")
        rig.session.timeout()
        assertEquals("rescued words", rig.of("result").single().getString("text"))
        assertEquals(1, rig.api.count)
    }

    @Test fun aBlankRescueInARaceLeavesTheOpenSocketToDeliverItsFinal() {
        val rig = Rig(rescue = arrayOf(speech("   "))).streaming()
        rig.feed(3_200 * 3); rig.session.finish()
        rig.session.timeout()
        assertEquals("no error while the socket can still answer", listOf("ready"), rig.types())
        rig.sockets.finalText("Late live final.", turnDone = true)
        assertEquals("Late live final.", rig.of("result").single().getString("text"))

        val silent = Rig(rescue = arrayOf(speech("   "))).streaming()
        silent.feed(3_200 * 3); silent.session.finish()
        silent.session.timeout()
        silent.runLater(3_000)
        assertEquals("No speech heard. Try again.", silent.of("error").single().getString("message"))
    }

    @Test fun aTurnSignalBeforeTheFinalNeverCompletesWithBlankText() {
        for (signal in listOf("generationComplete", "turnComplete")) {
            val rig = Rig().streaming()
            rig.feed(6_400); rig.session.finish()
            rig.sockets.say("{\"serverContent\":{\"$signal\":true}}")
            assertEquals(signal, listOf("ready"), rig.types())
            rig.sockets.finalText("The words that follow")
            assertEquals(signal, listOf("ready", "final", "result"), rig.types())
            assertEquals("The words that follow", rig.of("result").single().getString("text"))
            assertTrue(rig.of("error").isEmpty())
        }
    }

    // ---- reconnect and replay ----

    @Test fun aLostSocketReconnectsWithDelaysAndSendsTheWholeRecordingAgain() {
        val losses: List<Pair<String, (Rig) -> Unit>> = listOf(
            "io failure" to { r: Rig -> r.sockets.fail(error = IOException("reset")) },
            "close 1011" to { r: Rig -> r.sockets.closing(1011) },
            "upgrade 503" to { r: Rig -> r.sockets.fail(http = 503) },
        )
        for ((name, lose) in losses) {
            val rig = Rig().streaming()
            assertTrue(rig.feed(3_200 * 5))
            lose(rig)
            assertEquals(name, listOf(150L), rig.delays())
            assertTrue("$name: audio arriving while no socket is open is kept", rig.feed(3_200 * 2))
            assertEquals(name, 1, rig.sockets.sockets.size)
            rig.runLater(150)
            assertEquals("$name: a NEW socket", 2, rig.sockets.sockets.size)
            assertEquals("live-key-123", rig.sockets.sockets[1].request().header("x-goog-api-key"))
            rig.sockets.ready()
            val second = rig.sockets.sockets[1]
            assertEquals(name, listOf("setup", "activityStart"), second.controlNames())
            assertArrayEquals("$name: the replay starts at the FIRST byte and misses nothing", rig.pcm(), second.audio())
            assertEquals(name, listOf("ready"), rig.types())
            assertTrue("$name: no error", rig.of("error").isEmpty())
            assertTrue("$name: no notice", rig.of("notice").isEmpty())
            // The old socket's late callbacks do nothing.
            val tasks = rig.delayed.size
            rig.sockets.fail(0); rig.sockets.closing(1011, 0); rig.sockets.interim("ghost words", 0); rig.sockets.finalText("ghost final", true, 0)
            assertEquals(name, tasks, rig.delayed.size)
            assertEquals(name, listOf("ready"), rig.types())
            // The session carries on: audio goes to the new socket and release finishes normally.
            assertTrue(rig.feed(3_200))
            rig.clock = 5_000_000_000
            rig.session.finish()
            rig.sockets.finalText("Carried on", true)
            assertEquals(name, "Carried on", rig.of("result").single().getString("text"))
            assertEquals(name, 0, rig.api.count)
        }
    }

    @Test fun aSecondCloseCallbackOfTheSameSocketDoesNotScheduleAnotherReconnect() {
        val rig = Rig().streaming()
        rig.feed(3_200)
        rig.sockets.closing(1011)
        listeners(rig).onClosed(rig.sockets.sockets[0], 1011, "server")
        assertEquals(listOf(150L), rig.delays())
    }

    private fun listeners(rig: Rig) = rig.sockets.listeners[0]

    @Test fun reconnectsAreLimitedToThreeWithGrowingDelaysThenTheSessionGoesQuiet() {
        val rig = Rig().streaming()
        rig.feed(3_200)
        val waits = mutableListOf<Long>()
        rig.sockets.fail(); waits += rig.delays(); rig.runLater(150)
        rig.sockets.fail(); waits += rig.delays(); rig.runLater(400)
        rig.sockets.fail(); waits += rig.delays(); rig.runLater(900)
        assertEquals("the waits before the second, third and fourth socket", listOf(150L, 400L, 900L), waits)
        assertEquals(4, rig.sockets.sockets.size)
        assertTrue(rig.delayed.isEmpty())
        rig.sockets.ready()
        rig.sockets.fail()
        assertTrue("no fourth reconnect", rig.delayed.isEmpty())
        assertEquals(4, rig.sockets.sockets.size)
        assertEquals("one notice, no error", listOf("ready", "notice"), rig.types())
        val notice = rig.of("notice").single()
        assertEquals(busy, notice.getString("text"))
        assertEquals("only type and text", 2, notice.length())
        assertTrue(rig.feed(640))
        rig.sockets.fail(3)
        assertEquals("a later callback does not repeat the notice", 1, rig.of("notice").size)
    }

    @Test fun whileTheNewTranscriptIsShorterThanTheTextOnScreenNoInterimIsEmitted() {
        val rig = Rig().streaming()
        rig.feed(3_200)
        rig.sockets.interim("Hello there my friend")
        assertEquals(listOf("ready", "interim"), rig.types())
        rig.sockets.fail()
        rig.runLater(150)
        rig.sockets.ready()
        rig.sockets.interim("Hello")
        rig.sockets.interim("Hello there")
        rig.sockets.interim("Hello there my")
        assertEquals("the screen keeps the old text", listOf("ready", "interim"), rig.types())
        rig.sockets.interim("Hello there my friend how are")
        assertEquals(listOf("ready", "interim", "interim"), rig.types())
        assertEquals("Hello there my friend how are", rig.events.last().getString("text"))
        rig.sockets.interim("Hello there my friend how are you")
        assertEquals("interims flow again", 4, rig.events.size)
    }

    // ---- quiet degradation ----

    @Test fun closeCodes1007And1008AndUpgrade429GiveOneNoticeNoErrorAndNoReconnect() {
        val causes: List<Pair<String, (Rig) -> Unit>> = listOf(
            "1007" to { r: Rig -> r.sockets.closing(1007) },
            "1008" to { r: Rig -> r.sockets.closing(1008) },
            "429 on upgrade" to { r: Rig -> r.sockets.fail(http = 429) },
        )
        for ((name, cause) in causes) {
            val rig = Rig()
            rig.session.open()
            rig.feed(3_200)
            cause(rig)
            assertEquals(name, listOf("ready", "notice"), rig.types())
            assertEquals(name, busy, rig.of("notice").single().getString("text"))
            assertTrue("$name: no reconnect", rig.delayed.isEmpty())
            assertEquals(name, 1, rig.sockets.sockets.size)
            assertTrue("$name: audio is still accepted", rig.feed(3_200))
            rig.sockets.fail(); rig.sockets.closing(1011)
            assertEquals("$name: still one notice", 1, rig.of("notice").size)
            assertTrue(rig.of("error").isEmpty())
        }
    }

    @Test fun aDegradedSessionStillFinishesThroughTheRescue() {
        val rig = Rig()
        rig.session.open()
        rig.feed(3_200 * 3)
        rig.sockets.fail(http = 429)
        rig.feed(3_200)
        rig.session.finish()
        assertRescuedAll(rig)
    }

    @Test fun aWrongKeyEndsLiveAtOnceInsteadOfLettingTheUserTalk() {
        val rig = Rig()
        rig.session.open()
        rig.feed(3_200)
        rig.sockets.closing(1007, reason = GOOGLE_LIVE_WRONG_KEY)
        assertEquals(listOf("ready", "error"), rig.types())
        assertEquals("Your Gemini key does not work. Check it in Odicto.", rig.of("error").single().getString("message"))
        assertTrue("no reconnect", rig.delayed.isEmpty())
        assertFalse("the session is over", rig.session.sendAudio(ByteArray(2), 2))
        assertEquals(0, rig.api.count)
    }

    @Test fun keyAndModelErrorsOnUpgradeEndTheSessionWithOneError() {
        for (code in intArrayOf(400, 401, 403, 404)) {
            val rig = Rig()
            rig.session.open()
            rig.feed(3_200)
            rig.sockets.fail(http = code)
            assertEquals("HTTP $code", listOf("ready", "error"), rig.types())
            assertEquals(DirectVoiceTransport.providerError("Gemini Live", code), rig.of("error").single().getString("message"))
            assertTrue("HTTP $code: no reconnect", rig.delayed.isEmpty())
            assertEquals(1, rig.sockets.sockets.size)
            assertFalse("the session is over", rig.session.sendAudio(ByteArray(2), 2))
            rig.sockets.fail(); rig.sockets.closing(1011)
            assertEquals("a late callback adds nothing", 2, rig.events.size)
            assertEquals(0, rig.api.count)
        }
    }

    // ---- rescue ----

    @Test fun releaseWhileTheSocketIsStillConnectingGoesToTheRescue() {
        val rig = Rig()
        rig.session.open()
        rig.sockets.open()
        rig.feed(3_200 * 4 + 500)
        rig.session.finish()
        assertRescuedAll(rig)
        assertEquals("the socket is dropped", 1, rig.sockets.sockets[0].cancels)
    }

    @Test fun releaseWhileWaitingToReconnectGoesToTheRescueAndTheReconnectNeverHappens() {
        val rig = Rig().streaming()
        rig.feed(3_200 * 3)
        rig.sockets.closing(1011)
        rig.feed(1_000)
        rig.session.finish()
        assertRescuedAll(rig)
        rig.runLater(150)
        assertEquals("no new socket after the rescue started", 1, rig.sockets.sockets.size)
    }

    @Test fun releaseWhileDegradedGoesToTheRescue() {
        val rig = Rig().streaming()
        rig.feed(3_200)
        rig.sockets.fail()
        rig.runLater(150); rig.sockets.fail()
        rig.runLater(400); rig.sockets.fail()
        rig.runLater(900); rig.sockets.fail()
        assertEquals(1, rig.of("notice").size)
        rig.feed(3_200 * 2)
        rig.session.finish()
        assertRescuedAll(rig)
    }

    @Test fun releaseBeforeTheReplayHasCaughtUpGoesToTheRescueButAfterItUsesLive() {
        for (caughtUp in listOf(false, true)) {
            val rig = Rig().streaming()
            rig.feed(3_200 * 10)                 // 1 s of audio
            rig.sockets.fail()
            rig.runLater(150)
            rig.sockets.ready()                  // the replay starts at clock 0
            assertEquals(10, rig.sockets.sockets[1].audioFrames().size)
            if (caughtUp) rig.clock = 1_000_000_000 else rig.clock = 100_000_000
            rig.session.finish()
            if (caughtUp) {
                assertEquals("activityEnd", rig.sockets.sockets[1].sentJson().last().getJSONObject("realtimeInput").keys().next())
                assertEquals(0, rig.api.count)
                rig.sockets.finalText("Live finished", true)
                assertEquals("Live finished", rig.of("result").single().getString("text"))
            } else {
                assertRescuedAll(rig)
            }
        }
    }

    @Test fun aSocketLostAfterActivityEndGoesToTheRescue() {
        for (loss in listOf<(Rig) -> Unit>({ r: Rig -> r.sockets.fail() }, { r: Rig -> r.sockets.closing(1011) })) {
            val rig = Rig().streaming()
            rig.feed(3_200 * 3 + 200)
            rig.session.finish()
            assertEquals(0, rig.api.count)
            loss(rig)
            assertRescuedAll(rig)
            assertTrue("no reconnect after release", rig.delayed.isEmpty())
        }
    }

    @Test fun aTimeoutAfterActivityEndWithNoFinalGoesToTheRescue() {
        val rig = Rig().streaming()
        rig.feed(3_200 * 3 + 200)
        rig.session.finish()
        rig.session.timeout()
        assertRescuedAll(rig)
        rig.session.timeout()
        assertEquals("a second timeout does nothing", 1, rig.api.count)
    }

    @Test fun aLateLiveFinalStillWinsWhileTheRescueRequestIsRunning() {
        for (rescueFirst in listOf(false, true)) {
            val rig = Rig(inline = false).streaming()
            rig.feed(3_200 * 3)
            rig.session.finish()
            rig.session.timeout()
            assertEquals("the rescue starts beside the socket", 1, rig.queued.size)
            assertEquals("the socket stays open for its final", 0, rig.sockets.sockets[0].cancels)
            assertTrue(rig.sockets.sockets[0].closes.isEmpty())
            rig.sockets.finalText("Late live final.", turnDone = true)
            assertEquals(listOf("ready", "final", "result"), rig.types())
            assertEquals("Late live final.", rig.of("result").single().getString("text"))
            assertEquals("the rescue request is told to stop", 2, rig.queued.size)
            if (rescueFirst) { rig.queued[0](); rig.queued[1]() } else { rig.queued[1](); rig.queued[0]() }
            assertEquals("the rescue adds nothing after the final", listOf("ready", "final", "result"), rig.types())
            assertEquals(1, rig.rescuers.get())
        }
    }

    @Test fun theRescueTranscriptEndsTheSessionWhenItComesFirstAndALaterLiveFinalAddsNothing() {
        val rig = Rig().streaming()
        rig.feed(3_200 * 3)
        rig.session.finish()
        rig.session.timeout()
        assertRescuedAll(rig)
        assertEquals("the socket is closed normally", listOf(1000), rig.sockets.sockets[0].closes.toList())
        rig.sockets.finalText("Too late.", turnDone = true)
        assertEquals(listOf("ready", "final", "result"), rig.types())
    }

    @Test fun aSocketLostDuringTheRaceLeavesTheRescueToFinishAlone() {
        val rig = Rig(inline = false).streaming()
        rig.feed(3_200 * 3)
        rig.session.finish()
        rig.session.timeout()
        rig.sockets.closing(1011)
        assertEquals("no second rescue and no error", listOf("ready"), rig.types())
        assertEquals(1, rig.rescuers.get())
        assertTrue("no reconnect after release", rig.delayed.isEmpty())
        rig.queued.removeAt(0)()
        assertRescuedAll(rig)
    }

    @Test fun aRescueThatFailsFirstGivesAnOpenSocketThreeMoreSecondsForItsFinal() {
        val saved = Rig(rescue = arrayOf(Reply.Http(429))).streaming()
        saved.feed(3_200 * 3)
        saved.session.finish()
        saved.session.timeout()
        assertEquals("no error while the socket can still answer", listOf("ready"), saved.types())
        assertEquals(listOf(3_000L), saved.delays())
        saved.session.timeout()
        assertEquals("a second timeout starts no second rescue", 1, saved.api.count)
        saved.sockets.finalText("Late live final.", turnDone = true)
        assertEquals("Late live final.", saved.of("result").single().getString("text"))
        saved.runLater(3_000)
        assertEquals(listOf("ready", "final", "result"), saved.types())

        val silent = Rig(rescue = arrayOf(Reply.Http(429))).streaming()
        silent.feed(3_200 * 3)
        silent.session.finish()
        silent.session.timeout()
        silent.runLater(3_000)
        assertEquals(listOf("ready", "error"), silent.types())
        assertEquals(DirectVoiceTransport.providerError("Gemini", 429), silent.of("error").single().getString("message"))

        val lost = Rig(rescue = arrayOf(Reply.Http(429))).streaming()
        lost.feed(3_200 * 3)
        lost.session.finish()
        lost.session.timeout()
        lost.sockets.closing(1011)
        assertEquals("nothing is left to wait for", listOf("ready", "error"), lost.types())
        assertEquals(DirectVoiceTransport.providerError("Gemini", 429), lost.of("error").single().getString("message"))
    }

    @Test fun aTimeoutWhenTheFinalAlreadyArrivedCompletesWithThatFinalAndNoRescue() {
        val rig = Rig().streaming()
        rig.feed(6_400)
        rig.session.finish()
        rig.sockets.finalText("Final without a turn signal")
        rig.session.timeout()
        assertEquals(listOf("ready", "final", "result"), rig.types())
        assertEquals("Final without a turn signal", rig.of("result").single().getString("text"))
        assertEquals(0, rig.api.count)
        rig.runLater(250)
        assertEquals("the settle timer adds nothing", 3, rig.events.size)
    }

    @Test fun aTimeoutBeforeReleaseIsIgnored() {
        val rig = Rig().streaming()
        rig.feed(6_400)
        rig.session.timeout()
        assertEquals(listOf("ready"), rig.types())
        assertEquals(0, rig.api.count)
    }

    @Test fun aRefusedActivityEndGoesToTheRescue() {
        val rig = Rig().streaming()
        rig.feed(6_400)
        rig.sockets.sockets[0].accepting = false
        rig.session.finish()
        assertRescuedAll(rig)
    }

    @Test fun aLinkThatIsMoreThanTwoSecondsBehindAtReleaseGoesToTheRescue() {
        val rig = Rig().streaming()
        rig.sockets.sockets[0].queued = 1_000_000
        rig.feed(3_200 * 30)
        assertTrue("a full socket queue keeps the backlog in the session", rig.sockets.sockets[0].audioFrames().isEmpty())
        rig.session.finish()
        assertRescuedAll(rig)
    }

    @Test fun withoutAConnectionLiveSaysSoAndDoesNotCallGoogleBusy() {
        val rig = Rig()
        rig.session.open()
        for (wait in GeminiLiveSession.RECONNECT_DELAYS_MS) { rig.sockets.fail(error = java.net.UnknownHostException("no network")); rig.runLater(wait) }
        rig.sockets.fail(error = java.net.UnknownHostException("no network"))
        assertEquals("No connection. Your words will appear when you finish.", rig.of("notice").single().getString("text"))
        assertTrue("the recording goes on", rig.feed(3_200))
        rig.session.finish()
        assertRescuedAll(rig)
    }

    @Test fun aRescueFailureEndsWithOneErrorCarryingTheProviderMessage() {
        val rejected = Rig(rescue = arrayOf(Reply.Http(401)))
        rejected.session.open()
        rejected.feed(3_200)
        rejected.session.finish()
        assertEquals(listOf("ready", "error"), rejected.types())
        assertEquals(DirectVoiceTransport.providerError("Gemini", 401), rejected.of("error").single().getString("message"))
        assertEquals(1, rejected.api.count)

        val offline = Rig(rescue = arrayOf(Reply.Fail()))
        offline.session.open()
        offline.feed(3_200)
        offline.session.finish()
        assertEquals(listOf("ready", "error"), offline.types())
        assertTrue(offline.of("error").single().getString("message").contains("connection failed", ignoreCase = true))
        assertEquals("the rescue repeats like any other request", 5, offline.api.count)
    }

    @Test fun releaseWithNoAudioReportsNoSpeechAndABlankRescueDoes() {
        val silent = Rig().streaming()
        silent.session.finish()
        assertEquals(listOf("ready", "error"), silent.types())
        assertEquals("No speech heard. Try again.", silent.of("error").single().getString("message"))
        assertEquals(0, silent.api.count)

        val blank = Rig(rescue = arrayOf(speech("   ")))
        blank.session.open()
        blank.feed(3_200)
        blank.session.finish()
        assertEquals(listOf("ready", "error"), blank.types())
        assertEquals("No speech heard. Try again.", blank.of("error").single().getString("message"))
        assertEquals(1, blank.api.count)
    }

    @Test fun aBlankFinalWithATurnSignalFallsThroughToTheRescue() {
        val rig = Rig().streaming()
        rig.feed(3_200); rig.session.finish()
        rig.sockets.finalText("   ", turnDone = true)
        rig.session.timeout()
        assertEquals("the blank text is no final: the rescue decides", 1, rig.api.count)
    }

    @Test fun finishTwiceOrAfterTheResultIsHarmless() {
        val rig = Rig().streaming()
        rig.feed(6_400)
        rig.session.finish(); rig.session.finish()
        rig.sockets.finalText("Once", true)
        rig.session.finish()
        assertEquals(1, rig.of("result").size)
        assertEquals(0, rig.api.count)
    }

    // ---- Hinglish ----

    @Test fun hinglishOutputLeavesNoDevanagariInInterimFinalOrResult() {
        val live = Rig(hinglish = true).streaming()
        live.feed(6_400)
        live.sockets.interim(hindi)
        live.session.finish()
        live.sockets.finalText(hindi, turnDone = true)
        for (event in live.events.filter { it.has("text") }) {
            assertFalse(event.toString(), hasDevanagari(event.getString("text")))
            assertTrue(event.getString("text").isNotBlank())
        }
        assertEquals(listOf("ready", "interim", "final", "result"), live.types())
        assertFalse(hasDevanagari(live.of("result").single().getString("transcript")))

        val rescued = Rig(hinglish = true, rescue = arrayOf(speech(hindi)))
        rescued.session.open()
        rescued.feed(3_200)
        rescued.session.finish()
        assertEquals(listOf("ready", "final", "result"), rescued.types())
        for (event in rescued.events.filter { it.has("text") }) {
            assertFalse(event.toString(), hasDevanagari(event.getString("text")))
            assertTrue(event.getString("text").isNotBlank())
        }

        val plain = Rig().streaming()
        plain.feed(3_200); plain.session.finish()
        plain.sockets.finalText(hindi, true)
        assertEquals("without Hinglish the words stay as Google wrote them", hindi, plain.of("result").single().getString("text"))
    }

    // ---- cancel ----

    @Test fun cancelSilencesTheSessionCancelsTheSocketAndRefusesAudio() {
        val rig = Rig().streaming()
        rig.feed(6_400)
        rig.session.cancel()
        val before = rig.events.size
        assertEquals(1, rig.sockets.sockets[0].cancels)
        assertFalse(rig.session.sendAudio(ByteArray(2), 2))
        rig.sockets.interim("ghost")
        rig.sockets.finalText("ghost", true)
        rig.sockets.fail()
        rig.sockets.closing(1011)
        rig.session.finish(); rig.session.timeout(); rig.session.cancel()
        assertEquals("no event after cancel", before, rig.events.size)
        assertTrue(rig.delayed.isEmpty())
        assertEquals(1, rig.sockets.sockets[0].cancels)
        assertEquals(0, rig.api.count)
    }

    @Test fun aCancelWhileWaitingToReconnectMeansTheReconnectOpensNothing() {
        val rig = Rig().streaming()
        rig.feed(3_200)
        rig.sockets.fail()
        assertEquals(listOf(150L), rig.delays())
        rig.session.cancel()
        rig.runLater(150)
        assertEquals("no socket after the cancel", 1, rig.sockets.sockets.size)
        assertEquals(listOf("ready"), rig.types())
    }

    @Test fun cancelBeforeOpenCreatesNoSocketAndALateOpenIsIgnored() {
        val rig = Rig()
        rig.session.cancel()
        rig.session.open()
        assertEquals(0, rig.sockets.sockets.size)
        assertTrue(rig.events.isEmpty())
    }

    @Test fun cancelWhileTheRescueRequestIsInFlightCancelsItAndEmitsNothing() {
        val rig = Rig(rescue = arrayOf(Reply.Hang), inline = false)
        rig.session.open()
        rig.feed(3_200 * 2)
        rig.session.finish()
        assertEquals("the rescue waits to run off the caller's thread", 1, rig.queued.size)
        val worker = Thread(rig.queued.removeAt(0)).apply { start() }
        assertTrue("the rescue request is in flight", rig.api.hung.await(5, TimeUnit.SECONDS))
        rig.session.cancel()
        assertEquals("cancel hands its teardown to the background too", 1, rig.queued.size)
        rig.queued.removeAt(0)()
        worker.join(5_000)
        assertFalse("the rescue request ended", worker.isAlive)
        assertEquals(listOf("ready"), rig.types())
        assertEquals(1, rig.api.count)
        assertEquals("the socket is cancelled once", 1, rig.sockets.sockets[0].cancels)
    }

    // ---- sizes and merge ----

    @Test fun theLiveFinalHasAtLeastOnePointTwoSecondsToItselfAndThirtyMillisecondsMorePerSecondOfAudio() {
        val rig = Rig()
        rig.session.open()
        assertEquals(1_200L, rig.session.finalWaitMs)
        rig.feed(32_000 * 10)
        assertEquals("short recordings keep the floor", 1_200L, rig.session.finalWaitMs)
        rig.feed(32_000 * 50)
        assertEquals("60 s: 700 + 60 * 30", 2_500L, rig.session.finalWaitMs)
        rig.feed(32_000 * 60)
        assertEquals("120 s", 4_300L, rig.session.finalWaitMs)
    }

    @Test fun aFinalIsOneFinishedSegmentAndIsNeverReplacedByTheNextOne() {
        val rig = Rig().streaming()
        rig.feed(6_400)
        rig.sockets.finalText("Go")
        rig.sockets.interim("Go now")
        assertEquals("the interim is the next segment, after the final", "Go Go now", rig.of("interim").last().getString("text"))
        rig.session.finish()
        rig.sockets.finalText("Go now", turnDone = true)
        assertEquals("a repeated start loses no confirmed word", "Go Go now", rig.of("result").single().getString("text"))
    }

    @Test fun aReplayStartsTheTranscriptAgainSoNothingIsWrittenTwice() {
        val rig = Rig().streaming()
        rig.feed(3_200 * 4)
        rig.sockets.finalText("Hello there my friend")
        rig.sockets.closing(1011)
        rig.runLater(150)
        rig.sockets.ready()
        rig.sockets.interim("Hello")
        assertEquals("the shorter replay text is held back, not added", "Hello there my friend", rig.of("interim").last().getString("text"))
        rig.clock += 10_000_000_000L
        rig.session.finish()
        rig.sockets.finalText("Hello there my friend", turnDone = true)
        assertEquals("Hello there my friend", rig.of("result").single().getString("text"))
    }

    @Test fun aRescueThatWaitedForAThreadStartsNoRequestOnceTheSessionIsOver() {
        val cancelled = Rig(inline = false)
        cancelled.session.open()
        cancelled.feed(3_200 * 2)
        cancelled.session.finish()
        cancelled.session.cancel()
        while (cancelled.queued.isNotEmpty()) cancelled.queued.removeAt(0)()
        assertEquals("no request after cancel", 0, cancelled.api.count)
        assertEquals(listOf("ready"), cancelled.types())

        val won = Rig(inline = false).streaming()
        won.feed(3_200 * 3)
        won.session.finish()
        won.session.timeout()
        won.sockets.finalText("Live final.", turnDone = true)
        while (won.queued.isNotEmpty()) won.queued.removeAt(0)()
        assertEquals("no request after the Live final", 0, won.api.count)
        assertEquals(listOf("ready", "final", "result"), won.types())
    }

    // ---- privacy ----

    @Test fun logLinesNeverCarryTheKeyTheTranscriptOrAudio() {
        val rig = Rig().streaming()
        rig.feed(3_200 * 4)
        rig.sockets.interim("Sensitive interim words")
        rig.sockets.fail()
        rig.runLater(150)
        rig.sockets.ready()
        rig.session.finish()
        rig.sockets.finalText("Sensitive final words", true)
        assertTrue(rig.logs.isNotEmpty())
        val audio = java.util.Base64.getEncoder().encodeToString(rig.pcm().copyOfRange(0, 48))
        for (line in rig.logs) {
            assertFalse(line, line.contains("live-key-123"))
            assertFalse(line, line.contains("Sensitive"))
            assertFalse(line, line.contains(audio))
        }

        val rescued = Rig()
        rescued.session.open(); rescued.feed(3_200); rescued.session.finish()
        for (line in rescued.logs) { assertFalse(line, line.contains("live-key-123")); assertFalse(line, line.contains("rescued words")) }
    }

    @Test fun anAudioFrameIsBase64OfExactlyThePcmItCarries() {
        val rig = Rig().streaming()
        rig.feed(3_200)
        val frame = rig.sockets.sockets[0].sentJson().last().getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", frame.getString("mimeType"))
        assertEquals(rig.pcm().toByteString().base64(), frame.getString("data"))
    }
}
