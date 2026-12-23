package app.odicto.mobile.recording

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.*
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import app.odicto.mobile.R
import app.odicto.mobile.dictation.*
import app.odicto.mobile.network.DirectVoiceConfig
import app.odicto.mobile.network.DirectVoiceTransport
import app.odicto.mobile.network.NO_SPEECH
import app.odicto.mobile.network.VoiceConfigurationException
import app.odicto.mobile.network.VoiceTransport
import app.odicto.mobile.network.VoiceTransportFactory
import app.odicto.mobile.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt

class AudioCaptureService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recorder: AudioRecord? = null
    private var capture: Job? = null
    private var transport: VoiceTransport? = null
    private val events = Mutex()
    private var editor = -1L
    private var operation = ""
    @Volatile private var finishing = false
    @Volatile private var ended = false
    @Volatile private var transportReady = false
    private var started = false
    private var timeout: Job? = null
    /** How many texts the provider has sent. A text that is no longer the newest one is not worth typing. */
    private val textsArrived = AtomicInteger()
    private var typingStopped = false
    private var audioBytes = 0L
    private var startedAt = 0L
    @Volatile private var releasedAt = 0L
    @Volatile private var framesRead = 0L
    /** The loudest sample of this recording, for the digital-silence check on release. */
    @Volatile private var maxPeak = 0
    /** Set at the stop request: the frame the capture loop reads up to before it ends. */
    @Volatile private var stopFrame = Long.MAX_VALUE
    private val levels = LevelRelay({ block -> scope.launch { block() } }) { level -> if (!finishing) updateVoice { it.copy(level = level) } }
    /** Sized in startCapture, once the read size for the mode is known. */
    private var backlog = AudioBacklog(CaptureTail.backlogFrames(CaptureTail.frameBytes("raw")))
    /** Everything the microphone gave, or the kept recording that is sent again. A failure hands it to [VoiceSession.keep]. */
    @Volatile private var sound = RecordedSound()
    /** Set only while a kept recording is sent again. */
    private var again: KeptRecording? = null
    private val verbose by lazy { (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started && intent?.getStringExtra(EXTRA_OPERATION) != operation) return START_NOT_STICKY
        val requested = intent?.getStringExtra(EXTRA_OPERATION).orEmpty()
        if (!started && intent?.action != ACTION_START && VoiceSession.owns(requested)) {
            operation = requested; editor = VoiceSession.session; started = true
        }
        when (intent?.action) {
            ACTION_STOP -> finish()
            ACTION_CANCEL -> if (!DictationCoordinator.delivered(operation)) { ended = true; if (VoiceSession.owns(operation)) VoiceSession.discard(); shutdown() }
                // Once the words are written the result is on its way, and the recording ends by itself. A service that Android
                // started only for this late tap has no recording, and would stay and block the next one.
                else if (capture == null) { ended = true; shutdown() }
            ACTION_START -> if (!started) { started = true; startedAt = SystemClock.uptimeMillis(); editor = intent.getLongExtra(EXTRA_SESSION, -1); operation = intent.getStringExtra(EXTRA_OPERATION).orEmpty(); connect(intent.getBooleanExtra(EXTRA_RETRY, false)) }
        }
        return START_NOT_STICKY
    }
    private fun connect(retry: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(CHANNEL, "Voice recording", NotificationManager.IMPORTANCE_LOW)) }
        val cancel = PendingIntent.getService(this, 1, Intent(this, AudioCaptureService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_OPERATION, operation), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Promote before any validation: a startForegroundService() launch that never reaches
        // startForeground kills the process with ForegroundServiceDidNotStartInTimeException.
        try { startForeground(17, NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle("Odicto voice typing").setContentText("The microphone is on only while you record.").setOngoing(true).addAction(0, "Cancel", cancel).build()) }
        // Since Android 14 a missing microphone permission already ends here.
        catch (_: Exception) { error(if (microphoneAllowed()) "Android blocked recording. Use the keyboard mic." else NOT_ALLOWED); return }
        if (!VoiceSession.owns(operation)) { ended = true; shutdown(); return }
        if (!microphoneAllowed()) { error(NOT_ALLOWED); return }
        if (retry) { if (!replay()) return }
        // Capture before the provider handshake: the microphone goes live with the request so the first
        // words are buffered rather than lost, and the control stops showing "Connecting…".
        else if (!startCapture()) return
        timeout = scope.launch { delay(15_000); error("Connection timed out. Try again.") }
        scope.launch {
            try {
                val selectedText = DictationCoordinator.aiSelection?.text.orEmpty()
                val config = withContext(Dispatchers.IO) {
                    val credentials = SecureCredentialStore(this@AudioCaptureService)
                    val settings = VoicePreferences.state.value
                    val mode = VoiceSession.state.value.mode
                    // The speech provider for Raw and AI: the user's choice, or the one this phone has a key for.
                    val (speechProvider, speechKey) = if (mode == "live") app.odicto.mobile.storage.SpeechProvider.GEMINI to ""
                        else app.odicto.mobile.storage.SpeechProvider.resolve(settings.speechProvider) { credentials.get("voice-$it") }
                    if (mode != "live" && settings.speechProvider.isEmpty()) VoicePreferences.adoptSpeechProvider(this@AudioCaptureService, speechProvider)
                    DirectVoiceConfig(mode = mode, provider = settings.provider, model = settings.model, liveModel = settings.liveModel,
                        liveProvider = settings.liveProvider, openaiLiveModel = settings.openaiLiveModel,
                        spokenLanguage = settings.spokenLanguage,
                        vocabularyHints = settings.vocabularyHints,
                        hinglishOutput = settings.hinglishOutput,
                        selectedText = if (mode == "ai") selectedText else "",
                        systemPrompt = if (mode == "ai") settings.systemPrompt else "",
                        systemPromptMode = app.odicto.mobile.dictation.PromptMode.forStored(settings.systemPromptMode, settings.systemPrompt),
                        speechProvider = speechProvider,
                        speechKey = speechKey,
                        answerKey = if (mode == "ai") credentials.get("voice-${settings.provider}").orEmpty() else "",
                        liveKey = if (mode == "live") credentials.get("voice-${settings.liveProvider}").orEmpty() else "")
                }
                if (ended || (operation.isNotEmpty() && !VoiceSession.owns(operation))) return@launch
                val created = connection.create(config, operation, editor, { event ->
                    val number = if (event.optString("type") in WORDS) textsArrived.incrementAndGet() else textsArrived.get()
                    scope.launch { events.withLock { receive(event.toString(), number) } }
                }, { if (verbose) android.util.Log.i(TAG, "transport: $it") })
                transport = created
                // The shared HTTP client is built on first use; keep that and the Live socket setup off the main thread.
                withContext(Dispatchers.IO) { created.open() }
            } catch (e: VoiceConfigurationException) { error(e.message ?: "Check your voice settings.") }
            catch (_: Exception) { error("Cannot connect. Check your connection and voice settings.") }
        }
    }
    private fun microphoneAllowed() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    /** [number] counts the texts up to and including this event. */
    private suspend fun receive(text: String, number: Int) {
        if (ended || (operation.isNotEmpty() && !VoiceSession.owns(operation))) return
        try {
            val event = JSONObject(text)
            when (event.getString("type")) {
                "ready" -> {
                    if (event.getString("operationId") != operation || event.getLong("editorSession") != editor) return
                    timeout?.cancel()
                    // The field may be gone by now. The words said until then are still sent, and kept for Copy.
                    transportReady = true
                    if (verbose) android.util.Log.i(TAG, "transport ready after ${SystemClock.uptimeMillis() - startedAt}ms, buffered=${backlog.size} frames")
                }
                "interim" -> { updateVoice { it.copy(interim = event.getString("text")) }; streamLive(number) }
                "final" -> { updateVoice { it.copy(finalText = event.getString("text"), interim = "") }; streamLive(number) }
                // A status line from the transport, such as a provider that is busy. The session goes on.
                "notice" -> say(event.getString("text"))
                "processing" -> updateVoice { it.copy(message = if (it.mode == "ai") "Writing your answer…" else "Finishing…") }
                "result" -> {
                    if (event.getString("operationId") != operation || event.getLong("editorSession") != editor) return
                    if (VoiceSession.state.value.mode == "live" && !typingStopped && !DictationCoordinator.awaitLiveReady(editor, operation)) stopTyping()
                    // The user can cancel during that wait, and a cancelled dictation is not kept.
                    if (ended || !VoiceSession.owns(operation)) return
                    ended = true; timeout?.cancel()
                    val output = event.getString("text"); val transcript = event.getString("transcript")
                    val outcome = if (again?.partlyTyped == true) DictationCoordinator.withhold(editor, operation)
                        else DictationCoordinator.confirm(DictationCoordinator.deliver(editor, output, operation))
                    // Durations, sizes and the outcome only: never audio, transcript, prompt or key.
                    if (verbose) android.util.Log.i(TAG, "result start->result=${SystemClock.uptimeMillis() - startedAt}ms release->result=${SystemClock.uptimeMillis() - releasedAt}ms recordedMs=${audioBytes / 32} outcome=$outcome")
                    VoiceSession.completed(operation, output, outcome)
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { HistoryDatabase.open(this@AudioCaptureService).history().save(HistoryEntry(operation, output, transcript, outcome.name.lowercase(), System.currentTimeMillis())) }
                            VoiceSession.historyPersisted(operation, true)
                        }
                        catch (_: Exception) { VoiceSession.historyPersisted(operation, false) }
                        finally { shutdown() }
                    }
                }
                "error" -> error(event.optString("message", "Could not finish. Try again."))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error("Invalid voice response. Try again.") }
    }
    private fun updateVoice(transform: (VoiceUi) -> VoiceUi) {
        if (VoiceSession.owns(operation)) VoiceSession.update(transform)
    }
    private fun startCapture(): Boolean {
        return try {
            val size = CaptureTail.bufferBytes(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT))
            val audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            if (audio.state != AudioRecord.STATE_INITIALIZED) { audio.release(); error("Microphone unavailable"); return false }
            recorder = audio; maxPeak = 0; audio.startRecording()
            updateVoice { it.copy(phase = "recording", message = "") }
            val mode = VoiceSession.state.value.mode
            val frameBytes = CaptureTail.frameBytes(mode)
            backlog = AudioBacklog(CaptureTail.backlogFrames(frameBytes))
            if (verbose) android.util.Log.i(TAG, "capture start->mic=${SystemClock.uptimeMillis() - startedAt}ms mode=$mode frameBytes=$frameBytes")
            capture = scope.launch(Dispatchers.IO) {
                val ending = EndingVoice()
                try {
                    val resumeMusic = pauseMusic(this@AudioCaptureService)
                    // The microphone stops the moment the loop ends: the wait for a slow handshake below records nothing.
                    try { listen(audio, ByteArray(frameBytes), ending) } finally { try { audio.stop() } catch (_: Exception) {}; resumeMusic() }
                    // A release can land before the handshake finished: hold on briefly so the words that
                    // were already captured still reach the provider instead of being discarded.
                    if (!ended && backlog.isNotEmpty) flushWhenReady()
                    if (verbose && finishing) android.util.Log.i(TAG, "capture release->tailDone=${SystemClock.uptimeMillis() - releasedAt}ms extraMs=${ending.extraMs}")
                } catch (_: Exception) { if (!finishing && !ended) withContext(Dispatchers.Main) { error("Microphone interrupted. Try again.") } }
            }
            true
        } catch (_: Exception) { error("Microphone unavailable. Check permissions."); false }
    }

    /**
     * A kept recording instead of the microphone: the same frames, as fast as the provider takes them. Everything after that is the
     * same as after a release.
     */
    private fun replay(): Boolean {
        val recording = VoiceSession.takeKept() ?: run { error("The recording is no longer kept. Please speak again."); return false }
        again = recording; sound = recording.sound; typingStopped = recording.partlyTyped
        audioBytes = sound.bytes; releasedAt = SystemClock.uptimeMillis(); finishing = true
        capture = scope.launch(Dispatchers.IO) {
            // The connection timeout ends a wait that is too long.
            while (!transportReady) delay(REPLAY_STEP_MS)
            for (frame in recording.sound.frames()) {
                var waited = 0L
                // A Live socket takes only so much at once.
                while (!sendFrame(frame, frame.size)) {
                    if (ended) return@launch
                    if (waited >= REPLAY_STALL_MS) { withContext(Dispatchers.Main) { error("The connection is too slow. Try again.") }; return@launch }
                    delay(REPLAY_STEP_MS); waited += REPLAY_STEP_MS
                }
            }
            withContext(Dispatchers.Main) { if (!ended) sendFinish() }
        }
        return true
    }

    private suspend fun CoroutineScope.listen(audio: AudioRecord, buffer: ByteArray, ending: EndingVoice) {
        var zeros = 0L
        while (isActive && !ended) {
            val count = audio.read(buffer, 0, CaptureTail.nextRead(buffer.size, framesRead, stopFrame))
            if (count <= 0) {
                if (!finishing && !ended) withContext(Dispatchers.Main) { error("Microphone interrupted. Try again.") }
                break
            }
            audioBytes += count; framesRead += count / 2
            // Frames queue in memory until the provider handshake finishes, then replay in order.
            val frame = buffer.copyOf(count)
            // No provider takes more than this in one recording.
            if (sound.bytes + count <= LIMIT_BYTES) sound.add(frame)
            val sent = if (transportReady) flushBacklog() && sendFrame(buffer, count) else backlog.add(frame)
            // A transient stall must not kill a long dictation: skip the frame and keep the
            // session alive. A transport that is truly gone reports its own failure event.
            warn(Warning.SLOW, !sent && transportReady)
            // Nothing is buffering into a provider that never connected; the timeout is the bound.
            if (!sent && !transportReady && backlog.isFull) { withContext(Dispatchers.Main) { error("Connection timed out. Try again.") }; break }
            var peak = 0
            for (i in 0 until count - 1 step 2) peak = maxOf(peak, abs(((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 255)).toShort().toInt()))
            if (peak > maxPeak) maxPeak = peak
            zeros = if (peak == 0) zeros + count else 0
            warn(Warning.MUTED, zeros >= MUTED_BYTES)
            ending.add(buffer, count)
            // The meter must never hold up the next read: a stalled main thread would overrun the microphone.
            // The square root is about how loud a voice sounds: an ordinary one at arm's length (3,000) fills half the ring.
            if (!finishing) levels.offer(sqrt(peak / 12_000f).coerceAtMost(1f))
            // The finger often lifts before the last word has ended: read on while it still sounds.
            if (finishing) stopFrame = ending.extend(framesRead, stopFrame)
            if (finishing && CaptureTail.done(framesRead, stopFrame, SystemClock.uptimeMillis() - releasedAt)) break
            // Nobody should be cut off in the middle of a sentence.
            warn(Warning.LIMIT, audioBytes in WARNING_BYTES until WARNING_BYTES + 5 * BYTES_PER_SECOND)
            if (audioBytes >= LIMIT_BYTES) { withContext(Dispatchers.Main) { if (VoiceSession.owns(operation)) VoiceSession.finish(this@AudioCaptureService, "Time limit reached. Finishing…") }; break }
        }
    }

    /** What can go wrong while the user speaks, the most important one first. Each holds for as long as its reason lasts. */
    private enum class Warning(val line: String) {
        MUTED(AudioCaptureService.MUTED),
        LIMIT("${(LIMIT_BYTES - WARNING_BYTES) / BYTES_PER_SECOND} seconds left"),
        SLOW("Connection is slow. Some audio may be missing."),
    }
    /** What the capture thread found last, so it speaks up only when that changes. */
    private val found = EnumSet.noneOf(Warning::class.java)
    /** The same on the main thread, and what the dictation itself said last. There is one line for all of it, see [showLine]. */
    private val warnings = EnumSet.noneOf(Warning::class.java)
    private var said = ""

    /** The capture thread decides, and never waits for the screen. */
    private fun warn(warning: Warning, now: Boolean) {
        if (now == (warning in found)) return
        if (now) found += warning else found -= warning
        scope.launch { if (now) warnings += warning else warnings -= warning; showLine() }
    }
    private fun say(line: String) { said = line; if (VoiceSession.state.value.phase == "recording") showLine() else updateVoice { it.copy(message = line) } }
    private fun showLine() = updateVoice { if (it.phase == "recording") it.copy(message = warnings.firstOrNull()?.line ?: said) else it }

    private fun sendFrame(bytes: ByteArray, count: Int): Boolean = transport?.sendAudio(bytes, count) == true

    /** Replays frames captured before the transport connected. False means the transport dropped them. */
    private fun flushBacklog(): Boolean = backlog.flush { frame -> sendFrame(frame, frame.size) }

    private suspend fun flushWhenReady() {
        var waited = 0L
        while (!ended && !transportReady && waited < FINISH_FLUSH_MS) { delay(50); waited += 50 }
        if (transportReady && !ended) flushBacklog()
    }
    private fun finish() {
        if (finishing || ended) return
        releasedAt = SystemClock.uptimeMillis()
        val audio = recorder
        // A release before the microphone opened has nothing to transcribe. Ending the session here keeps
        // the service from staying started with no transport left to shut it down.
        if (audio == null) { finishing = true; stopBeforeCapture(); return }
        // Stopping now would drop the audio still in the pipeline, the end of the last word. The capture loop reads
        // on until it covers this request plus a short tail, then ends; the microphone stops after it.
        stopFrame = tailStopFrame(audio)
        finishing = true
        scope.launch {
            capture?.join(); try { audio.stop() } catch (_: Exception) {}; audio.release(); if (recorder === audio) recorder = null
            // A muted microphone gives pure zeros: say so here rather than transcribe silence.
            if (CaptureTail.digitalSilence(VoiceSession.state.value.mode, maxPeak)) { error(if (maxPeak == 0 && audioBytes >= MUTED_BYTES) MUTED else NO_SPEECH, keep = false); return@launch }
            sendFinish()
        }
        // A stalled read (an audio route change, say) would never reach the tail check: stopping the recorder wakes it.
        scope.launch { delay(CaptureTail.MAX_WAIT_MS + 200); if (recorder === audio) try { audio.stop() } catch (_: Exception) {} }
    }
    private fun tailStopFrame(audio: AudioRecord): Long {
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            val stamp = AudioTimestamp()
            val status = try { audio.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) } catch (_: Exception) { AudioRecord.ERROR }
            if (status == AudioRecord.SUCCESS) return CaptureTail.stopFrame(stamp.framePosition, stamp.nanoTime, System.nanoTime())
        }
        return CaptureTail.fallbackStopFrame(framesRead)
    }
    private fun stopBeforeCapture() {
        ended = true; timeout?.cancel(); transport?.cancel(); transport = null
        if (VoiceSession.owns(operation)) DictationCoordinator.cancel()
        updateVoice { VoiceUi(mode = VoicePreferences.state.value.mode) }
        shutdown()
    }
    private fun sendFinish() {
        scope.launch(Dispatchers.IO) { transport?.finish() }
        timeout?.cancel(); timeout = scope.launch {
            if (VoiceSession.state.value.mode == "live") {
                delay(transport?.liveFinalizationWaitMs ?: 3_000L); transport?.finishLiveFallback()
                delay(transport?.liveFallbackWaitMs ?: 1_000L)
            } else delay(transport?.finishLimitMs ?: 50_000L)
            if (!ended) error("Could not finish in time. Try again.")
        }
    }
    /** Types the words so far. Each write waits until the app shows the one before it, so words that a newer text replaced are skipped. */
    private suspend fun streamLive(number: Int) {
        val state = VoiceSession.state.value
        if (state.mode != "live" || typingStopped) return
        val text = listOf(state.finalText, state.interim).filter { it.isNotBlank() }.joinToString(" ")
        if (text.isEmpty()) return
        if (!DictationCoordinator.awaitLiveReady(editor, operation)) { stopTyping(); return }
        if (number == textsArrived.get() && !DictationCoordinator.stream(editor, text, operation)) stopTyping()
    }
    /** The cursor or the field changed under Live. Typing on could land in the wrong place, so it ends; the recording does not. */
    private fun stopTyping() {
        if (ended || !VoiceSession.owns(operation)) return
        typingStopped = true
        DictationCoordinator.stopLive(editor, operation)
        say("Typing stopped, your words are kept")
    }
    /** [keep]: the recording is worth sending again. A provider that heard no words in it will not hear them the next time. */
    private fun error(message: String, keep: Boolean = message != NO_SPEECH) {
        if (ended || (operation.isNotEmpty() && !VoiceSession.owns(operation))) return
        if (verbose) android.util.Log.i(TAG, "session failed after ${SystemClock.uptimeMillis() - startedAt}ms: $message")
        ended = true
        // A retry can understand less than the time before. The longer text stays in Copy and in the history.
        val earlier = again?.takeUnless { VoiceSession.deletedWhileSent(operation) }?.words.orEmpty()
        val understood = wordsSoFar()
        if (keep) keepSound()
        val less = earlier.length > understood.length
        if (less) updateVoice { it.copy(finalText = earlier, interim = "") }
        val text = if (less) "" else understood
        VoiceSession.fail(message)
        scope.launch {
            try { if (text.isNotBlank()) withContext(Dispatchers.IO) { HistoryDatabase.open(this@AudioCaptureService).history().save(HistoryEntry(operation.ifBlank { UUID.randomUUID().toString() }, text, text, "incomplete", System.currentTimeMillis())) } }
            catch (_: Exception) { if (VoiceSession.owns(operation)) updateVoice { it.copy(message = "$message Copy available text before retrying.") } }
            finally { shutdown() }
        }
    }
    private fun wordsSoFar() = VoiceSession.state.value.let { listOf(it.finalText, it.interim).filter { part -> part.isNotBlank() }.joinToString(" ") }
    /** The recording outlives this service, in [VoiceSession], until the user retries it or its time is over. */
    private fun keepSound() {
        if (sound.bytes < KeptRecording.MIN_BYTES || again == null && maxPeak == 0) return
        val words = wordsSoFar()
        val typed = again?.partlyTyped == true || VoiceSession.state.value.mode == "live" && words.isNotEmpty()
        val earlier = again?.words.orEmpty()
        VoiceSession.keep(KeptRecording(operation, sound, typed, again?.failedAt ?: SystemClock.elapsedRealtime(), if (earlier.length > words.length) earlier else words))
        sound = RecordedSound()
    }
    private fun shutdown() {
        sound.wipe()
        timeout?.cancel(); try { recorder?.stop() } catch (_: Exception) {}
        capture?.cancel(); backlog.clear(); transport?.cancel(); transport = null
        if (android.os.Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        stopSelf()
    }
    override fun onDestroy() {
        if (VoiceSession.owns(operation) || VoiceSession.operationId.isEmpty()) VoiceSession.transportActive = false
        if (!ended && VoiceSession.owns(operation)) { ended = true; keepSound(); VoiceSession.fail("Recording interrupted. Try again.") }
        try { recorder?.stop() } catch (_: Exception) {}; recorder?.release(); recorder = null
        transport?.cancel(); transport = null; scope.cancel(); super.onDestroy()
    }
    companion object {
        const val ACTION_START = "app.odicto.START_RECORDING"; const val ACTION_STOP = "app.odicto.STOP_RECORDING"
        const val ACTION_CANCEL = "app.odicto.CANCEL_RECORDING"
        const val EXTRA_OPERATION = "operationId"; const val EXTRA_SESSION = "editorSession"; const val EXTRA_RETRY = "retry"; private const val CHANNEL = "odicto-recording"; private const val TAG = "OdictoCapture"
        private const val FINISH_FLUSH_MS = 10_000L
        private const val REPLAY_STEP_MS = 20L
        /** A provider that takes nothing for this long while a kept recording is sent. */
        private const val REPLAY_STALL_MS = 10_000L
        /** The events that carry the words so far. */
        private val WORDS = setOf("interim", "final", "result")
        private const val BYTES_PER_SECOND = 32_000L
        /** The longest recording: what one request to a provider may carry. */
        private const val LIMIT_BYTES = 295 * BYTES_PER_SECOND
        private const val WARNING_BYTES = 265 * BYTES_PER_SECOND
        /**
         * Android gives an app pure zeros when the microphone is switched off or another app has it. A microphone that works is
         * never that quiet, not even in a silent room, but it may need a moment to open.
         */
        private const val MUTED_BYTES = BYTES_PER_SECOND * 6 / 5
        private const val MUTED = "No sound. The microphone may be muted or in use."
        private const val NOT_ALLOWED = "Open Odicto and allow the microphone."
        /** How a recording reaches its provider. Only a test puts something else here. */
        internal var connection = VoiceTransportFactory { config, operation, editor, event, log -> DirectVoiceTransport(config, operation, editor, event, log = log) }
    }
}
