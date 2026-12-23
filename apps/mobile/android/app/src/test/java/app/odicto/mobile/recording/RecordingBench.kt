package app.odicto.mobile.recording

import android.Manifest
import android.app.Application
import android.media.AudioRecord
import android.os.Looper
import app.odicto.mobile.dictation.HistoryPersistence
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.dictation.VoiceUi
import app.odicto.mobile.ime.HostedEditor
import app.odicto.mobile.network.VoiceTransport
import app.odicto.mobile.network.VoiceTransportFactory
import app.odicto.mobile.storage.HistoryDatabase
import app.odicto.mobile.storage.HistoryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAudioRecord
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The app keeps one open history database for its whole life; Robolectric throws the file away after each test. */
internal fun forgetHistoryDatabase() = HistoryDatabase::class.java.getDeclaredField("instance").run {
    isAccessible = true
    (get(null) as HistoryDatabase?)?.let { runCatching { it.close() } }
    set(null, null)
}

/**
 * One dictation from the press to the text in the field: the real keyboard service, the real recording service and a text
 * field that behaves like Android's. Two things are made up. The test says what the [microphone] hears, and what the
 * [provider] answers.
 *
 * Needs `@Config(shadows = [VoicePluginTest.EmptyCredentials::class])`: a test has no Android Keystore.
 */
internal class RecordingBench(text: String = "", private val mode: String = "raw") : AutoCloseable {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val realConnection = AudioCaptureService.connection
    val microphone = Microphone()
    val provider = Provider()
    val field = HostedEditor(text)
    private val recorder = Robolectric.buildService(AudioCaptureService::class.java).create()
    private var commands = 0
    val service: AudioCaptureService = recorder.get()
    val ui: VoiceUi get() = VoiceSession.state.value

    init {
        forgetHistoryDatabase()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSourceProvider { record -> microphone.also { it.record = record } }
        AudioCaptureService.connection = VoiceTransportFactory { _, operation, editor, event, _ ->
            provider.also { it.operation = operation; it.editor = editor; it.event = event }
        }
    }

    /** Commands that the app sent to the recording service go to the one on this bench. */
    private fun relay() {
        while (true) {
            val intent = shadowOf(app).nextStartedService ?: return
            if (intent.component?.className == AudioCaptureService::class.java.name) recorder.withIntent(intent).startCommand(0, ++commands)
        }
    }

    /** Lets [ms] of the phone's time go by. */
    fun pass(ms: Long) { relay(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); relay() }

    /** Waits for something that another thread is working on. */
    fun until(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!done() && System.nanoTime() < deadline) { pass(5); Thread.sleep(1) }
        assertTrue("$what (phase=${ui.phase}, message=${ui.message})", done())
    }

    /** The microphone button starts a dictation, held or [locked]. */
    fun start(locked: Boolean = false) {
        field.startVoice(mode)
        if (locked) VoiceSession.lock()
        opened()
    }

    /** Waits for a dictation that something else started. */
    fun opened() { until("the provider is connected") { ui.phase == "recording" && provider.opened }; pass(5) }

    /** The user speaks for [ms]; every bit of it has reached the recording, and the screen has followed, when this returns. */
    fun speak(ms: Long, peak: Int = 6_000) {
        val before = provider.bytes.get()
        microphone.hear(ms, peak)
        until("the recording heard it") { microphone.waiting <= 0 && (!provider.takesAudio || !provider.connects || provider.bytes.get() - before >= ms * 32 - 1_280) || !ui.active }
        pass(5)
    }

    /** The finger lifts. */
    fun release() { microphone.open = true; VoiceSession.finish(field.service); finished() }

    /** The microphone is closed and the provider knows that the recording is complete. */
    fun finished() { microphone.open = true; until("the recording is complete") { provider.finished } }

    /** The provider answers, and the dictation ends one way or the other. */
    fun answer(words: String) { provider.tell("result", words); until("the dictation ended") { !ui.busy && !VoiceSession.transportActive || ui.historyPersistence != null && ui.historyPersistence != HistoryPersistence.PENDING } }

    fun history(): List<HistoryEntry> = runBlocking(Dispatchers.IO) { HistoryDatabase.open(app).history().list() }

    override fun close() {
        microphone.open = true
        VoiceSession.cancel(field.service)
        pass(5)
        recorder.destroy()
        AudioCaptureService.connection = realConnection
        ShadowAudioRecord.setSourceProvider(null)
        field.close()
        VoiceSession.transportActive = false
        VoiceSession.update { VoiceUi() }
        forgetHistoryDatabase()
    }

    /** Gives sound only when the test makes some, so nothing depends on the speed of the machine. */
    class Microphone : ShadowAudioRecord.AudioRecordSource {
        @Volatile var record: AudioRecord? = null
        /** The microphone keeps giving silence by itself: what a real one does, and what the end of a recording reads. */
        @Volatile var open = false
        @Volatile private var peak = 0
        private val left = AtomicInteger()
        val waiting get() = left.get()

        fun hear(ms: Long, peak: Int) { this.peak = peak; left.set((ms * 32).toInt()) }

        override fun readInByteArray(data: ByteArray, offset: Int, size: Int, blocking: Boolean): Int {
            while (left.get() <= 0 && !open) {
                if (record?.recordingState != AudioRecord.RECORDSTATE_RECORDING) return 0
                Thread.sleep(1)
            }
            val sounding = left.get() > 0
            for (i in 0 until size - 1 step 2) {
                val sample = if (!sounding) 0 else if (i % 4 == 0) peak else -peak
                data[offset + i] = sample.toByte(); data[offset + i + 1] = (sample shr 8).toByte()
            }
            left.addAndGet(-size)
            return size
        }
    }

    /** Takes the audio and says only what the test tells it to say. */
    class Provider : VoiceTransport {
        override val liveFinalizationWaitMs = 1_200L
        override val liveFallbackWaitMs = 25_000L
        override val finishLimitMs = 30_000L
        @Volatile var event: (JSONObject) -> Unit = {}
        @Volatile var operation = ""
        @Volatile var editor = -1L
        @Volatile var opened = false; private set
        @Volatile var finished = false; private set
        @Volatile var cancelled = false; private set
        /** False behaves like a link that is too slow to take more. */
        @Volatile var takesAudio = true
        /** False: the connection is still being made, until the test says `tell("ready")`. */
        @Volatile var connects = true
        val bytes = AtomicLong()

        override fun open() { if (connects) tell("ready"); opened = true }
        override fun sendAudio(bytes: ByteArray, count: Int) = takesAudio.also { if (it) this.bytes.addAndGet(count.toLong()) }
        override fun finish() { finished = true }
        override fun finishLiveFallback() {}
        override fun cancel() { cancelled = true }

        fun tell(type: String, text: String = "") = event(JSONObject().put("type", type).put("operationId", operation)
            .put("editorSession", editor).put("text", text).put("transcript", text).put("message", text))
    }
}
