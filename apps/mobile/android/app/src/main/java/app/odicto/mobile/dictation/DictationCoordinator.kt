package app.odicto.mobile.dictation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class DeliveryResult(val editorSession: Long, val operationId: String?, val outcome: DeliveryOutcome) : DictationState

object DictationCoordinator {
    private val sequence = AtomicLong()
    private val mutableState = MutableStateFlow<DictationState>(DictationState.Idle)
    val state = mutableState.asStateFlow()
    var activeEditorSession: Long? = null
        private set
    private val targets = linkedMapOf<String, DictationTarget>()
    private var operation: Long? = null
    var aiSelection: AiSelection? = null
        private set
    private var selectionChanged = false
    /** Where the cursor was before Odicto itself highlighted the whole field for AI. Null when the user picked the range. */
    private var cursorBeforeHighlight: Int? = null
    /**
     * Until the field reports that highlight, its reports are older than the recording: a letter typed just before it. A move
     * that is missed here changes nothing, because [deliver] writes only over the very text that AI was given, read again.
     */
    private var highlightReported = true
    private var live = false
    private var liveTarget: DictationTarget? = null

    val busy get() = operation != null
    val protectedField = MutableStateFlow(false)
    val keyboardVisible = MutableStateFlow(false)
    /** Screen geometry only: lets the bubble avoid covering the IME's controls. */
    val keyboardTopPx = MutableStateFlow<Int?>(null)

    fun registerTarget(target: DictationTarget) { targets[target.id] = target }

    fun unregisterTarget(id: String) {
        targets.remove(id)?.endLive()
        if (id == DictationTarget.IME) editorClosed()
    }

    /** The Odicto IME is the only insertion channel, so selection context and Live composing stay native. */
    private fun target(): DictationTarget? = targets[DictationTarget.IME]

    /** Re-resolve the focused field. Events are the normal trigger, but a restarted process can miss them. */
    fun refreshTarget() { target()?.refresh() }

    fun selectionUpdated(start: Int, end: Int) {
        val captured = aiSelection ?: return
        if (minOf(start, end) == minOf(captured.start, captured.end) && maxOf(start, end) == maxOf(captured.start, captured.end)) highlightReported = true
        else if (highlightReported) selectionChanged = true
    }

    private var requestId: String? = null
    private var requestTarget: DictationTarget? = null
    private var requestIdentity: Any? = null
    private var requestSelectionVersion = 0L
    private var deliveredId: String? = null

    /** Whether [deliver] is done with this operation. Its words may be in the field, so it can no longer be cancelled, only reported. */
    fun delivered(operationId: String) = operationId.isNotEmpty() && operationId == deliveredId

    fun deliver(session: Long, text: String, operationId: String? = requestId): DeliveryOutcome {
        if (operation != session || operationId != requestId) return DeliveryOutcome.REJECTED_STALE
        val target = target()
        val selection = aiSelection
        val refused = if (live) DeliveryOutcome.TYPING_STOPPED else DeliveryOutcome.REJECTED_STALE
        // Once the app was asked to write, an error no longer means that nothing was written.
        var asked = false
        val outcome = try {
            // Raw never reads the field, so its proof is that no cursor report came. AI holds a stronger one: the very text it
            // read is still selected. Its own highlight causes a report too, and that one must not count as a change.
            val moved = if (selection == null) !live && target?.selectionVersion != requestSelectionVersion
                else selectionChanged || !selection.matches(target?.readSelection())
            if (!canInsert(session) || target !== requestTarget || target?.identity != requestIdentity || moved) refused
            else {
                asked = true
                if (live) { if (liveTarget?.writeLive(text, true) == true) DeliveryOutcome.ACCEPTED_UNVERIFIED else refused }
                else target?.deliver(text) ?: refused
            }
        } catch (_: Exception) { if (asked) DeliveryOutcome.ACCEPTED_UNVERIFIED else refused }
        deliveredId = operationId
        mutableState.value = DeliveryResult(session, operationId, outcome)
        release(nothingWritten = outcome == refused)
        return outcome
    }

    /** Ends the operation without writing: a part of these words already stands in a field. They go to Copy. */
    fun withhold(session: Long, operationId: String): DeliveryOutcome {
        if (operation != session || operationId != requestId) return DeliveryOutcome.REJECTED_STALE
        deliveredId = operationId
        mutableState.value = DeliveryResult(session, operationId, DeliveryOutcome.TYPING_STOPPED)
        release(nothingWritten = true)
        return DeliveryOutcome.TYPING_STOPPED
    }

