package app.odicto.mobile.dictation

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.odicto.mobile.recording.AudioCaptureService
import app.odicto.mobile.storage.VoicePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.*

enum class HistoryPersistence { PENDING, SAVED, FAILED }

data class VoiceUi(val phase: String = "idle", val mode: String = "ai", val locked: Boolean = false, val finalText: String = "", val interim: String = "", val message: String = "", val level: Float = 0f, val resultId: String = "", val inserted: Boolean = false, val delivery: DeliveryOutcome? = null, val historyPersistence: HistoryPersistence? = null,
    /** A failed dictation is still in memory: [VoiceSession.retry] can send it again. */
    val canRetry: Boolean = false) {
    val active get() = phase == "connecting" || phase == "recording"
    val busy get() = active || phase == "processing"
    /** Ends a result or notice preview. A stale timer must never clear a newer result, a notice, or a live session. */
    /**
     * Ends a failure message once it has been on screen long enough to read. A retained result stays (it
     * is the user's text, still copyable); only the message goes. A newer state is never touched.
     */
    fun expireError(expectedMessage: String): VoiceUi = when {
        phase != "error" || message != expectedMessage -> this
        finalText.isNotBlank() || interim.isNotBlank() -> copy(phase = "idle", message = "", locked = false, level = 0f)
        else -> VoiceUi(mode = mode, canRetry = canRetry)
    }
    /** The words so far, as one text. */
    val words get() = listOf(finalText, interim).filter { it.isNotBlank() }.joinToString(" ")
    /** Shows [earlier] when more was understood then: a retry never takes words away from Copy. */
    fun atLeast(earlier: String) = if (earlier.length > words.length) copy(finalText = earlier, interim = "") else this
    /** True when [other] differs from this state in the microphone level only (a meter tick). */
    fun sameExceptLevel(other: VoiceUi): Boolean = copy(level = other.level) == other
    fun expireResult(expectedId: String): VoiceUi = when {
        expectedId.isEmpty() || resultId != expectedId -> this
        phase == "done" && inserted -> VoiceUi(mode = mode)
        phase == "notice" -> if (finalText.isEmpty() && interim.isEmpty()) VoiceUi(mode = mode, canRetry = canRetry) else copy(phase = "idle", message = "", resultId = "")
        else -> this
    }
}
object VoiceSession {
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var previewExpiry: Job? = null
    /** How long an error or notice stays before it resets itself. Raised for users who ask for more time to read. */
    var messageLifetimeMs: Long = MESSAGE_LIFETIME_MS
    const val MESSAGE_LIFETIME_MS = 5_000L
    private const val KEPT_CHECK_MS = 30_000L
    /** How most failure messages end. With a kept recording the user need not speak again, so the message says what to tap. */
    private val TRY_AGAIN = Regex("[Tt]ry again\\.$")
    private val mutable = MutableStateFlow(VoiceUi())
    val state = mutable.asStateFlow()
    var session: Long = -1; private set
    var transportActive = false
    fun update(transform: (VoiceUi) -> VoiceUi) { mutable.value = transform(mutable.value) }
    var operationId: String = ""; private set
    fun owns(id: String) = id.isNotEmpty() && operationId == id
    fun completed(id: String, output: String, outcome: DeliveryOutcome) {
        if (!owns(id)) return
        previewExpiry?.cancel()
        val inserted = outcome == DeliveryOutcome.CONFIRMED
        update { it.copy(phase = "done", finalText = output, interim = "", level = 0f, resultId = id, inserted = inserted, delivery = outcome, historyPersistence = HistoryPersistence.PENDING,
            message = when (outcome) {
                DeliveryOutcome.CONFIRMED -> "Text inserted"
                DeliveryOutcome.ACCEPTED_UNVERIFIED -> "Check the field · Tap Copy if the text is missing"
                DeliveryOutcome.REJECTED_STALE -> "The field changed, so nothing was typed · Copy your text"
                DeliveryOutcome.TYPING_STOPPED -> "Typing stopped early · Copy has all your words"
            }) }
    }
    fun historyPersisted(id: String, saved: Boolean) {
        update { if (it.resultId != id || !owns(id) || it.phase != "done") it else
            it.copy(historyPersistence = if (saved) HistoryPersistence.SAVED else HistoryPersistence.FAILED, message = it.message + if (saved) " · Saved to history" else " · Not saved to history") }
        if (saved && mutable.value.resultId == id && mutable.value.inserted) {
            previewExpiry?.cancel()
            previewExpiry = previewScope.launch { delay(2_000); update { it.expireResult(id) } }
        }
    }
    private var kept: KeptRecording? = null
    private var keptExpiry: Job? = null
    /** The dictation that a retry sends again, and whether the user deleted it since: then it may finish, but it is not kept once more. */
    private var resent = ""
    private var resentDeleted = false
    internal fun deletedWhileSent(id: String) = resentDeleted && resent == id
    /** Keeps a failed dictation for [retry], in place of an older one. */
    internal fun keep(recording: KeptRecording) {
        eraseKept()
        if (recording.leftMs <= 0 || deletedWhileSent(recording.operation)) { recording.sound.wipe(); return }
        kept = recording
        keptExpiry = previewScope.launch {
            // A timer stands still while the phone sleeps, so this one looks at the clock again and again.
            while (recording.leftMs > 0) delay(minOf(recording.leftMs, KEPT_CHECK_MS))
            eraseKept()
        }
    }
    /** Hands the kept recording over to the one that sends it again. Null when its time is over. */
    internal fun takeKept(): KeptRecording? {
        val recording = kept ?: return null
        if (recording.leftMs <= 0) { eraseKept(); return null }
        kept = null; keptExpiry?.cancel()
        return recording
    }
    private fun eraseKept() {
        keptExpiry?.cancel(); kept?.sound?.wipe(); kept = null
        update { it.copy(canRetry = false) }
    }
    fun start(context: Context, locked: Boolean = false) = begin(context, locked, null)
    /**
     * Sends the kept recording again, with the mode, the keys and the field of this moment and all the checks before the words are
     * written. It differs from a new dictation only in its sound, which comes from memory and not from the microphone.
     */
    fun retry(context: Context) {
        val recording = kept ?: return
        // Its time ran out while the phone slept. The words that were understood stay for Copy.
        if (recording.leftMs <= 0) { eraseKept(); showError(NO_LONGER_KEPT) } else begin(context, false, recording)
    }
    internal const val NO_LONGER_KEPT = "The recording is no longer kept. Please speak again."
    private fun begin(context: Context, locked: Boolean, again: KeptRecording?) {
        if (mutable.value.busy || transportActive) return
        val editor = DictationCoordinator.activeEditorSession ?: return
        val id = again?.operation ?: java.util.UUID.randomUUID().toString()
        if (!DictationCoordinator.start(editor, VoicePreferences.state.value.mode == "ai", id)) {
            showError("AI cannot read this field. Use Raw here, or select up to 20,000 characters.")
            return
        }
        session = editor; operationId = id
        resent = again?.operation.orEmpty(); resentDeleted = false
        if (VoicePreferences.state.value.mode == "live" && again?.partlyTyped != true && !DictationCoordinator.beginLive()) {
            fail("Live cannot type in this field. Try Raw."); return
        }
        transportActive = true
        if (again == null) {
            eraseKept()
            mutable.value = VoiceUi("connecting", VoicePreferences.state.value.mode, locked, message = "Connecting…")
        } else {
            mutable.value = VoiceUi("processing", VoicePreferences.state.value.mode, message = "Sending your recording again…")
            DictationCoordinator.process(editor, id)
        }
        try { ContextCompat.startForegroundService(context, Intent(context, AudioCaptureService::class.java).setAction(AudioCaptureService.ACTION_START).putExtra(AudioCaptureService.EXTRA_SESSION, editor).putExtra(AudioCaptureService.EXTRA_OPERATION, id).putExtra(AudioCaptureService.EXTRA_RETRY, again != null)) }
        catch (_: Exception) { transportActive = false; fail("Open Odicto and allow microphone access, or use the keyboard mic.") }
    }
    fun lock() { if (mutable.value.active) update { it.copy(locked = true) } }
    fun mode(context: Context, mode: String) {
        if (mutable.value.busy || mode !in listOf("raw", "ai", "live")) return
        // Only the mode changes. The recording itself highlights what AI will rewrite: a field left highlighted here would lose
        // all its text to the next key.
        VoicePreferences.update(context) { it.copy(mode = mode) }; update { it.copy(mode = mode) }
    }
    fun finish(context: Context, message: String = "Finishing…") {
        if (!mutable.value.active) return
        update { it.copy(phase = "processing", locked = false, level = 0f, message = message) }
        DictationCoordinator.process(session, operationId)
        // A rejected background service start means the capture service is already gone, not that the
        // process may die: resolve the session locally instead of throwing on the main thread.
        if (!command(context, AudioCaptureService.ACTION_STOP)) { transportActive = false; fail("Recording service stopped. Start again in the intended field.") }
    }
    fun cancel(context: Context) {
        // The words are written, and the keyboard is only looking for them: the result comes in a moment.
        if (!mutable.value.busy || DictationCoordinator.delivered(operationId)) return
        if (!command(context, AudioCaptureService.ACTION_CANCEL)) transportActive = false
        DictationCoordinator.cancel(); operationId = ""; eraseKept(); mutable.value = VoiceUi(mode = VoicePreferences.state.value.mode)
    }
    /**
     * The user deleted a dictation from the history: [id], or every one of them when it is null. The microphone's copy of the
     * same text, kept for its Copy button, goes too, and so does a recording kept for Retry. A dictation that is still running is
     * not touched.
     */
    fun forget(id: String? = null) {
        // Live can refuse a field after a failure: the newest dictation is then another one, and the text and the sound are still of [id].
        val shown = id == null || owns(id) || kept?.operation == id
        if (id == null || kept?.operation == id) eraseKept()
        if (id == null || resent == id) resentDeleted = true
        if (mutable.value.busy || !shown) return
        previewExpiry?.cancel()
        mutable.value = VoiceUi(mode = mutable.value.mode)
    }
    /** Cancel in the notification. It can come just after a failure, when the recording is already kept. */
    internal fun discard() { DictationCoordinator.cancel(); eraseKept(); mutable.value = VoiceUi(mode = VoicePreferences.state.value.mode) }
    fun fail(message: String) {
        previewExpiry?.cancel()
        DictationCoordinator.fail(message)
        showError(message)
    }

