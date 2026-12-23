package app.odicto.mobile.ime

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import app.odicto.mobile.dictation.DeliveryOutcome
import app.odicto.mobile.dictation.DictationCoordinator
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.dictation.VoiceUi
import app.odicto.mobile.storage.VoicePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * The real keyboard service connected to a text field that behaves the way Android's own does. A write changes the
 * text at once, a read answers from the text as it is now, and the report about a moved cursor reaches the keyboard
 * later, in order. Only the microphone and the provider are missing: [deliver] stands in for the provider's answer.
 */
internal class HostedEditor(
    initial: String,
    cursor: Int = initial.length,
    selectionEnd: Int = cursor,
    type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
) : AutoCloseable {
    private val owner = Robolectric.buildService(OdictoImeService::class.java).create()
    private val main = Handler(Looper.getMainLooper())
    private val content: Editable = Editable.Factory.getInstance().newEditable(initial).also { Selection.setSelection(it, cursor, selectionEnd) }
    private val previousVoice = VoiceSession.state.value
    private val previousSettings = VoicePreferences.state.value
    private var reported = cursor to selectionEnd
    val service: OdictoImeService = owner.get()
    val text get() = content.toString()
    val selection get() = Selection.getSelectionStart(content) to Selection.getSelectionEnd(content)
    val connection = Connection()

    init {
        VoiceSession.update { VoiceUi() }
        val info = EditorInfo().apply { inputType = type; packageName = "host.app"; initialSelStart = cursor; initialSelEnd = selectionEnd }
        service.onCreateInputMethodInterface().startInput(connection, info)
        settle()
    }

    /** Lets everything that is due on the main thread happen, the field's late reports included. */
    fun settle() = shadowOf(Looper.getMainLooper()).idle()

    /** The user puts the cursor, or a selection, somewhere else by hand. */
    fun touch(start: Int, end: Int = start) { Selection.setSelection(content, start, end); report(); settle() }

    fun type(value: String) { connection.commitText(value, 1); settle() }

    /** Starts a dictation as the microphone button does, without a microphone behind it. */
    fun startVoice(mode: String) {
        VoicePreferences.update(service) { it.copy(mode = mode) }
        VoiceSession.start(service)
        settle()
    }

    /** The finger lifts, and the provider answers with [text]. What follows is what the recording service does with it. */
    fun deliver(text: String): DeliveryOutcome {
        VoiceSession.finish(service)
        var outcome: DeliveryOutcome? = null
        CoroutineScope(Dispatchers.Main.immediate).launch {
            val result = DictationCoordinator.confirm(DictationCoordinator.deliver(VoiceSession.session, text, VoiceSession.operationId))
            VoiceSession.completed(VoiceSession.operationId, text, result)
            outcome = result
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        return checkNotNull(outcome) { "the delivery never ended" }
    }

    private fun report() { main.post {
        val now = selection
        if (now == reported) return@post
        val before = reported
        reported = now
        service.onUpdateSelection(before.first, before.second, now.first, now.second,
            BaseInputConnection.getComposingSpanStart(content), BaseInputConnection.getComposingSpanEnd(content))
    } }

    override fun close() {
        VoiceSession.transportActive = false
        DictationCoordinator.cancel()
        owner.destroy()
        VoicePreferences.update(service) { previousSettings }
        VoiceSession.update { previousVoice }
    }

    inner class Connection : BaseInputConnection(View(service), true) {
        /** False behaves like an app that takes text but never answers a question about it. */
        var readable = true
        /** True behaves like an app that accepts text and then throws it away, as a full field does. */
        var drops = false
        /** Above zero behaves like an app that carries out what it accepted only a few frames later, still in order. */
        var appliesAfterMs = 0L
        /** Every text that Live put into its composing range, in order. */
        val composed = mutableListOf<String>()
        private fun edit(change: () -> Boolean): Boolean {
            if (appliesAfterMs == 0L) return change().also { report() }
            main.postDelayed({ change(); report() }, appliesAfterMs)
            return true
        }
        override fun getEditable(): Editable = content
        override fun commitText(text: CharSequence?, newCursorPosition: Int) = drops || edit { super@Connection.commitText(text, newCursorPosition) }
        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            composed.add(text.toString())
            return edit { super@Connection.setComposingText(text, newCursorPosition) }
        }
        override fun finishComposingText() = edit { super@Connection.finishComposingText() }
        override fun setSelection(start: Int, end: Int) = edit { super@Connection.setSelection(start, end) }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = edit { super@Connection.deleteSurroundingText(beforeLength, afterLength) }
        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) = edit { super@Connection.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
        override fun performContextMenuAction(id: Int): Boolean {
            if (id == android.R.id.selectAll) { Selection.selectAll(content); report() }
            return true
        }
        override fun getTextBeforeCursor(length: Int, flags: Int) = if (readable) super.getTextBeforeCursor(length, flags) else null
        override fun getTextAfterCursor(length: Int, flags: Int) = if (readable) super.getTextAfterCursor(length, flags) else null
        override fun getSelectedText(flags: Int) = if (readable) super.getSelectedText(flags) else null
        override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int) = if (readable) super.getSurroundingText(beforeLength, afterLength, flags) else null
    }
}
