package app.odicto.mobile.ime

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import app.odicto.mobile.R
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
 * [openKeyboard] adds the typing area, for tests that press its keys.
 */
internal class HostedEditor(
    initial: String,
    cursor: Int = initial.length,
    selectionEnd: Int = cursor,
    private var type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
    /** What else the app says about its field, such as what its Enter key does. */
    private var describe: EditorInfo.() -> Unit = {},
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
    var connection = Connection()
        private set
    /**
     * An app that writes its own text into the field after every change, as one that formats a number does. Android
     * then starts the same field again, see [replaceText].
     */
    var rewrites: ((String) -> String)? = null
    private var rewritten = initial
    private lateinit var root: View
    private var pressedAt = 0L
    private class Finger(val id: Int, var at: Pair<Float, Float>)
    /** The fingers on the keys, in the order in which they came down. */
    private val fingers = mutableListOf<Finger>()

    init {
        VoiceSession.update { VoiceUi() }
        service.onCreateInputMethodInterface().startInput(connection, info())
        settle()
    }

    private fun info() = EditorInfo().apply {
        inputType = type; packageName = "host.app"
        initialSelStart = selection.first; initialSelEnd = selection.second
        describe()
    }

    /**
     * The app puts [value] in the field itself, with the cursor at [cursor]. Android starts the field again on a new
     * connection, and that start is the only report of the new cursor. A web page or a Compose screen moves between
     * two of its fields in the same way.
     */
    fun replaceText(value: String, cursor: Int = value.length, type: Int = this.type, describe: EditorInfo.() -> Unit = this.describe) {
        content.replace(0, content.length, value)
        Selection.setSelection(content, cursor)
        reported = selection
        rewritten = value
        this.type = type
        this.describe = describe
        connection = Connection().also { it.appliesAfterMs = connection.appliesAfterMs }
        service.onCreateInputMethodInterface().restartInput(connection, info())
        if (::root.isInitialized) { service.onStartInputView(service.currentInputEditorInfo, true); layOut() }
    }

    /** Shows the keyboard with its typing area open, on a screen as wide as a phone's. */
    fun openKeyboard() {
        root = service.onCreateInputView()
        service.onStartInputView(service.currentInputEditorInfo, false)
        if (keys.showsLetters()) root.findViewById<View>(R.id.ime_keyboard_toggle).performClick()
        layOut()
        settle()
    }

    private val keys: OdictoKeyboardView get() = root.findViewById(R.id.ime_keyboard)
    fun <V : View> view(id: Int): V = root.findViewById(id)

    fun layOut() {
        val density = service.resources.displayMetrics.density
        root.measure(View.MeasureSpec.makeMeasureSpec((360 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((800 * density).toInt(), View.MeasureSpec.AT_MOST))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    /** The key with this name on the page that shows now, or null. */
    fun key(name: String): View? = (0 until keys.childCount).map { keys.getChildAt(it) as ViewGroup }
        .flatMap { row -> (0 until row.childCount).map(row::getChildAt) }.firstOrNull { it.contentDescription == name }

    private fun centre(name: String): Pair<Float, Float> {
        if (root.isLayoutRequested) layOut()
        val key = checkNotNull(key(name)) { "no key \"$name\" on this page" }
        val row = key.parent as View
        return (row.left + key.left + key.width / 2f) to (row.top + key.top + key.height / 2f)
    }

    /** Sends [action] for the finger at [index], with every other finger where it rests. */
    private fun send(action: Int, index: Int = fingers.lastIndex) {
        val properties = fingers.map { MotionEvent.PointerProperties().apply { id = it.id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val places = fingers.map { MotionEvent.PointerCoords().apply { x = it.at.first; y = it.at.second; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(pressedAt, SystemClock.uptimeMillis(), action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            fingers.size, properties.toTypedArray(), places.toTypedArray(), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { keys.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    /** A finger goes down on a key and stays there until [lift]. A second one can come down beside it. */
    fun press(name: String) {
        val at = centre(name)
        fingers += Finger((fingers.maxOfOrNull { it.id } ?: -1) + 1, at)
        if (fingers.size == 1) { pressedAt = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN) }
        else send(MotionEvent.ACTION_POINTER_DOWN)
    }

    /** The finger moves to another key in small steps, as a swipe does. */
    fun slideTo(name: String) {
        val finger = fingers.last()
        val from = finger.at
        val to = centre(name)
        for (step in 1..8) {
            pause(4)
            finger.at = (from.first + (to.first - from.first) * step / 8f) to (from.second + (to.second - from.second) * step / 8f)
            // A move speaks for every finger, so it carries no index.
            send(MotionEvent.ACTION_MOVE, 0)
        }
    }

    /** The finger that came down last leaves the keys. */
    fun lift() {
        send(if (fingers.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP)
        fingers.removeAt(fingers.lastIndex)
    }

    /** The finger that came down first leaves the keys, and the others stay. */
    fun liftFirst() {
        send(MotionEvent.ACTION_POINTER_UP, 0)
        fingers.removeAt(0)
    }

    /** One quick tap on each key, with all that follows from it. */
    fun tap(vararg names: String) = names.forEach { press(it); lift(); pause(60) }

    fun pause(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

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
        rewrites?.let { rewrite -> if (text != rewritten) replaceText(rewrite(text)) }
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
        /** True behaves like an app that writes the text and then answers that it did not. */
        var saysNo = false
        /** Above zero behaves like an app that carries out what it accepted only a few frames later, still in order. */
        var appliesAfterMs = 0L
        /** Every text that Live put into its composing range, in order. */
        val composed = mutableListOf<String>()
        /** Every key that was sent as a key, by its code. */
        val pressedKeys = mutableListOf<Int>()
        /** Every action that the Enter key asked the app for, by its code. */
        val actions = mutableListOf<Int>()
        override fun performEditorAction(actionCode: Int): Boolean { actions += actionCode; return true }
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) pressedKeys += event.keyCode
            return true
        }
        private fun edit(change: () -> Boolean): Boolean {
            if (appliesAfterMs > 0L) main.postDelayed({ apply(change) }, appliesAfterMs) else apply(change)
            return true
        }
        /** Android drops what still arrives on a connection the field has left. */
        private fun apply(change: () -> Boolean) {
            if (this@HostedEditor.connection !== this) return
            change()
            report()
        }
        override fun getEditable(): Editable = content
        override fun commitText(text: CharSequence?, newCursorPosition: Int) = drops || edit { super@Connection.commitText(text, newCursorPosition) } && !saysNo
        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            composed.add(text.toString())
            return edit { super@Connection.setComposingText(text, newCursorPosition) }
        }
        override fun finishComposingText() = edit { super@Connection.finishComposingText() } && !saysNo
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