    /** Shows a failure, then resets it after [messageLifetimeMs]: nobody has to dismiss a stale error. */
    private fun showError(reason: String) {
        previewExpiry?.cancel()
        val message = if (kept == null) reason else reason.replace(TRY_AGAIN) { if (it.value.startsWith("T")) "Tap Retry." else "tap Retry." }
        update { it.copy(phase = "error", locked = false, level = 0f, message = message, resultId = "", canRetry = kept != null).atLeast(kept?.words.orEmpty()) }
        previewExpiry = previewScope.launch {
            delay(messageLifetimeMs)
            update { it.expireError(message) }
        }
    }

    /** A short explanation that clears itself, for taps that cannot start a recording. */
    fun notice(message: String) {
        previewExpiry?.cancel()
        val id = "notice"
        update { it.copy(phase = "notice", locked = false, level = 0f, message = message, resultId = id, inserted = false) }
        previewExpiry = previewScope.launch {
            delay(messageLifetimeMs)
            update { it.expireResult(id) }
        }
    }
    /** Android refuses background service starts; the bubble runs in the background while the capture service can already be gone. */
    private fun command(context: Context, action: String): Boolean = try {
        context.startService(Intent(context, AudioCaptureService::class.java).setAction(action).putExtra(AudioCaptureService.EXTRA_OPERATION, operationId)); true
    } catch (_: Exception) { false }
}