    /** Looks, for a moment, whether the field shows what [deliver] just wrote. It only reads: nothing is ever written twice. */
    suspend fun confirm(outcome: DeliveryOutcome): DeliveryOutcome =
        if (outcome == DeliveryOutcome.ACCEPTED_UNVERIFIED && target()?.showsDelivered() == true) DeliveryOutcome.CONFIRMED else outcome

    /**
     * Ends the operation. When nothing was written, a whole-field highlight that Odicto made goes away and the cursor
     * returns to its place: the next key would otherwise replace everything in the field. A selection that the user made,
     * or changed meanwhile, is left as it is.
     */
    private fun release(nothingWritten: Boolean) {
        endLive()
        val cursor = cursorBeforeHighlight
        val highlight = aiSelection
        val target = requestTarget?.takeIf { it === target() && it.identity == requestIdentity }
        operation = null; aiSelection = null; requestId = null; requestTarget = null; requestIdentity = null; cursorBeforeHighlight = null
        if (nothingWritten && cursor != null && highlight != null && !selectionChanged && highlight.matches(target?.readSelection())) target?.placeCursor(cursor)
    }

    fun editorReady(): Long = sequence.incrementAndGet().also {
        activeEditorSession = it
        protectedField.value = false
        if (!busy) mutableState.value = DictationState.Ready(it)
    }

    fun editorClosed(protected: Boolean = false) {
        activeEditorSession = null
        protectedField.value = protected
        if (!busy) mutableState.value = DictationState.Idle
    }

    fun start(session: Long, selectionAware: Boolean = false, operationId: String = java.util.UUID.randomUUID().toString()): Boolean {
        if (activeEditorSession != session || busy || protectedField.value) return false
        val target = target()
        var selection: AiSelection? = null
        var cursor: Int? = null
        if (selectionAware) {
            selection = target?.readSelection()
            // Nothing highlighted: AI works on the whole field, and the highlight shows the user what it will rewrite.
            if (selection?.text.isNullOrEmpty()) {
                if (target?.selectAll() == true) cursor = selection?.start
                selection = target?.readSelection()
            }
            if (selection?.valid != true) { cursor?.let { target?.placeCursor(it) }; return false }
        }
        aiSelection = selection; selectionChanged = false
        cursorBeforeHighlight = cursor.takeUnless { selection?.text.isNullOrEmpty() }; highlightReported = cursorBeforeHighlight == null
        operation = session; requestId = operationId; requestTarget = target; requestIdentity = target?.identity; requestSelectionVersion = target?.selectionVersion ?: 0
        mutableState.value = DictationState.Recording(session)
        return true
    }

    fun process(session: Long, operationId: String? = requestId) { if (operation == session && operationId == requestId) mutableState.value = DictationState.Processing(session) }
    fun canInsert(session: Long) = activeEditorSession == session && operation == session && mutableState.value is DictationState.Processing && !protectedField.value
    fun complete(session: Long) { if (operation == session) mutableState.value = DictationState.Failed("Insertion unverified") }
    fun fail(reason: String) { release(nothingWritten = true); mutableState.value = DictationState.Failed(reason) }
    fun cancel() { release(nothingWritten = true); mutableState.value = activeEditorSession?.let { DictationState.Ready(it) } ?: DictationState.Idle }

    fun beginLive(): Boolean {
        val selected = target() ?: return false
        live = selected.beginLive()
        liveTarget = selected.takeIf { live }
        return live
    }

    fun stream(session: Long, text: String, operationId: String? = requestId): Boolean = operationId == requestId && live && target() === requestTarget && requestTarget?.identity == requestIdentity && operation == session && activeEditorSession == session && !protectedField.value && liveTarget?.writeLive(text, false) == true

    /** The field no longer holds what Live typed. Nothing more is written, and [deliver] can only refuse: the words go to Copy. */
    fun stopLive(session: Long, operationId: String) {
        if (operation != session || operationId != requestId) return
        liveTarget?.endLive(); liveTarget = null
    }

    suspend fun awaitLiveReady(session: Long, operationId: String): Boolean {
        fun valid() = operationId == requestId && live && target() === requestTarget &&
            requestTarget?.identity == requestIdentity && operation == session &&
            activeEditorSession == session && !protectedField.value
        return valid() && liveTarget?.awaitLiveReady() == true && valid()
    }

    private fun endLive() { if (live) liveTarget?.endLive(); live = false; liveTarget = null }
}
