package app.odicto.mobile.ime

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.odicto.mobile.BuildConfig
import app.odicto.mobile.R
import app.odicto.mobile.dictation.DictationCoordinator
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.overlay.VoiceControlView
import app.odicto.mobile.storage.PersonalDictionary
import app.odicto.mobile.storage.VoicePreferences
import kotlin.math.abs

/**
 * Owns the Odicto keyboard: which page is showing, what each key does to the editor, and when a
 * capability is allowed to act.
 *
 * All editor mutation goes through here so one place finishes composing text before a write. Cursor
 * gestures are refused while a voice request is running or an AI selection is captured: moving the
 * cursor mid-request would invalidate the selection the answer is meant to replace and would leave a
 * stale composing range behind during Live typing.
 */
class KeyboardController(
    private val service: OdictoImeService,
    private val root: View,
    private val connectionProvider: () -> InputConnection? = { service.currentInputConnection },
) {
    private val context: Context = root.context
    private val keyboard: OdictoKeyboardView = root.findViewById(R.id.ime_keyboard)
    /** The always-visible header row. It shares every key handler with [keyboard]. */
    private val quickKeys: OdictoKeyboardView = root.findViewById(R.id.ime_quick_keys)
    private val keyViews = listOf(keyboard, quickKeys)
    private val functionRow: LinearLayout = root.findViewById(R.id.function_row)
    private val emojiPanel: LinearLayout = root.findViewById(R.id.emoji_panel)
    private val clipboardPanel: LinearLayout = root.findViewById(R.id.clipboard_panel)
    /** The running icon tint fade of each dock segment, so a quick reopen replaces it instead of fighting it. */
    private val dockTints = mutableMapOf<Int, android.animation.ValueAnimator>()
    private val noticeBanner: TextView = root.findViewById(R.id.ime_notice)
    /** Hidden while the keys are folded away; the notice banner is in it. */
    private val typingArea: View = root.findViewById(R.id.ime_typing_area)
    private val handler = Handler(Looper.getMainLooper())
    private val clipboard = ClipboardPanel(context)
    private var editGeneration = 0L
    private var heldLetter: HeldLetter? = null
    /** [connection] changes when the app starts the same field again while the letter is held. */
    private class HeldLetter(val spec: OdictoKeyboardView.KeySpec, var connection: InputConnection, val end: Int, val text: String, val generation: Long)

    private var editorInfo: EditorInfo? = null
    private var selectionStart = -1
    private var selectionEnd = -1
    private var cursorWindow: Pair<String, Int>? = null
    private var cursorConnection: InputConnection? = null
    private var cursorMovedAt = 0L
    private val cursorAcknowledgments = ArrayDeque<Int>()
    private var voiceControl: VoiceControlView? = null
    private var lastNotice = 0L
    /** The space before the cursor: typed, or [GIVEN] with a word from the strip. [NONE] once anything else happens. */
    private enum class LastSpace { NONE, TYPED, GIVEN }
    private var lastSpace = LastSpace.NONE
    private var emojiPage: String = PAGE_RECENT
    private var fadeNextEmojiPage = false
    private val editorTail = EditorTail()
    private var enterKind = ImeActions.Kind.NEWLINE
    private var enterCode = EditorInfo.IME_ACTION_NONE
    /** The field takes more than one line, so a hold on its action key types a new line. */
    private var enterNewLine = false
    private var deleteBurst = false
    private var deleteConnection: InputConnection? = null
    private val editorSession = EditorSessionState()
    private val deleteRepeat = DeleteRepeatCoordinator()
    /** Whether the next letter is a capital by itself. Null when only the text before the cursor can tell. */
    private var sentenceCap: Boolean? = null
    private val hideNoticeTask = Runnable { hideNotice() }
    private var appearance: Triple<String, String, Int>? = null
    private var typingExpanded = false
    private var spellingWord: SpellingWord? = null
    private var keepOriginal: SpellingWord? = null
    private data class CorrectionUndo(val original: String, val replacement: SpellingWord)
    private var correctionUndo: CorrectionUndo? = null
    private val spellingStrip = SpellingStrip(root.findViewById(R.id.ime_suggestions), ::chooseSpelling,
        keep = ::keepTyped, undo = { feedback(); undoSpelling() }, covered = ::onAssistanceCovered,
        chooseGlide = { word -> if (!chooseGlide(word)) refreshSpelling() },
        learn = ::learnWord)
    private val assistance: View = root.findViewById(R.id.ime_assistance)
    private val pasteSlot: View = root.findViewById(R.id.ime_paste)
    private val contentSlot: View = root.findViewById(R.id.ime_content)
    private val pasteChip = PasteChip(root.findViewById(R.id.ime_paste), ::pasteSuggested, ::dismissPaste)
    /** None in fields that hold an identifier (email, address, user name): no capital is added there. */
    private var capitals = TypingAssist.Capitals.NONE
    private var capsProbedAt = -1L
    private var queuedCapsProbe = -1L
    private val capsProbe = Runnable {
        queuedCapsProbe = -1L
        probeCapital()
    }
    private var assistanceCovered = false
    private var pasteTimer: Runnable? = null

    /**
     * The last glided word while it is still exactly the text before the cursor: [text] is what was
     * inserted (with its automatic leading space, when [spaced]) and starts at [start]. Any key, cursor
     * move, focus change, collapse, voice or Polish ends it (see [currentGlide]). While it lasts, one
     * Backspace removes the whole word and the other [words] can replace it.
     */
    private data class GlideCommit(
        val connection: InputConnection,
        val epoch: Long,
        val generation: Long,
        val start: Int,
        val text: String,
        val spaced: Boolean,
        val words: List<String>,
        val chosen: String,
        val title: Boolean,
        val capsLock: Boolean,
        /** The word among [words] read from the path's corners that no list holds, until it is saved. */
        val unknown: String? = null,
    )
    private var lastGlide: GlideCommit? = null

    fun refreshAppearance() {
        refreshSpelling()
        val settings = VoicePreferences.state.value
        val next = Triple(settings.keys.keySize, settings.keys.keyFont, VoicePreferences.toleranceOf(settings))
        if (appearance == next) return
        appearance = next
        cancelTouch()
        keyViews.forEach { it.refreshAppearance() }
    }

    init {
        quickKeys.useQuickRow()
        keyboard.setHoldChoiceListener(::holdChoice)
        keyboard.setDeferredLetterListener(::deferredLetter)
        keyboard.setAutoShiftRefusedListener { sentenceCap = false }
        keyboard.setGlideListener(::onGlide)
        root.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) keyViews.forEach { it.cancelTouch() }
        }
        keyViews.forEach { view ->
            view.setOnKeyListener(::onKey)
            view.setBackspaceReleaseListener { finishDeleteBurst(); syncAutoShift() }
            view.setBackspaceRepeatGate(::prepareDeleteRepeat)
            view.setDragListener(::onSpaceDrag) { gestureAllowed() }
        }
        listOf(R.id.ime_keyboard_toggle, R.id.ime_undo, R.id.ime_polish).forEach { PressSurface.styleIcon(root.findViewById(it)) }
        for (index in 0 until functionRow.childCount) (functionRow.getChildAt(index) as? ImageButton)?.let(PressSurface::styleRailIcon)
        functionRow.findViewById<ImageButton>(R.id.function_mic).setOnClickListener { toggleVoice() }
        functionRow.findViewById<ImageButton>(R.id.function_emoji).setOnClickListener { toggleEmoji() }
        functionRow.findViewById<ImageButton>(R.id.function_clipboard).setOnClickListener { toggleClipboard() }
        holdToDelete(functionRow.findViewById(R.id.function_backspace))
        functionRow.findViewById<ImageButton>(R.id.function_switch).setOnClickListener { switchKeyboard() }
        show(OdictoKeyboardView.Page.LETTERS)
    }

    fun attachVoiceControl(view: VoiceControlView) {
        voiceControl = view
        if (view.parent == null) {
            root.findViewById<android.widget.FrameLayout>(R.id.ime_top_row).addView(view, 0,
                android.widget.FrameLayout.LayoutParams(view.requiredWidth, view.requiredHeight, android.view.Gravity.START))
        }
        (assistance.parent as View).addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) assistance.post { layoutAssistance() }
        }
        layoutAssistance()
        syncMicButton()
    }

    /** The voice strip already has a microphone. A second one in the toolbar is the duplicate. */
    private fun syncMicButton() {
        val mic = functionRow.findViewById<View>(R.id.function_mic) ?: return
        val stripVisible = voiceControl?.visibility == View.VISIBLE
        mic.visibility = if (stripVisible) View.GONE else View.VISIBLE
    }

    /**
     * The open panel's rail button is lit: the selected tile fades in under it and its icon turns to the accent ink.
     * [active] null puts every button back to rest.
     */
    private fun markDock(active: View?) {
        val rest = context.getColor(R.color.odicto_rail_icon)
        val lit = context.getColor(R.color.odicto_accent)
        for (id in listOf(R.id.function_emoji, R.id.function_clipboard)) {
            val button = functionRow.findViewById<ImageButton>(id) ?: continue
            val on = button === active
            if (button.isSelected == on) continue
            button.isSelected = on
            val from = button.imageTintList?.defaultColor ?: rest
            val to = if (on) lit else rest
            dockTints.remove(id)?.cancel()
            if (!PressSurface.canAnimate(button)) { button.imageTintList = android.content.res.ColorStateList.valueOf(to); continue }
            dockTints[id] = android.animation.ValueAnimator.ofArgb(from, to).apply {
                duration = DOCK_TINT_MS
                interpolator = PressSurface.SMOOTH_OUT
                addUpdateListener { button.imageTintList = android.content.res.ColorStateList.valueOf(it.animatedValue as Int) }
                start()
            }
        }
    }

    /**
     * A field starts. With [restarting] it can be the field that was already there: an app that writes its own text
     * into it, such as one that formats a number, starts it again after every key. What the user holds and looks at
     * then stays: a pressed key, capitals, the symbols, an open panel.
     */
    fun onStartInput(info: EditorInfo?, restarting: Boolean = false) {
        val start = info?.initialSelStart ?: -1
        val end = info?.initialSelEnd ?: -1
        val again = restarting && info != null && info.inputType == editorInfo?.inputType &&
            EditorPolicy.permits(info) == EditorPolicy.permits(editorInfo)
        if (info != null && again && goesOn(info, start, end)) {
            describe(info)
            refreshSpelling()
            return
        }
        // Emptied by the app: a message was sent. The next one starts with the letters, still in capitals, and with
        // the emoji still open.
        val emptied = again && start == 0 && end == 0
        lastGlide = null
        clearSpelling()
        refreshAppearance()
        cancelTouch()
        resetCursorWindow()
        invalidateHeldLetter()
        selectionStart = start
        selectionEnd = end
        editorSession.reset(connectionProvider(), start, end)
        editorTail.clear()
        sentenceCap = if (EditorPolicy.typingAssistPermits(info)) null else false
        lastSpace = LastSpace.NONE
        describe(info)
        if (!emptied) keyboard.setShifted(false)
        show(EditorKeyboard.page(info))
        if (!emptied) closePanels()
        hideNotice()
        syncMicButton()
        refreshSpelling()
        refreshPaste()
    }

    /** What the field allows, and what its Enter key does. */
    private fun describe(info: EditorInfo?) {
        editorInfo = info
        // A protected field keeps the whole function row, dimmed where a capability is refused. A
        // hidden or disabled button that does nothing when tapped was reported as a broken feature;
        // a dimmed one explains itself in the banner instead.
        capability(functionRow.findViewById(R.id.function_mic), EditorPolicy.permits(info))
        capability(functionRow.findViewById(R.id.function_emoji), EditorPolicy.emojiPermits(info))
        capability(functionRow.findViewById(R.id.function_clipboard), EditorPolicy.clipboardPermits(info))
        capitals = EditorPolicy.capitals(info)
        enterKind = ImeActions.resolve(info)
        enterCode = ImeActions.code(info, enterKind)
        val enterLabel = ImeActions.displayLabel(info, enterKind)
        enterNewLine = ImeActions.offersNewLine(info, enterKind)
        keyViews.forEach { it.setEnterAction(enterKind, enterLabel, enterNewLine) }
    }

    /**
     * Takes a field that started again as the same field, on its new connection. Only the cursor can tell: a web page
     * and a Compose screen move from one field to the next in exactly the same way. It must be where the last key
     * left it, or a character or two away: a formatter adds or takes a separator, and Android drops a letter that
     * was still on its way to the connection before. False for any other place: that field starts afresh.
     *
     * The cursor is enough for what the user still has to press. It is not enough to take text away, so nothing that
     * was remembered about the text before the cursor goes on, and a held Backspace needs [sameField] too.
     */
    private fun goesOn(info: EditorInfo, start: Int, end: Int): Boolean {
        val connection = connectionProvider() ?: return false
        var text: String? = null
        if (deleteBurst) {
            if (EditorPolicy.typingAssistPermits(info)) text = runCatching { connection.getTextBeforeCursor(TAIL, 0)?.toString() }.getOrNull()
            if (!sameField(info, text) || connectionProvider() !== connection) return false
        }
        // After a delete in a field that cannot be read, the cursor is unknown until the field reports it.
        val blind = selectionStart < 0
        val expected = if (blind) editorSession.observed.start - editorSession.deleteCount else selectionStart
        when {
            start >= 0 && start == expected && end == (if (blind) start else selectionEnd) -> {
                editorSession.landed(start, end)
                selectionStart = start
                selectionEnd = end
            }
            start > 0 && start == end && expected > 0 && abs(start - expected) <= FORMAT_REACH -> {
                editorSession.moved(start, end)
                selectionStart = start
                selectionEnd = end
                sentenceCap = if (EditorPolicy.typingAssistPermits(editorInfo)) null else false
                lastSpace = LastSpace.NONE
                capsProbedAt = -1L
                clearSpelling(updateView = false)
                // A symbol or a mark still being chosen would now replace something the app wrote.
                heldLetter = null
                lastGlide = null
                keyViews.forEach { it.abandonPunctuation() }
            }
            else -> return false
        }
        editorTail.clear()
        text?.let { editorTail.seed(it, start); editorSession.seed(it, editorTail.complete) }
        editorSession.rebind(connection)
        heldLetter?.connection = connection
        lastGlide = lastGlide?.copy(connection = connection)
        if (deleteBurst) deleteConnection = connection
        return true
    }

    /**
     * Proof for a held Backspace that the field that started again is the one it was pressed in: a delete in the wrong
     * field cannot be taken back. A field that may be read shows it with [text], what is before its cursor now. A
     * number, a phone number, a password and Odicto's own fields may not be read. There the app itself must name the
     * field, with an id and a hint, and both must be the same as before. Android's own text fields do. A web page gives
     * all its fields one id and no hint, so there the hold ends.
     */
    private fun sameField(info: EditorInfo, text: String?): Boolean {
        if (EditorPolicy.typingAssistPermits(info)) return text != null && editorTail.goesOnIn(text, FORMAT_REACH)
        fun words(of: EditorInfo?) = of?.run { listOf(packageName, fieldId, fieldName, hintText?.toString(), label?.toString(), imeOptions) }
        return info.fieldId > 0 && !info.hintText.isNullOrBlank() && words(info) == words(editorInfo)
    }

    fun onFinishInput() {
        editorInfo = null
        lastGlide = null
        keyboard.setGlideEnabled(false)
        clearSpelling()
        keyViews.forEach { it.cancelTouch() }
        finishDeleteBurst()
        editorSession.reset(null, -1, -1)
        handler.removeCallbacks(hideNoticeTask)
        resetCursorWindow()
        invalidateHeldLetter()
        deleteBurst = false
        editorTail.clear()
        sentenceCap = null
        capitals = TypingAssist.Capitals.NONE
        closePanels()
        // Hidden while there is no field; the offer itself is kept for the next one.
        refreshPaste()
    }

    fun onSelectionChanged(start: Int, end: Int) = onSelectionChanged(-1, -1, start, end, -1, -1)

    fun onSelectionChanged(oldStart: Int, oldEnd: Int, start: Int, end: Int, composingStart: Int, composingEnd: Int) {
        trackSelection(oldStart, oldEnd, start, end, composingStart, composingEnd)
        // Whatever the report meant for the cursor, the keys must not keep promising an old capital.
        syncAutoShift()
    }

    private fun trackSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, composingStart: Int, composingEnd: Int) {
        editorSession.composingStart = composingStart
        editorSession.composingEnd = composingEnd
        if (start == end && cursorAcknowledgments.contains(start) && SystemClock.uptimeMillis() - cursorMovedAt <= 500) {
            while (cursorAcknowledgments.isNotEmpty()) {
                if (cursorAcknowledgments.removeFirst() == start) break
            }
            return
        }
        resetCursorWindow()
        if (start != end) {
            onExternalEdit(start, end)
            return
        }
        // Fields without typing assistance (Odicto's own fields, number, phone, password and private fields) are
        // not read, so their cursor report is the only sign that a held backspace's delete landed.
        if (!EditorPolicy.typingAssistPermits(editorInfo) &&
            editorSession.acknowledgeBlindDelete(oldStart, oldEnd, start, end)) {
            selectionStart = start
            selectionEnd = end
            return
        }
        if (editorSession.locateUnknownDelete(start, end)) {
            selectionStart = start
            selectionEnd = end
            return
        }
        if (editorSession.acknowledgeTyping(oldStart, oldEnd, start, end)) return
        if (editorSession.plausible(start, end)) {
            if (start != selectionStart || end != selectionEnd ||
                oldStart >= 0 && !editorSession.plausible(oldStart, oldEnd)) {
                // An apparent return to an old position might be a real cursor move. A letter that waits for
                // its release is dropped (the generation moves on). A letter already typed is kept for its
                // strip: the release asks the field where the cursor is, and that answer is the only proof.
                editorSession.ambiguous = true
                editGeneration++
                // The glided word may no longer sit before the cursor: retire its choices.
                if (lastGlide != null) { lastGlide = null; refreshSpelling() }
            }
            return
        }
        onExternalEdit(start, end)
    }

    fun stopRepeating() { keyViews.forEach { it.stopRepeating() }; finishDeleteBurst() }
    fun cancelTouch() { keyViews.forEach { it.cancelTouch() }; finishDeleteBurst() }
    fun dispose() { onFinishInput(); spellingStrip.dispose(); voiceControl = null }

    fun onExternalEdit(start: Int, end: Int) {
        clearSpelling()
        cancelTouch()
        editorSession.reset(connectionProvider(), start, end)
        invalidateHeldLetter()
        resetCursorWindow()
        editorTail.clear()
        sentenceCap = null
        lastSpace = LastSpace.NONE
        selectionStart = start
        selectionEnd = end
        syncAutoShift()
    }

    /**
     * Whether the next letter will be typed as a capital: true or false when that is known without
     * asking the field, null when only a read of the text before the cursor can tell.
     */
    private fun pendingCapital(): Boolean? {
        if (!EditorPolicy.typingAssistPermits(editorInfo) || editorSession.ambiguous) return false
        return capital { editorTail.knownSuffix()?.takeLast(CAPS_CONTEXT) }
    }

    /** The same after the text that [before] gives, which is asked for only when it matters. */
    private fun capital(before: () -> String?): Boolean? = when (capitals) {
        TypingAssist.Capitals.NONE -> false
        TypingAssist.Capitals.CHARACTERS -> sentenceCap ?: true
        else -> sentenceCap ?: before()?.let { TypingAssist.shouldAutoCap(it, capitals) }
    }

    /**
     * Shows on the keys what the next letter will be. An unknown state is resolved by the same short
     * read the next key press would make, once per cursor position, after a pause and never inside a
     * key press, a held backspace, voice or Polish work. Only while the letters are on screen.
     */
    private fun syncAutoShift() {
        val pending = pendingCapital()
        keyboard.setAutoShift(pending == true)
        val next = if (pending == null && capsProbeAllowed()) editGeneration else -1L
        if (next == queuedCapsProbe) return
        if (queuedCapsProbe >= 0) handler.removeCallbacks(capsProbe)
        queuedCapsProbe = next
        if (next >= 0) handler.postDelayed(capsProbe, CAPS_PROBE_MS)
    }

    private fun capsProbeAllowed(): Boolean = typingExpanded && keyboard.showsLetters() && !deleteBurst &&
        !editorSession.pending && capsProbedAt != editGeneration && gestureAllowed() &&
        EditorPolicy.autoCapPermits(service.currentInputEditorInfo ?: editorInfo)

    private fun probeCapital() {
        if (!capsProbeAllowed() || pendingCapital() != null) return
        val connection = connectionProvider() ?: return
        if (editorSession.connection !== connection) return
        capsProbedAt = editGeneration
        // Unreadable now: the next key press decides, as it always has.
        if (readBefore(connection, TAIL) == null) return
        keyboard.setAutoShift(pendingCapital() == true)
    }

    private fun onKey(spec: OdictoKeyboardView.KeySpec) {
        KeyLatencyProbe.outcome(when (spec.key) {
            OdictoKeyboardView.Key.CHARACTER -> KeyLatencyProbe.Outcome.CHARACTER_DISPATCH
            OdictoKeyboardView.Key.SPACE -> KeyLatencyProbe.Outcome.SPACE_DISPATCH
            else -> KeyLatencyProbe.Outcome.OTHER_DISPATCH
        })
        // Read before the key ends it: only the first Backspace right after a glide may use it.
        val glided = currentGlide()
        lastGlide = null
        invalidateHeldLetter()
        resetCursorWindow()
        val connection = connectionProvider()
        if (spec.key == OdictoKeyboardView.Key.BACKSPACE && spec.repeatOrdinal > 0 &&
            (!deleteBurst || connection == null || connection !== deleteConnection)) {
            keyViews.forEach { it.cancelTouch() }
            finishDeleteBurst()
            return
        }
        if (connection == null) {
            KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.NO_CONNECTION)
            return
        }
        if (editorSession.connection !== connection) {
            onExternalEdit(-1, -1)
        }
        when (spec.key) {
            OdictoKeyboardView.Key.CHARACTER, OdictoKeyboardView.Key.SPACE,
            OdictoKeyboardView.Key.ENTER, OdictoKeyboardView.Key.BACKSPACE -> {
                service.cancelFieldPolish()
                service.cancelEditorUndo()
                // Typing ends the paste offer for this copy.
                service.pasteSuggestion.spend()
            }
            else -> Unit
        }
        val epoch = editorSession.epoch
        if (spec.key == OdictoKeyboardView.Key.SPACE && editorSession.ambiguous &&
            spellingWord != null && spellingEligible()) {
            // An older typing callback can arrive before the latest one and leave the cursor
            // uncertain. Reconcile with the host before discarding our word. The replacement
            // still checks the original word and exact range; a callback alone is not evidence.
            refreshEditor(connection)
            if (connectionProvider() !== connection || editorSession.epoch != epoch) return
        }
        if (editorSession.ambiguous && spec.key != OdictoKeyboardView.Key.BACKSPACE) {
            editorTail.clear()
            selectionStart = -1
            selectionEnd = -1
            sentenceCap = false
            lastSpace = LastSpace.NONE
        }
        val assist = EditorPolicy.typingAssistPermits(editorInfo) && !editorSession.ambiguous
        if (spec.key != OdictoKeyboardView.Key.BACKSPACE) correctionUndo = null
        if (spec.key == OdictoKeyboardView.Key.CHARACTER || spec.key == OdictoKeyboardView.Key.ENTER ||
            spec.key == OdictoKeyboardView.Key.BACKSPACE) keepOriginal = null
        if (spec.key != OdictoKeyboardView.Key.BACKSPACE && deleteBurst) deleteRepeat.waitForEvidence()
        when (spec.key) {
            OdictoKeyboardView.Key.CHARACTER -> {
                var text = spec.output
                if (assist && text.length == 1 && text[0].isLetter() &&
                    capital { editorTail.textBefore(CAPS_CONTEXT) { readBefore(connection, TAIL) } } == true) text = text.uppercase()
                // A mark that ends the word takes the place of the space that a picked word brought along.
                if (lastSpace != LastSpace.GIVEN || !TypingAssist.closesWord(text) ||
                    replaceBeforeCursor(connection, " ", text, epoch) == GlideEdit.SKIPPED) write(connection, text, spec, epoch)
                sentenceCap = when {
                    !assist -> false
                    capitals == TypingAssist.Capitals.CHARACTERS -> null
                    else -> TypingAssist.capitalAfter(text)
                }
                lastSpace = LastSpace.NONE
                updateSpellingWord()
            }
            OdictoKeyboardView.Key.SPACE -> {
                val word = spellingWord
                val replacement = word?.takeIf { it != keepOriginal && spellingAllowed() && !strippedOfView() }?.let(::autocorrectFor)
                keepOriginal = null
                if (word != null && replacement != null && replaceSpelling(connection, word, "$replacement ") != SpellingEdit.SKIPPED) {
                    lastSpace = LastSpace.TYPED
                    sentenceCap = null
                    refreshSpelling()
                    return
                }
                clearSpelling(updateView = false)
                // The read behind a skipped correction can end in a field that restarted or lost focus.
                // The space was pressed for the field before that, so it is not typed.
                if (connectionProvider() !== connection || editorSession.epoch != epoch) return
                val before = if (assist) editorTail.textBefore(8) { readBefore(connection, TAIL) } else ""
                if (lastSpace == LastSpace.TYPED && TypingAssist.periodForSecondSpace(before)) {
                    deleteBackwards(connection)
                    write(connection, ". ", epoch = epoch)
                    sentenceCap = true
                } else if (lastSpace != LastSpace.GIVEN || !before.endsWith(' ')) {
                    // After a word from the strip this space is already there.
                    write(connection, " ", epoch = epoch)
                    sentenceCap = if (assist) null else false
                }
                lastSpace = LastSpace.TYPED
            }
            OdictoKeyboardView.Key.ENTER -> {
                clearSpelling(updateView = false)
                // A held action key asks for a new line (its spec carries one): the action is not sent then.
                val newLine = spec.output == "\n" && enterNewLine
                if (!newLine && enterKind != ImeActions.Kind.NEWLINE && connection.performEditorAction(enterCode)) {
                    editorTail.clear()
                    sentenceCap = if (assist) null else false
                } else if (EditorPolicy.keysOnly(editorInfo)) {
                    sendKey(connection, KeyEvent.KEYCODE_ENTER)
                } else {
                    write(connection, "\n", epoch = epoch)
                    sentenceCap = assist
                }
                lastSpace = LastSpace.NONE
            }
            OdictoKeyboardView.Key.BACKSPACE -> {
                if (EditorPolicy.keysOnly(editorInfo)) {
                    if (spec.repeatOrdinal == 0) startDeleteBurst(connection)
                    sendKey(connection, KeyEvent.KEYCODE_DEL)
                    return
                }
                if (spec.repeatOrdinal == 0 && glided != null && glided.connection === connection &&
                    deleteGlided(connection, glided)) {
                    // The whole glided word went at once. A continuing hold deletes on from here.
                    if (connectionProvider() === connection && selectionStart >= 0) startDeleteBurst(connection)
                    refreshSpelling()
                    return
                }
                if (spec.repeatOrdinal == 0 && undoSpelling()) {
                    // Undo consumes only the initial press. A continuing hold still owns repeat.
                    if (keepOriginal != null && connectionProvider() === connection && spellingAllowed()) startDeleteBurst(connection)
                    return
                }
                clearSpelling(updateView = false)
                if (spec.repeatOrdinal == 0) startDeleteBurst(connection)
                sentenceCap = if (assist) null else false
                deleteBackwards(connection, spec.repeatOrdinal)
                lastSpace = LastSpace.NONE
            }
            OdictoKeyboardView.Key.SHIFT -> keyboard.cycleShift()
            OdictoKeyboardView.Key.NUMBERS -> show(OdictoKeyboardView.Page.NUMBERS)
            OdictoKeyboardView.Key.SYMBOLS -> show(OdictoKeyboardView.Page.SYMBOLS)
            OdictoKeyboardView.Key.LETTERS -> show(OdictoKeyboardView.Page.LETTERS)
            OdictoKeyboardView.Key.SWITCH -> switchKeyboard()
        }
        refreshSpelling()
    }

    fun onKeyboardPresentationChanged(expanded: Boolean) {
        // Opening the typing area is the user choosing to type, not to paste.
        if (expanded && service.pasteSuggestion.current() != null) service.pasteSuggestion.spend()
        typingExpanded = expanded
        if (!expanded) { clearSpelling(); lastGlide = null }
        refreshSpelling()
    }

    fun refreshSpelling() {
        val allowed = spellingAllowed()
        if (!allowed) {
            spellingWord = null; correctionUndo = null; keepOriginal = null
        }
        val word = spellingWord
        // The glide's other words show whether or not autocorrect is on; a single word offers no choice
        // unless it is an unknown word the user may save.
        val glide = if (typingExpanded && glideAllowed()) currentGlide()?.takeIf { it.words.size > 1 || it.unknown == it.chosen } else null
        val learnable = if (glide == null && correctionUndo == null) learnCandidate() else null
        spellingStrip.render((allowed || glide != null || learnable != null) && keyboard.visibility == View.VISIBLE, word?.text,
            correctionUndo?.original, word != null && startsSentence(word), word != null && word == keepOriginal,
            glide?.words.orEmpty(), glide?.chosen, learnable, personal().lowercase, glide?.unknown?.takeIf { it == glide.chosen })
        // refreshPaste lays the shared slot out once for both.
        refreshPaste()
        syncAutoShift()
        syncGlide()
    }

    /** The replacement the spacebar applies; the curated table covers the moment before the lexicon loads. */
    private fun autocorrectFor(word: SpellingWord): String? {
        val start = startsSentence(word)
        val custom = personal().lowercase
        val engine = EnglishSpelling.loaded() ?: return EnglishSpelling.builtinCorrection(word.text, start, custom)
        return engine.autocorrect(word.text, start, custom)
    }

    /** The user's own words: the personal dictionary, then the one-word vocabulary hints. */
    private fun personal(): PersonalDictionary.Combined =
        PersonalDictionary.combinedWith(VoicePreferences.state.value.vocabularyHints)

    /**
     * Learning acts where glide may (prose and search fields only: never a password, number, phone,
     * email, web address, a field that asks for no personalized learning, or Odicto's own fields),
     * while the typing area is open, nothing else holds the editor, and the cursor is known.
     */
    private fun learnAllowed(): Boolean = typingExpanded &&
        EditorPolicy.glidePermits(service.currentInputEditorInfo ?: editorInfo) && gestureAllowed() &&
        !editorSession.ambiguous && editorSession.composingStart < 0

    /** The typed word just before the cursor, three letters or more, while learning is allowed; else null. */
    private fun learnCandidate(): String? {
        if (!learnAllowed() || selectionStart < 0 || selectionStart != selectionEnd) return null
        return SpellingWord.atCursor(editorTail.knownSuffix(), selectionStart, editorSession.epoch)?.text?.takeIf { it.length >= 3 }
    }

    /**
     * "+ word" in the strip. A glided unknown word is saved as it stands in the field and stays put;
     * a typed word is saved, then ends with a space as a picked suggestion does. Revalidates the field
     * and the word first; nothing is saved when either changed.
     */
    private fun learnWord(word: String) {
        val glide = currentGlide()
        if (glide != null && glide.unknown != null && glide.chosen == word) {
            if (!glideAllowed() || !learnAllowed()) { lastGlide = null; refreshSpelling(); return }
            val saved = if (glide.capsLock) word else glide.text.trimStart()
            feedback()
            if (PersonalDictionary.add(context, saved)) notice("Saved “$saved” to your dictionary.")
            lastGlide = glide.copy(unknown = null)
            refreshSpelling()
            return
        }
        if (learnCandidate() != word || editorSession.connection !== connectionProvider()) { refreshSpelling(); return }
        feedback()
        if (!PersonalDictionary.add(context, word)) { refreshSpelling(); return }
        // The saved word is never corrected; keeping it also covers an engine that has not reloaded.
        spellingWord?.takeIf { it.text == word }?.let { keepOriginal = it }
        giveSpace()
        notice("Saved “$word” to your dictionary.")
    }

    /** True only on evidence: the field start, or a sentence end before the word. */
    private fun startsSentence(word: SpellingWord): Boolean {
        val tail = editorTail.knownSuffix() ?: return false
        if (!tail.endsWith(word.text)) return false
        val before = tail.dropLast(word.text.length)
        if (before.endsWith('\n')) return true
        val trimmed = before.trimEnd()
        if (trimmed.isEmpty()) return word.end == tail.length
        return trimmed.last() in ".!?"
    }

    /** Keep the typed word: no correction for it, then the same space a spacebar tap gives. */
    private fun keepTyped() {
        val word = spellingWord ?: return
        if (!spellingAllowed()) { clearSpelling(); return }
        feedback()
        keepOriginal = word
        giveSpace()
    }

    /** Ends a word that was chosen on the strip with a space, as a picked suggestion does. */
    private fun giveSpace() {
        onKey(OdictoKeyboardView.KeySpec(OdictoKeyboardView.Key.SPACE, "Space", " ", 1f))
        if (lastSpace == LastSpace.TYPED) lastSpace = LastSpace.GIVEN
    }

    private fun onAssistanceCovered(covered: Boolean) {
        assistanceCovered = covered
        voiceControl?.setKeyboardCovered(assistanceCovered || pasteChip.shown)
        layoutAssistance()
    }

    /**
     * The just-copied text, offered for one-tap paste in the centre slot. Shown only while the offer is
     * fresh and unspent, this field accepts clipboard text, nothing else is using the slot (a status
     * message wins), and no voice or Polish work is running. Being hidden for any of those reasons does
     * not spend the offer; switching apps or fields never does.
     */
    fun refreshPaste() {
        pasteTimer?.let { handler.removeCallbacks(it) }
        pasteTimer = null
        val offer = service.pasteSuggestion.current()?.takeIf {
            EditorPolicy.clipboardPermits(editorInfo) && connectionProvider() != null &&
                !spellingStrip.statusShown && !VoiceSession.state.value.busy && !service.isPolishBusy() &&
                DictationCoordinator.aiSelection == null
        }
        if (offer != null) {
            pasteChip.show(offer.text, animate = !pasteChip.shown)
            val remaining = (service.pasteSuggestion.expiresAt() ?: 0L) - System.currentTimeMillis()
            pasteTimer = Runnable { refreshPaste() }.also { handler.postDelayed(it, remaining.coerceAtLeast(1L)) }
        } else pasteChip.hide()
        voiceControl?.setKeyboardCovered(assistanceCovered || pasteChip.shown)
        layoutAssistance()
    }

    /** Any action other than pasting this text ends the offer for this copy. */
    fun dismissPaste() {
        service.pasteSuggestion.spend()
        refreshPaste()
    }

    private fun pasteSuggested() {
        val offer = service.pasteSuggestion.current() ?: run { refreshPaste(); return }
        if (!EditorPolicy.clipboardPermits(editorInfo) || connectionProvider() == null) { refreshPaste(); return }
        feedback()
        service.pasteSuggestion.spend()
        // The same guarded path as pasting from the clipboard panel.
        commit(offer.text)
        refreshPaste()
    }

    /**
     * The slot covers the tool cells and nothing else. Idle: everything between Undo and the mic,
     * minus the Copy cell while a result can be copied (explicit Copy recovery must stay reachable) and the Retry cell while a failed
     * recording is kept.
     * Undo and the keyboard toggle are never covered. During voice: only the three mode cells, so
     * cancel and lock stay reachable.
     * The top row is laid out left to right in every locale (see ime_keyboard.xml), so these are
     * absolute left/right margins.
     */
    private fun layoutAssistance() {
        val row = assistance.parent as? View ?: return
        val cell = voiceControl?.keyboardCellPx ?: dp(48)
        val voice = VoiceSession.state.value
        val copyable = !voice.busy && (voice.finalText.isNotBlank() || voice.interim.isNotBlank())
        val again = !voice.busy && voice.canRetry
        val left = if (voice.busy && row.width > 0) (row.width - cell * 6).coerceAtLeast(cell * 3) else if (again && copyable) cell * 3 else cell * 2
        val right = if (voice.busy || copyable || again) cell * 3 else cell * 2
        fun place(slot: View) {
            val params = slot.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
            if (params.leftMargin == left && params.rightMargin == right) return
            params.leftMargin = left; params.rightMargin = right
            slot.layoutParams = params
        }
        place(assistance)
        place(pasteSlot)
    }

    /** True while a status line hides the strip: Space then must not apply an unseen correction. */
    private fun strippedOfView(): Boolean = spellingStrip.statusShown

    fun setSpellingStatusVisible(visible: Boolean) {
        val changed = spellingStrip.statusShown != visible
        spellingStrip.setStatusVisible(visible)
        // A status message hides the paste offer without spending it; bring it back when the message ends.
        if (changed) refreshPaste()
    }

    private fun spellingEligible(): Boolean = typingExpanded && VoicePreferences.state.value.keys.autocorrectEnabled &&
        EditorPolicy.autocorrectPermits(service.currentInputEditorInfo ?: editorInfo) &&
        editorSession.composingStart < 0 && gestureAllowed()

    private fun spellingAllowed(): Boolean = spellingEligible() && !editorSession.ambiguous

    private fun clearSpelling(updateView: Boolean = true) {
        spellingWord = null; correctionUndo = null; keepOriginal = null
        if (updateView) spellingStrip.render(false, null, null)
    }

    private fun updateSpellingWord() {
        spellingWord = if (spellingAllowed() && selectionStart == selectionEnd)
            SpellingWord.atCursor(editorTail.knownSuffix(), selectionStart, editorSession.epoch) else null
    }

    private fun chooseSpelling(replacement: String) {
        val word = spellingWord ?: return
        val connection = connectionProvider() ?: return
        if (!spellingAllowed()) { clearSpelling(); return }
        feedback()
        // A picked word ends the word with a space, unless text already follows (mid-sentence edit).
        val atEnd = runCatching { connection.getTextAfterCursor(1, 0)?.toString() }.getOrNull()?.isEmpty() == true
        if (replaceSpelling(connection, word, if (atEnd) "$replacement " else replacement) == SpellingEdit.APPLIED) {
            lastSpace = if (atEnd) LastSpace.GIVEN else LastSpace.NONE
            sentenceCap = null
        }
        refreshSpelling()
    }

    private fun undoSpelling(): Boolean {
        val undo = correctionUndo ?: return false
        val connection = connectionProvider() ?: return false
        val result = replaceSpelling(connection, undo.replacement, undo.original, remember = false)
        if (result == SpellingEdit.APPLIED) {
            keepOriginal = SpellingWord(undo.original, selectionStart, editorSession.epoch)
            spellingWord = keepOriginal
            lastSpace = LastSpace.NONE
            sentenceCap = null
        }
        correctionUndo = null
        refreshSpelling()
        return result != SpellingEdit.SKIPPED
    }

    private enum class SpellingEdit { SKIPPED, APPLIED, UNVERIFIED }

    /**
     * How a fresh read placed the word. ABSOLUTE: the host gave the cursor's position in the field.
     * RELATIVE: the host gave only the text around a collapsed cursor (the platform's default
     * [InputConnection.getSurroundingText] has no offset, and many editors keep that default).
     */
    private enum class SpellingRange { NONE, ABSOLUTE, RELATIVE }

    /** Only a fresh, bounded host read can authorize a replacement; the cached tail is not proof. */
    private fun spellingRange(connection: InputConnection, word: SpellingWord): SpellingRange {
        if (!spellingAllowed() || connectionProvider() !== connection || editorSession.connection !== connection ||
            word.epoch != editorSession.epoch || selectionStart != word.end || selectionEnd != word.end) return SpellingRange.NONE
        val range = runCatching {
            val before: String
            val after: String
            var start = -1
            var end = -1
            if (Build.VERSION.SDK_INT >= 31) {
                val read = connection.getSurroundingText(word.text.length + 1, 1, 0) ?: return@runCatching SpellingRange.NONE
                if (read.selectionStart !in 0..read.text.length || read.selectionEnd !in 0..read.text.length ||
                    read.selectionStart != read.selectionEnd) return@runCatching SpellingRange.NONE
                if (read.offset >= 0) { start = read.offset + read.selectionStart; end = read.offset + read.selectionEnd }
                before = read.text.take(read.selectionStart).toString()
                after = read.text.drop(read.selectionEnd).toString()
            } else {
                val read = connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 96 }, 0)
                if (read != null && read.startOffset >= 0) { start = read.startOffset + read.selectionStart; end = read.startOffset + read.selectionEnd }
                else if (!connection.getSelectedText(0).isNullOrEmpty()) return@runCatching SpellingRange.NONE
                before = connection.getTextBeforeCursor(word.text.length + 1, 0)?.toString() ?: return@runCatching SpellingRange.NONE
                after = connection.getTextAfterCursor(1, 0)?.toString() ?: return@runCatching SpellingRange.NONE
            }
            val absolute = start >= 0
            val prefix = before.removeSuffix(word.text)
            // Without an offset, the tracked cursor is the only evidence that the word starts the field.
            val fieldStart = if (absolute) start == word.text.length else prefix.isEmpty() && word.end == word.text.length
            val matches = (!absolute || start == word.end && end == start) && before.endsWith(word.text) &&
                (prefix.isNotEmpty() && (prefix.last().isWhitespace() || prefix.last() in "(\"“") || fieldStart) &&
                (after.isEmpty() || !after[0].isLetterOrDigit() && after[0] !in "_@/")
            when {
                !matches -> SpellingRange.NONE
                absolute -> SpellingRange.ABSOLUTE
                else -> SpellingRange.RELATIVE
            }
        }.getOrDefault(SpellingRange.NONE)
        return if (spellingAllowed() && connectionProvider() === connection && editorSession.epoch == word.epoch) range else SpellingRange.NONE
    }

    private fun replaceSpelling(connection: InputConnection, word: SpellingWord, replacement: String, remember: Boolean = true): SpellingEdit {
        val range = spellingRange(connection, word)
        if (range == SpellingRange.NONE) { clearSpelling(); return SpellingEdit.SKIPPED }
        invalidateHeldLetter()
        finishDeleteBurst()
        var began = false
        var selected = false
        val accepted = try {
            began = connection.beginBatchEdit()
            spellingAllowed() && connectionProvider() === connection && editorSession.epoch == word.epoch &&
                if (range == SpellingRange.ABSOLUTE) {
                    connection.setSelection(word.end - word.text.length, word.end).also { selected = it } &&
                        spellingAllowed() && connectionProvider() === connection && editorSession.epoch == word.epoch &&
                        connection.commitText(replacement, 1)
                } else {
                    // No offset to select by: the read proved the word ends at a collapsed cursor.
                    // A refused commit is reported below, never re-sent: its delivery is unknown.
                    connection.deleteSurroundingText(word.text.length, 0) && connection.commitText(replacement, 1)
                }
        } catch (_: Exception) { false }
        finally { if (began) runCatching { connection.endBatchEdit() } }
        // Each caller renders the final correction/Undo state in this same dispatch. Publishing
        // an empty row here would briefly resize the IME between two populated states.
        clearSpelling(updateView = false)
        if (!accepted || connectionProvider() !== connection || editorSession.epoch != word.epoch) {
            // A rejected commit may leave our temporary range selected. Collapse it only if fresh
            // host evidence still shows that exact original range, never move a changed user cursor.
            if (selected && connectionProvider() === connection && editorSession.epoch == word.epoch &&
                spellingAllowed()) runCatching {
                val stillSelected = if (Build.VERSION.SDK_INT >= 31) {
                    val current = connection.getSurroundingText(0, 0, 0)
                    current != null && current.offset >= 0 &&
                        current.offset + current.selectionStart == word.end - word.text.length &&
                        current.offset + current.selectionEnd == word.end && current.text.toString() == word.text
                } else {
                    val current = connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 96 }, 0)
                    current != null && current.startOffset >= 0 &&
                        current.startOffset + current.selectionStart == word.end - word.text.length &&
                        current.startOffset + current.selectionEnd == word.end && connection.getSelectedText(0)?.toString() == word.text
                }
                if (stillSelected &&
                    connectionProvider() === connection && editorSession.epoch == word.epoch && spellingAllowed()) {
                    connection.setSelection(word.end, word.end)
                }
            }
            editorTail.clear()
            editorSession.ambiguous = true
            notice("Couldn't confirm the correction. Check the word.")
            return SpellingEdit.UNVERIFIED
        }
        editorTail.afterDelete(word.end, word.text.length)
        val cursor = word.end - word.text.length + replacement.length
        editorTail.afterInsert(word.end - word.text.length, replacement)
        selectionStart = cursor; selectionEnd = cursor
        editorSession.submitted(EditorSessionState.Snapshot(cursor, cursor, editorTail.knownSuffix(), editorTail.complete), 0, false, SystemClock.uptimeMillis())
        val replaced = SpellingWord(replacement, cursor, word.epoch)
        if (spellingRange(connection, replaced) == SpellingRange.NONE) {
            editorTail.clear()
            editorSession.ambiguous = true
            notice("Couldn't confirm the correction. Check the word.")
            return SpellingEdit.UNVERIFIED
        }
        if (remember) correctionUndo = CorrectionUndo(word.text, replaced)
        return SpellingEdit.APPLIED
    }

    private fun write(connection: InputConnection, text: String, spec: OdictoKeyboardView.KeySpec? = null, epoch: Long = editorSession.epoch) {
        if (connectionProvider() !== connection || editorSession.connection !== connection || editorSession.epoch != epoch) {
            KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.STALE_SESSION)
            return
        }
        if (editorSession.ambiguous) {
            editorTail.clear()
            selectionStart = -1
            selectionEnd = -1
        }
        // A voice composing span must be closed or this commit replaces the dictated word.
        // Ordinary typing has no span, and asking the field to finish one is a round trip per letter.
        val replacing = selectionStart >= 0 && selectionEnd >= 0 && selectionEnd != selectionStart
        val at = if (replacing) minOf(selectionStart, selectionEnd) else selectionStart
        if (VoiceSession.state.value.busy || editorSession.composingStart >= 0) {
            runCatching { connection.finishComposingText() }
            editorSession.composingStart = -1
            editorSession.composingEnd = -1
        }
        if (connectionProvider() !== connection || editorSession.connection !== connection || editorSession.epoch != epoch) {
            KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.STALE_SESSION)
            return
        }
        val measure = BuildConfig.DEBUG && spec?.key == OdictoKeyboardView.Key.CHARACTER && spec.touchAtNanos > 0
        KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.COMMIT_ATTEMPT)
        val commitStart = if (measure) SystemClock.elapsedRealtimeNanos() else 0L
        val result = runCatching { connection.commitText(text, 1) }
        val commitEnd = if (measure) SystemClock.elapsedRealtimeNanos() else 0L
        val accepted = result.getOrDefault(false)
        KeyLatencyProbe.outcome(when {
            result.isFailure -> KeyLatencyProbe.Outcome.COMMIT_EXCEPTION
            accepted -> KeyLatencyProbe.Outcome.COMMIT_ACCEPTED
            else -> KeyLatencyProbe.Outcome.COMMIT_REJECTED
        })
        if (!accepted) {
            editorTail.clear()
            selectionStart = -1
            selectionEnd = -1
            return
        }
        if (measure) {
            KeyLatencyProbe.commit(spec.touchAtNanos, spec.hapticAtNanos, commitStart, commitEnd)
        }
        val cursor = if (!EditorPolicy.typingAssistPermits(editorInfo)) {
            editorTail.clear()
            if (at >= 0) at + text.length else null
        } else if (replacing) editorTail.afterReplace(at, text) else editorTail.afterInsert(if (selectionStart == selectionEnd) at else -1, text)
        editorSession.submitted(EditorSessionState.Snapshot(cursor ?: -1, cursor ?: -1, editorTail.knownSuffix(), editorTail.complete), 0, false, SystemClock.uptimeMillis())
        val letterKey = spec?.takeIf { it.key == OdictoKeyboardView.Key.CHARACTER && text.length == 1 && text[0].isLetter() }
        if (cursor != null) {
            selectionStart = cursor
            selectionEnd = cursor
            if (letterKey != null) heldLetter = HeldLetter(letterKey, connection, cursor, text, editGeneration)
        }
    }

    private fun readBefore(connection: InputConnection, limit: Int): String? {
        if (editorSession.pending) return editorTail.knownSuffix()
        val epoch = editorSession.epoch
        val value = runCatching { connection.getTextBeforeCursor(limit, 0)?.toString() }.getOrNull() ?: return null
        if (connectionProvider() !== connection || editorSession.epoch != epoch) return null
        editorTail.seed(value, selectionStart)
        editorSession.seed(value, editorTail.complete)
        return value
    }

    /** Reads where the cursor is and what is before it. [newPress] is false while a held key asks for its next step. */
    private fun refreshEditor(connection: InputConnection, newPress: Boolean = false): Boolean {
        if (!EditorPolicy.typingAssistPermits(editorInfo)) return false
        val epoch = editorSession.epoch
        var start = -1
        var end = -1
        var before: String? = null
        if (!editorSession.metadataUnsupported) {
            if (Build.VERSION.SDK_INT >= 31) {
                val snapshot = runCatching { connection.getSurroundingText(TAIL, 0, 0) }.getOrNull()
                if (snapshot != null && snapshot.offset >= 0) {
                    start = snapshot.offset + snapshot.selectionStart
                    end = snapshot.offset + snapshot.selectionEnd
                    before = snapshot.text.take(minOf(snapshot.selectionStart, snapshot.selectionEnd)).toString()
                }
            } else {
                val snapshot = runCatching { connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = TAIL }, 0) }.getOrNull()
                if (snapshot != null && snapshot.startOffset >= 0) {
                    start = snapshot.startOffset + snapshot.selectionStart
                    end = snapshot.startOffset + snapshot.selectionEnd
                }
            }
        }
        if (before == null) before = runCatching { connection.getTextBeforeCursor(TAIL, 0)?.toString() }.getOrNull()
        if (connectionProvider() !== connection || editorSession.epoch != epoch) {
            cancelTouch()
            return false
        }
        val value = before ?: return false
        if (start >= 0 && start != end) {
            onExternalEdit(start, end)
            return false
        }
        val result = editorSession.observe(EditorSessionState.Snapshot(start, end, value, start >= 0 && start == value.length))
        when (result) {
            EditorSessionState.Evidence.INCOMPATIBLE -> {
                if (!newPress) { onExternalEdit(start, end); return false }
                // The user put the cursor here before this press, so the press counts here. With letters still on
                // their way, the text that was read is not the text the press will meet.
                val settled = !editorSession.pending
                invalidateHeldLetter()
                editorSession.moved(start, end)
                selectionStart = start
                selectionEnd = end
                if (!settled) { editorTail.clear(); return false }
                editorTail.seed(value, start)
                editorSession.seed(value, editorTail.complete)
            }
            EditorSessionState.Evidence.WAITING -> return false
            EditorSessionState.Evidence.CURRENT -> {
                val cursor = if (start >= 0) start else selectionStart
                editorTail.seed(value, cursor)
                selectionStart = cursor
                selectionEnd = cursor
            }
            EditorSessionState.Evidence.PROGRESS -> Unit
        }
        deleteRepeat.freshProgress()
        return true
    }

    private fun prepareDeleteRepeat(): Boolean {
        val connection = connectionProvider()
        if (!deleteBurst || connection == null || connection !== deleteConnection || editorSession.epoch != deleteRepeat.epoch) {
            cancelTouch()
            return false
        }
        // A typed character erased by the first delete can leave the host cursor unchanged,
        // so no selection callback arrives. Spend only the existing second-delete allowance.
        if (EditorPolicy.ownEditor(editorInfo) && EditorPolicy.manualPermits(editorInfo) &&
            deleteRepeat.nextOrdinal == 1 && editorSession.typingMayHaveBeenErased) {
            deleteRepeat.ready(-1)
            return true
        }
        if (EditorPolicy.keysOnly(editorInfo)) return true
        val now = SystemClock.uptimeMillis()
        val assist = EditorPolicy.typingAssistPermits(editorInfo)
        val word = assist && BackspacePace.removesWord(deleteRepeat.nextOrdinal)
        val suffix = editorTail.knownSuffix()
        if (!deleteRepeat.hasCredit(editorSession, word, now) || assist && (suffix.isNullOrEmpty() || !editorTail.complete && suffix.length < 32)) {
            deleteRepeat.waitForEvidence()
            if (!deleteRepeat.canRead(now) || !refreshEditor(connection)) return false
        }
        if (!deleteBurst || editorSession.epoch != deleteRepeat.epoch || !deleteRepeat.hasCredit(editorSession, word, now)) return false
        if (!assist) {
            deleteRepeat.ready(-1)
            return true
        }
        val before = editorTail.knownSuffix() ?: return false
        if (before.isEmpty()) {
            if (editorTail.complete) deleteRepeat.boundary() else deleteRepeat.waitForEvidence()
            return false
        }
        val requested = BackspacePace.charCountToDelete(before, deleteRepeat.nextOrdinal)
        val count = if (!editorTail.complete && requested == before.length) BackspacePace.charCountToDelete(before, 0) else requested
        deleteRepeat.ready(count)
        return count > 0
    }

    private fun deleteBackwards(connection: InputConnection, ordinal: Int = 0) {
        val assist = EditorPolicy.typingAssistPermits(editorInfo)
        var nativeTap = false
        if (ordinal == 0) {
            if (VoiceSession.state.value.busy || editorSession.composingStart >= 0) {
                runCatching { connection.finishComposingText() }
                editorSession.composingStart = -1
                editorSession.composingEnd = -1
            }
            val selected = selectionStart >= 0 && selectionEnd >= 0 && selectionStart != selectionEnd
            if (selected) {
                val cursor = minOf(selectionStart, selectionEnd)
                val accepted = runCatching { connection.commitText("", 1) }.getOrDefault(false)
                if (accepted) {
                    editorTail.afterReplace(cursor, "")
                    selectionStart = cursor; selectionEnd = cursor
                    editorSession.submitted(EditorSessionState.Snapshot(cursor, cursor, null), 1, false, SystemClock.uptimeMillis())
                } else cancelTouch()
                return
            }
            if (assist) {
                val epoch = editorSession.epoch
                val ready = if (editorSession.pending || editorSession.ambiguous) refreshEditor(connection, newPress = true)
                    else readBefore(connection, TAIL) != null
                if (connectionProvider() !== connection || editorSession.epoch != epoch) {
                    cancelTouch()
                    return
                }
                if (!ready || !deleteRepeat.hasCredit(editorSession, false, SystemClock.uptimeMillis()) ||
                    editorTail.knownSuffix().isNullOrEmpty() && !editorTail.complete) {
                    nativeTap = true
                }
            }
        }
        if (ordinal > 0 && deleteRepeat.preparedCount == 0) return
        val before = editorTail.knownSuffix()
        val count = if (ordinal > 0) deleteRepeat.preparedCount else if (nativeTap || before.isNullOrEmpty() && !editorTail.complete) -1 else before?.let { BackspacePace.charCountToDelete(it, 0) } ?: -1
        if (count == 0) return
        val accepted = runCatching {
            if (count < 0 && Build.VERSION.SDK_INT >= 24) connection.deleteSurroundingTextInCodePoints(1, 0)
            else connection.deleteSurroundingText(count.coerceAtLeast(1), 0)
        }.getOrDefault(false)
        if (!accepted) {
            cancelTouch()
            editorTail.clear()
            editorSession.reset(connection, -1, -1)
            selectionStart = -1; selectionEnd = -1
            return
        }
        val cursor = if (count > 0) editorTail.afterDelete(if (selectionStart == selectionEnd) selectionStart else -1, count) else null
        if (count < 0) editorTail.clear()
        selectionStart = cursor ?: -1; selectionEnd = cursor ?: -1
        editorSession.submitted(EditorSessionState.Snapshot(selectionStart, selectionEnd, editorTail.knownSuffix(), editorTail.complete), count.coerceAtLeast(1), assist && BackspacePace.removesWord(ordinal), SystemClock.uptimeMillis())
        if (ordinal > 0) deleteRepeat.dispatched()
    }

    private fun startDeleteBurst(connection: InputConnection) {
        deleteConnection = connection
        deleteBurst = true
        deleteRepeat.start(editorSession.epoch)
    }

    /** One press of a key the way a hardware keyboard sends it, for a field that takes no text edits. */
    private fun sendKey(connection: InputConnection, code: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) runCatching {
            connection.sendKeyEvent(KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE))
        }
    }

    private fun finishDeleteBurst() {
        deleteBurst = false
        deleteConnection = null
        deleteRepeat.stop()
    }

    private fun onSpaceDrag(horizontal: Int, vertical: Int) {
        if (!gestureAllowed() || (horizontal == 0 && vertical == 0)) return
        if (!EditorPolicy.typingAssistPermits(editorInfo)) {
            notice("Cursor gestures are off in this field. You can still type.")
            return
        }
        val connection = connectionProvider() ?: return
        clearSpelling()
        if (editorSession.connection !== connection || selectionStart < 0 || selectionEnd < 0) return
        var epoch = editorSession.epoch
        service.cancelFieldPolish()
        service.cancelEditorUndo()
        val selected = selectionStart != selectionEnd
        val window = if (!selected && horizontal != 0) surroundingText(connection) ?: return else null
        val steps = if (selected || horizontal == 0) 1 else abs(horizontal).coerceAtMost(SURROUNDING * 2)
        repeat(steps) {
            if (connectionProvider() !== connection || editorSession.epoch != epoch || !gestureAllowed()) return
            val result = if (selected) {
                val edge = if (horizontal < 0 || vertical < 0) minOf(selectionStart, selectionEnd) else maxOf(selectionStart, selectionEnd)
                edge to edge
            } else if (window != null) {
                CursorNavigator.characterInWindow(window.first, window.second, selectionStart, if (horizontal < 0) -1 else 1)
            } else {
                val extracted = runCatching { connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = MAX_DOCUMENT }, 0) }.getOrNull()
                val text = extracted?.text?.toString()
                if (extracted == null || extracted.startOffset != 0 || extracted.partialStartOffset != -1 || text == null || text.length > MAX_DOCUMENT) {
                    notice("This field does not support cursor jumping.")
                    return
                }
                val edge = if (vertical > 0) text.length else 0
                edge to edge
            } ?: return
            if (result.first == selectionStart && result.second == selectionEnd) return
            if (connectionProvider() !== connection || editorSession.epoch != epoch || !gestureAllowed()) return
            val started = SystemClock.elapsedRealtimeNanos()
            if (!runCatching { connection.setSelection(result.first, result.second) }.getOrDefault(false)) {
                resetCursorWindow()
                return
            }
            if (connectionProvider() !== connection || editorSession.epoch != epoch) return
            val composingStart = editorSession.composingStart
            val composingEnd = editorSession.composingEnd
            selectionStart = result.first
            selectionEnd = result.second
            editorSession.reset(connection, selectionStart, selectionEnd)
            editorSession.composingStart = composingStart
            editorSession.composingEnd = composingEnd
            epoch = editorSession.epoch
            cursorMovedAt = SystemClock.uptimeMillis()
            cursorAcknowledgments.addLast(result.first)
            while (cursorAcknowledgments.size > 64) cursorAcknowledgments.removeFirst()
            editorTail.clear()
            sentenceCap = null
            lastSpace = LastSpace.NONE
            invalidateHeldLetter()
            feedback()
            syncAutoShift()
            if (BuildConfig.DEBUG) KeyLatencyProbe.cursor(started, SystemClock.elapsedRealtimeNanos())
        }
    }

    /**
     * Glide typing acts only with the user's switch on, in a field [EditorPolicy.glidePermits], on the
     * letters page, and while no voice request, Polish or AI selection is running.
     */
    private fun glideAllowed(): Boolean = VoicePreferences.state.value.keys.glideTypingEnabled &&
        EditorPolicy.glidePermits(service.currentInputEditorInfo ?: editorInfo) && gestureAllowed() && keyboard.showsLetters()

    /** Turns glide on the key grid on or off to match [glideAllowed]; off ends a glide in progress. */
    private fun syncGlide() {
        val allowed = glideAllowed()
        keyboard.setGlideEnabled(allowed)
        if (allowed) GlideDecoder.preload(context) else lastGlide = null
    }

    /**
     * A finished glide. The touch-down already typed the first letter, as a tap does; the glided word
     * replaces exactly that letter after a fresh read shows it still sits before the cursor. A letter
     * that waited for its release was never typed, so the word is simply inserted. Anything that cannot
     * be confirmed is left as it is: nothing is deleted blind and nothing is sent twice.
     */
    private fun onGlide(gesture: OdictoKeyboardView.GlideGesture) {
        val connection = connectionProvider() ?: return
        if (!glideAllowed() || editorSession.connection !== connection) return
        val decoder = GlideDecoder.loaded()
        if (decoder == null) {
            GlideDecoder.preload(context)
            notice("Glide typing is getting ready. Try again in a moment.")
            return
        }
        val decoded = decoder.decodeDetailed(gesture.points, layout = gesture.layout, limit = GLIDE_CHOICES,
            hinglishBoost = VoicePreferences.state.value.hinglishOutput, customWords = personal().words)
        val words = decoded.words
        if (words.isEmpty()) return
        val anchor = gesture.anchor
        val held = heldLetter?.takeIf { anchor != null && it.spec === anchor && it.connection === connection &&
            it.generation == editGeneration && selectionStart == it.end && selectionEnd == it.end && !editorSession.ambiguous }
        if (gesture.anchorTyped && held == null) {
            notice("Couldn't confirm the swipe. Check the text.")
            return
        }
        service.cancelFieldPolish()
        service.cancelEditorUndo()
        service.pasteSuggestion.spend()
        clearSpelling(updateView = false)
        keepOriginal = null
        correctionUndo = null
        finishDeleteBurst()
        val epoch = editorSession.epoch
        val capsLock = gesture.capsLock || capitals == TypingAssist.Capitals.CHARACTERS
        val title: Boolean
        val start: Int
        val inserted: String
        if (held != null) {
            // The letter typed at touch-down already carries the capital the keyboard decided on.
            val before = readBeforeCursor(connection, held.text.length + 1)
            if (before == null || !before.endsWith(held.text)) {
                notice("Couldn't confirm the swipe. Check the text.")
                return
            }
            // With a space in front of it, the word can start a sentence that the letter alone did not.
            val previous = before.dropLast(held.text.length)
            val spaced = needsGlideSpace(previous.lastOrNull())
            title = held.text.first().isUpperCase() || spaced && TypingAssist.shouldAutoCap("$previous ", capitals)
            inserted = (if (spaced) " " else "") + glideCase(words[0], title, capsLock)
            start = held.end - held.text.length
            if (replaceBeforeCursor(connection, held.text, inserted, epoch) != GlideEdit.APPLIED) return
        } else {
            if (editorSession.ambiguous) {
                // As for a typed key: an uncertain cursor means the cached text cannot be trusted.
                editorTail.clear()
                selectionStart = -1
                selectionEnd = -1
            }
            val previous = editorTail.textBefore(CAPS_CONTEXT) { readBefore(connection, TAIL) }
            if (connectionProvider() !== connection || editorSession.epoch != epoch) return
            val spaced = needsGlideSpace(previous.lastOrNull())
            title = anchor?.output?.firstOrNull()?.isUpperCase() == true || !editorSession.ambiguous &&
                (if (spaced) TypingAssist.shouldAutoCap("$previous ", capitals) else capital { previous } == true)
            inserted = (if (spaced) " " else "") + glideCase(words[0], title, capsLock)
            start = selectionStart
            write(connection, inserted, epoch = epoch)
            if (start < 0 || selectionStart != start + inserted.length) {
                refreshSpelling()
                return
            }
        }
        invalidateHeldLetter()
        // The shift that capitalised the word is spent, as a tapped letter spends it. Caps lock stays.
        if (!gesture.capsLock) keyboard.setShifted(false)
        sentenceCap = null
        lastSpace = LastSpace.NONE
        lastGlide = GlideCommit(connection, editorSession.epoch, editGeneration, start, inserted, inserted.startsWith(" "),
            words, words[0], title, capsLock, decoded.literal)
        feedback()
        refreshSpelling()
    }

    /** The other words of the last glide, best first, while that word is still before the cursor; else empty. */
    internal fun glideChoices(): List<String> = currentGlide()?.words.orEmpty()

    /**
     * Replaces the last glided word with [word], one of [glideChoices], keeping its capital and its
     * automatic space. Revalidates the editor, the field and the exact text first. Returns true when
     * [word] is now in the field.
     */
    internal fun chooseGlide(word: String): Boolean {
        val glide = currentGlide() ?: return false
        if (word !in glide.words) return false
        if (word == glide.chosen) return true
        val connection = connectionProvider() ?: return false
        if (!glideAllowed() || connection !== glide.connection) { lastGlide = null; return false }
        feedback()
        val replacement = (if (glide.spaced) " " else "") + glideCase(word, glide.title, glide.capsLock)
        if (replaceBeforeCursor(connection, glide.text, replacement, glide.epoch) != GlideEdit.APPLIED) {
            lastGlide = null
            refreshSpelling()
            return false
        }
        lastGlide = glide.copy(epoch = editorSession.epoch, generation = editGeneration, text = replacement, chosen = word)
        refreshSpelling()
        return true
    }

    /** The last glide while nothing has happened since: same field, same cursor, no key, no cursor move. */
    private fun currentGlide(): GlideCommit? = lastGlide?.takeIf {
        it.generation == editGeneration && it.epoch == editorSession.epoch && !editorSession.ambiguous &&
            connectionProvider() === it.connection && editorSession.connection === it.connection &&
            selectionStart == it.start + it.text.length && selectionEnd == selectionStart
    }

    /** One Backspace after a glide: removes the word and its automatic space, after a fresh read shows them. */
    private fun deleteGlided(connection: InputConnection, glide: GlideCommit): Boolean {
        if (!EditorPolicy.glidePermits(service.currentInputEditorInfo ?: editorInfo) || !gestureAllowed()) return false
        return replaceBeforeCursor(connection, glide.text, "", glide.epoch) != GlideEdit.SKIPPED
    }

    private enum class GlideEdit { SKIPPED, APPLIED, UNVERIFIED }

    /**
     * Replaces [expected], proved by a fresh read to sit just before a collapsed cursor, with
     * [replacement] (empty deletes). SKIPPED: nothing was sent. UNVERIFIED: the editor refused part of
     * the edit, so what it holds is unknown; the user is told and nothing is retried.
     */
    private fun replaceBeforeCursor(connection: InputConnection, expected: String, replacement: String, epoch: Long): GlideEdit {
        if (expected.isEmpty() || connectionProvider() !== connection || editorSession.connection !== connection ||
            editorSession.epoch != epoch) return GlideEdit.SKIPPED
        val before = readBeforeCursor(connection, expected.length) ?: return GlideEdit.SKIPPED
        if (!before.endsWith(expected) || connectionProvider() !== connection || editorSession.epoch != epoch) return GlideEdit.SKIPPED
        invalidateHeldLetter()
        val at = selectionStart - expected.length
        var began = false
        val accepted = try {
            began = connection.beginBatchEdit()
            connection.deleteSurroundingText(expected.length, 0) && (replacement.isEmpty() || connection.commitText(replacement, 1))
        } catch (_: Exception) { false }
        finally { if (began) runCatching { connection.endBatchEdit() } }
        if (!accepted || connectionProvider() !== connection || editorSession.epoch != epoch) {
            editorTail.clear()
            editorSession.ambiguous = true
            selectionStart = -1
            selectionEnd = -1
            lastGlide = null
            notice("Couldn't confirm the last change. Check the text.")
            return GlideEdit.UNVERIFIED
        }
        editorTail.afterDelete(selectionStart, expected.length)
        if (replacement.isNotEmpty()) editorTail.afterInsert(at, replacement)
        val cursor = at + replacement.length
        selectionStart = cursor
        selectionEnd = cursor
        editorSession.submitted(EditorSessionState.Snapshot(cursor, cursor, editorTail.knownSuffix(), editorTail.complete),
            if (replacement.isEmpty()) expected.length else 0, replacement.isEmpty(), SystemClock.uptimeMillis())
        sentenceCap = null
        lastSpace = LastSpace.NONE
        return GlideEdit.APPLIED
    }

    /**
     * A fresh read of up to [length] characters before the cursor, only while the tracked cursor is
     * collapsed and the editor agrees on that (by position when it reports one). Null otherwise.
     */
    private fun readBeforeCursor(connection: InputConnection, length: Int): String? {
        if (selectionStart < 0 || selectionStart != selectionEnd) return null
        val epoch = editorSession.epoch
        val value = runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                val read = connection.getSurroundingText(length, 0, 0) ?: return null
                if (read.selectionStart != read.selectionEnd || read.selectionStart !in 0..read.text.length) return null
                if (read.offset >= 0 && read.offset + read.selectionStart != selectionStart) return null
                read.text.subSequence(0, read.selectionStart).toString()
            } else {
                if (!connection.getSelectedText(0).isNullOrEmpty()) return null
                connection.getTextBeforeCursor(length, 0)?.toString()
            }
        }.getOrNull() ?: return null
        return value.takeIf { connectionProvider() === connection && editorSession.epoch == epoch }
    }

    /** Word spacing: a glided word after a letter, digit or mark gets a space; after a space, line break or opening mark it does not. */
    private fun needsGlideSpace(previous: Char?): Boolean =
        previous != null && !previous.isWhitespace() && previous !in GLIDE_NO_SPACE_AFTER

    private fun glideCase(word: String, title: Boolean, capsLock: Boolean): String = when {
        capsLock -> word.uppercase(java.util.Locale.ROOT)
        title -> word.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        else -> word
    }

    private fun gestureAllowed(): Boolean =
        !VoiceSession.state.value.busy && !service.isPolishBusy() && DictationCoordinator.aiSelection == null && EditorPolicy.typingAssistPermits(editorInfo)

    private fun invalidateHeldLetter() {
        editGeneration++
        heldLetter = null
    }

    /** If replacement can't be verified, choose the character before sending anything to the host. */
    private fun deferredLetter(): ((OdictoKeyboardView.KeySpec) -> Unit)? {
        if (EditorPolicy.typingAssistPermits(editorInfo) && !editorSession.ambiguous &&
            selectionStart >= 0 && selectionEnd >= 0) return null
        val epoch = editorSession.epoch
        val generation = editGeneration
        return { spec ->
            if (editGeneration == generation && editorSession.epoch == epoch && connectionProvider() === editorSession.connection) {
                onKey(spec)
            }
        }
    }

    /**
     * Replaces a letter typed at touch-down with the symbol chosen from its strip. Two things must hold at the
     * release. The touch still belongs to the same field: no other key, restart or outside edit ended it
     * ([heldLetter] is this letter). And the field itself proves the letter still sits before the cursor
     * ([heldProof]): its absolute cursor position is enough alone, so a cursor report that arrived late from a slow
     * app cannot drop the symbol; a field that gives no absolute position also needs the keyboard's own count to be
     * undoubted. A refusal says so in the notice line, because the strip showed the symbol as chosen.
     */
    private fun holdChoice(spec: OdictoKeyboardView.KeySpec): ((String) -> Boolean)? {
        val letter = heldLetter?.takeIf { it.spec === spec } ?: return null
        val epoch = editorSession.epoch
        val end = letter.end
        fun current() = heldLetter === letter && editorSession.epoch == epoch &&
            connectionProvider() === letter.connection && editorSession.connection === letter.connection &&
            gestureAllowed() && EditorPolicy.typingAssistPermits(service.currentInputEditorInfo ?: editorInfo)
        fun counted() = editGeneration == letter.generation && !editorSession.ambiguous && selectionStart == end && selectionEnd == end
        if (!current()) return null
        return accept@{ choice ->
            if (choice == letter.text) return@accept true
            val proof = if (current()) heldProof(letter) else HeldProof.NONE
            if (!current() || proof == HeldProof.NONE || proof == HeldProof.RELATIVE && !counted()) {
                notice("Couldn't add the symbol. Check the text.")
                return@accept false
            }

            val connection = letter.connection
            var batched = false
            var selected = false
            val accepted = try {
                batched = connection.beginBatchEdit()
                if (current()) selected = connection.setSelection(end - letter.text.length, end)
                selected && current() && connection.commitText(choice, 1)
            } catch (_: Exception) { false }
            finally { if (batched) runCatching { connection.endBatchEdit() } }
            if (current()) {
                if (accepted) onExternalEdit(end, end)
                else if (selected) {
                    // A failed commit may have left the original letter selected. Restore the cursor
                    // only when a fresh read still shows exactly that range.
                    if (heldProof(letter, selected = true) != HeldProof.NONE && current()) {
                        runCatching { connection.setSelection(end, end) }
                    }
                    if (current()) onExternalEdit(-1, -1)
                }
            }
            if (!accepted) notice("Couldn't add the symbol. Check the text.")
            accepted
        }
    }

    /** What one fresh read of the field proves about a held letter. */
    private enum class HeldProof {
        /** The letter is not before the cursor, or the field did not answer. */
        NONE,
        /** The letter is before a collapsed cursor; the field gives no absolute position. */
        RELATIVE,
        /** The letter is before the cursor, and the cursor is at the position the letter ended at. */
        ABSOLUTE,
    }

    /**
     * Reads the field once. With [selected] the letter must be the selection itself (the state between the two
     * steps of a replacement) and not the text before a collapsed cursor.
     */
    private fun heldProof(letter: HeldLetter, selected: Boolean = false): HeldProof = runCatching {
        val connection = letter.connection
        val length = letter.text.length
        val start = if (selected) letter.end - length else letter.end
        // A field that gives no position proves the place only by its text. One letter proves little (an equal
        // letter can stand elsewhere), so the read is compared with all the keyboard knows before the cursor.
        val known = if (selected) "" else editorTail.knownSuffix()?.takeLast(HELD_CONTEXT)?.takeIf { it.endsWith(letter.text) } ?: letter.text
        if (Build.VERSION.SDK_INT >= 31) {
            val read = connection.getSurroundingText(if (selected) 0 else known.length, 0, 0) ?: return@runCatching HeldProof.NONE
            val from = read.selectionEnd - length
            val text = from >= 0 && read.selectionEnd <= read.text.length &&
                read.selectionEnd - read.selectionStart == letter.end - start &&
                read.text.subSequence(from, read.selectionEnd).toString() == letter.text
            when {
                !text -> HeldProof.NONE
                // The platform's default answer for a field that cannot say where its text starts.
                read.offset < 0 -> if (selected || read.text.subSequence(0, read.selectionEnd).endsWith(known)) HeldProof.RELATIVE else HeldProof.NONE
                read.offset + read.selectionStart == start && read.offset + read.selectionEnd == letter.end -> HeldProof.ABSOLUTE
                else -> HeldProof.NONE
            }
        } else {
            val text = (if (selected) connection.getSelectedText(0) else connection.getTextBeforeCursor(length, 0))?.toString() == letter.text
            val read = connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = length + 1 }, 0)
            when {
                !text -> HeldProof.NONE
                read == null || read.startOffset < 0 -> when {
                    selected -> HeldProof.RELATIVE
                    !connection.getSelectedText(0).isNullOrEmpty() -> HeldProof.NONE
                    connection.getTextBeforeCursor(known.length, 0)?.endsWith(known) == true -> HeldProof.RELATIVE
                    else -> HeldProof.NONE
                }
                read.startOffset + read.selectionStart == start && read.startOffset + read.selectionEnd == letter.end -> HeldProof.ABSOLUTE
                else -> HeldProof.NONE
            }
        }
    }.getOrDefault(HeldProof.NONE)

    private fun resetCursorWindow() {
        cursorWindow = null
        cursorConnection = null
        cursorAcknowledgments.clear()
    }

    private fun surroundingText(connection: InputConnection): Pair<String, Int>? {
        val cached = cursorWindow
        if (cursorConnection === connection && cached != null && SystemClock.uptimeMillis() - cursorMovedAt < 250 &&
            selectionStart > cached.second && selectionStart < cached.second + cached.first.length) return cached
        val before = runCatching { connection.getTextBeforeCursor(SURROUNDING, 0)?.toString() }.getOrNull() ?: return null
        val after = runCatching { connection.getTextAfterCursor(SURROUNDING, 0)?.toString() }.getOrNull() ?: return null
        val offset = selectionStart - before.length
        if (offset < 0) return null
        return ((before + after) to offset).also {
            cursorWindow = it
            cursorConnection = connection
        }
    }

    private fun show(next: OdictoKeyboardView.Page) {
        clearSpelling()
        keyboard.stopRepeating()
        keyboard.showPage(next)
        refreshSpelling()
    }

    private fun toggleVoice() {
        service.cancelFieldPolish()
        service.cancelEditorUndo()
        val reason = EditorPolicy.voiceRefusal(editorInfo)
        if (reason != null) { notice(reason); return }
        val control = voiceControl ?: return
        if (VoiceSession.state.value.active) VoiceSession.finish(context) else if (!VoiceSession.state.value.busy) VoiceSession.start(context, true)
        control.render(VoiceSession.state.value)
    }

    /** The Backspace beside the open emoji works as the one on the keys: a press deletes at once, a hold goes on. */
    @android.annotation.SuppressLint("ClickableViewAccessibility") // TalkBack presses through the click listener.
    private fun holdToDelete(button: View) {
        button.setOnClickListener { keyboard.holdBackspace(); keyboard.releaseBackspace() }
        button.setOnTouchListener { view, event ->
            val held = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> false
                else -> view.isPressed && event.x >= 0f && event.x < view.width && event.y >= 0f && event.y < view.height
            }
            if (held != view.isPressed) {
                view.isPressed = held
                if (held) keyboard.holdBackspace() else keyboard.releaseBackspace()
            }
            true
        }
    }

    private fun toggleEmoji() {
        feedback()
        if (emojiPanel.visibility == View.VISIBLE) { closePanels(); return }
        val info = service.currentInputEditorInfo ?: editorInfo
        editorInfo = info
        val reason = EditorPolicy.emojiRefusal(info, service.currentInputConnection != null)
        if (reason != null) { notice(reason); return }
        closePanels()
        buildEmojiPanel()
        showPanel(emojiPanel)
        functionRow.findViewById<View>(R.id.function_backspace).visibility = View.VISIBLE
        markDock(functionRow.findViewById(R.id.function_emoji))
    }

    private fun toggleClipboard() {
        feedback()
        if (clipboardPanel.visibility == View.VISIBLE) { closePanels(); return }
        val reason = EditorPolicy.clipboardRefusal(editorInfo)
        if (reason != null) { notice(reason); return }
        closePanels()
        // The panel always opens, including when the clipboard is empty. Showing "nothing copied" as
        // a floating notice instead put the message somewhere the user could not connect to this button.
        buildClipboardPanel()
        showPanel(clipboardPanel)
        markDock(functionRow.findViewById(R.id.function_clipboard))
    }

    /**
     * A panel takes the place of the letter grid instead of being stacked below it. The IME window is
     * capped near half the screen, so appending a panel put it outside the visible region and the
     * feature looked broken. The grid goes INVISIBLE rather than GONE so the slot keeps its height
     * and the panel fills exactly the space the keys occupied. The function row stays visible so its
     * buttons remain a toggle.
     */
    private fun showPanel(panel: View) {
        clearSpelling()
        val slot = contentSlot
        val height = keyboard.height.coerceAtLeast(keyboard.measuredHeight)
        // A match_parent panel inside a wrap_content slot measures as nothing, so the clipboard
        // and emoji views were in the tree and still invisible. Pin the slot to the key grid.
        if (height > 0 && slot.layoutParams != null) {
            slot.layoutParams = slot.layoutParams.apply { this.height = height }
        }
        keyboard.cancelTouch()
        keyboard.visibility = View.INVISIBLE
        syncAutoShift()
        syncGlide()
        panel.animate().cancel()
        panel.visibility = View.VISIBLE
        // transitions.dev panel reveal: it rises a few dp as it fades in on the smooth-out curve. Size never animates,
        // and the system animator setting (which "remove animations" turns off) is honoured.
        if (PressSurface.animationsOn()) {
            panel.alpha = 0f
            panel.translationY = dp(10).toFloat()
            panel.animate().alpha(1f).translationY(0f).setDuration(250L).setInterpolator(PressSurface.SMOOTH_OUT).withLayer().start()
        } else {
            panel.alpha = 1f
            panel.translationY = 0f
        }
        panel.bringToFront()
    }

    private fun closePanels() {
        // Every field focus comes through here, mostly with nothing open: only a real change may ask
        // the keyboard window for a new layout.
        val slot = contentSlot
        val params = slot.layoutParams
        if (params != null && params.height != android.view.ViewGroup.LayoutParams.WRAP_CONTENT) {
            params.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            slot.layoutParams = params
        }
        keyboard.visibility = View.VISIBLE
        // Closing is immediate. Stop any fade still running so the next open starts clean.
        PressSurface.rest(emojiPanel)
        emojiPanel.visibility = View.GONE
        if (emojiPanel.childCount > 0) emojiPanel.removeAllViews()
        PressSurface.rest(clipboardPanel)
        clipboardPanel.visibility = View.GONE
        if (clipboardPanel.childCount > 0) clipboardPanel.removeAllViews()
        clipboard.close()
        keyboard.releaseBackspace()
        functionRow.findViewById<View>(R.id.function_backspace).apply { isPressed = false; visibility = View.GONE }
        markDock(null)
        refreshSpelling()
    }

    /**
     * Builds the emoji panel with a persistent favourites row on top.
     *
     * A favourites row that only appears on long-press would be invisible until discovered and easy
     * to trigger by accident, so the five pins are always shown and long-press is used only to pin
     * or unpin.
     */
    private fun buildEmojiPanel() {
        val scroll = ScrollView(context).apply { contentDescription = "Emoji list" }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        emojiPanel.addView(emojiFilters(), LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        if (emojiPage == PAGE_RECENT) {
            val keys = VoicePreferences.state.value.keys
            if (keys.pinnedEmoji.isNotEmpty()) {
                column.addView(sectionLabel("Pinned"))
                column.addView(emojiRow(keys.pinnedEmoji))
                column.addView(divider())
            }
            column.addView(sectionLabel("Recent"))
            val recent = (keys.recentEmoji + EmojiCatalog.recent).distinct().take(EmojiCatalog.PAGE_SIZE)
            column.addView(emojiRow(recent))
        } else {
            val page = EmojiCatalog.categories.firstOrNull { it.label == emojiPage }
            if (page != null) column.addView(emojiRow(page.emoji))
        }
        scroll.addView(column)
        emojiPanel.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            0, 1f,
        ))
        // A new category fades and rises in; pinning or reopening does not, so the grid never flickers under a tap.
        if (fadeNextEmojiPage) {
            fadeNextEmojiPage = false
            PressSurface.riseIn(scroll, 6f, 200L)
        }
    }

    private fun sectionLabel(title: String): TextView = TextView(context).apply {
        text = title
        textSize = 12f
        typeface = OdictoKeyboardView.typefaceFor(context)
        setTextColor(context.getColor(R.color.odicto_text_muted))
        setPadding(dp(8), dp(8), dp(8), dp(4))
    }

    /** Category selector: a scrolling row of pills. Each pill is 32dp tall inside a 48dp touch row. */
    private fun emojiFilters(): View {
        val row = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            contentDescription = "Emoji categories"
        }
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        val base = OdictoKeyboardView.typefaceFor(context)
        val medium = if (Build.VERSION.SDK_INT >= 28) android.graphics.Typeface.create(base, 500, false) else base
        // The 8dp vertical inset leaves a 32dp pill; the full 48dp row stays tappable.
        val choices = listOf(PAGE_RECENT) + EmojiCatalog.categories.map { it.label }
        for (choice in choices) {
            val selected = choice == emojiPage
            line.addView(TextView(context).apply {
                text = choice
                contentDescription = "Emoji category $choice"
                isSelected = selected
                textSize = 13f
                typeface = if (selected) medium else base
                setTextColor(context.getColor(if (selected) R.color.odicto_text_strong else R.color.odicto_text_muted))
                gravity = android.view.Gravity.CENTER
                // A resting fill when selected, and the same soft fade as every other control when pressed.
                background = PressSurface.tile(context, 16f, base = if (selected) context.getColor(R.color.odicto_panel_pill_selected) else 0, insetVDp = 8f)
                PressSurface.pressInSoft(this)
                // After the background: assigning a background replaces the view's padding.
                setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener {
                    feedback()
                    val scrollX = row.scrollX
                    if (choice != emojiPage) fadeNextEmojiPage = true
                    emojiPage = choice
                    emojiPanel.removeAllViews()
                    buildEmojiPanel()
                    (emojiPanel.getChildAt(0) as? android.widget.HorizontalScrollView)?.let { filters ->
                        filters.post { filters.scrollTo(scrollX, 0) }
                    }
                }
            }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            })
        }
        row.addView(line)
        return row
    }

    /** The gap between two sections. Sections are separated by spacing only; no rule is drawn. */
    private fun divider(): View = View(context).apply {
        layoutParams = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(12))
    }

    private fun emojiRow(entries: List<String>): View {
        val grid = GridLayout(context).apply { columnCount = GRID_COLUMNS }
        for (entry in entries) grid.addView(emojiCell(entry), emojiPlace())
        // A row that is not full keeps its empty places, so its emoji line up with the rows around it.
        repeat(GRID_COLUMNS - entries.size) { grid.addView(android.widget.Space(context), emojiPlace()) }
        return grid
    }

    private fun emojiPlace() = GridLayout.LayoutParams().apply {
        width = 0
        height = dp(48)
        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
    }

    private fun emojiCell(entry: String): View = TextView(context).apply {
        text = entry
        // Emoji are pictures: a fixed size keeps them inside the 48dp cell at any font scale.
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 26f)
        // The key face has no emoji; forcing it here would draw blank boxes.
        typeface = android.graphics.Typeface.DEFAULT
        gravity = android.view.Gravity.CENTER
        setTextColor(context.getColor(R.color.odicto_toolbar_icon))
        // A soft tile and a small press-in are the only feedback, so a tap never animates the grid itself.
        background = PressSurface.tile(context, 12f, insetDp = 2f)
        PressSurface.pressIn(this)
        contentDescription = if (VoicePreferences.state.value.keys.pinnedEmoji.contains(entry)) {
            "Emoji $entry, pinned. Long press to unpin."
        } else {
            "Emoji $entry. Long press to pin."
        }
        setOnClickListener { commitEmoji(entry) }
        setOnLongClickListener { togglePin(entry); true }
    }

    /** Adds or removes a pin, capped at five, and refreshes the panel so the row updates at once. */
    private fun togglePin(entry: String) {
        val context = this.context
        VoicePreferences.update(context) { settings ->
            settings.copy(keys = VoicePreferences.withPinned(entry, settings.keys))
        }
        // Rebuilding the panel must not throw away where the user was looking.
        val filtersX = (emojiPanel.getChildAt(0) as? android.widget.HorizontalScrollView)?.scrollX ?: 0
        val listY = (emojiPanel.getChildAt(1) as? ScrollView)?.scrollY ?: 0
        emojiPanel.removeAllViews()
        buildEmojiPanel()
        (emojiPanel.getChildAt(0) as? android.widget.HorizontalScrollView)?.let { it.post { it.scrollTo(filtersX, 0) } }
        (emojiPanel.getChildAt(1) as? ScrollView)?.let { it.post { it.scrollTo(0, listY) } }
    }

    private fun buildClipboardPanel() {
        clipboard.mount(clipboardPanel,
            canPaste = { EditorPolicy.clipboardPermits(editorInfo) && connectionProvider() != null },
            onPaste = { commit(it) },
        )
    }

    fun showClipboardNotice(message: String) = notice(message)

    private fun commitEmoji(text: String) {
        feedback()
        val info = service.currentInputEditorInfo ?: editorInfo
        val reason = EditorPolicy.emojiRefusal(info)
        if (reason != null) { notice(reason); return }
        val connection = connectionProvider() ?: return
        service.cancelFieldPolish()
        service.cancelEditorUndo()
        onExternalEdit(selectionStart, selectionEnd)
        write(connection, text)
        // Retain category, scroll position and tile identity so consecutive taps stay predictable.
        VoicePreferences.update(context) { settings ->
            settings.copy(keys = VoicePreferences.rememberEmoji(text, settings.keys))
        }
    }

    private fun commit(text: String) {
        if (!EditorPolicy.clipboardPermits(editorInfo)) return
        val connection = connectionProvider() ?: return
        service.cancelFieldPolish()
        service.cancelEditorUndo()
        onExternalEdit(selectionStart, selectionEnd)
        write(connection, text)
        closePanels()
    }

    private fun switchKeyboard() {
        feedback()
        // A dedicated key is the fastest route; the picker covers devices with more than two keyboards.
        if (Build.VERSION.SDK_INT >= 28 && service.shouldOfferSwitchingToNextInputMethod()) service.switchToNextInputMethod(false)
        else service.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker()
    }

    /**
     * Explains a refusal inside the keyboard, over the key grid and next to the control that was
     * tapped. One explanation per gesture: repeated taps within the cooldown get one clear reason,
     * not a loop. With the keys folded away there is no key grid to show it over, so the header's status
     * line says it, unless that line is following a dictation.
     */
    private fun notice(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotice < 1500) return
        lastNotice = now
        if (typingArea.visibility != View.VISIBLE && !VoiceSession.state.value.busy) {
            service.showKeyboardNotice(message)
            return
        }
        noticeBanner.text = message
        noticeBanner.visibility = View.VISIBLE
        PressSurface.toastIn(noticeBanner)
        handler.removeCallbacks(hideNoticeTask)
        handler.postDelayed(hideNoticeTask, NOTICE_MS)
    }

    private fun hideNotice() {
        PressSurface.rest(noticeBanner)
        noticeBanner.visibility = View.GONE
    }

    /** Available capabilities are full strength; refused ones are dimmed but still answer taps. */
    private fun capability(view: View, available: Boolean) {
        view.alpha = if (available) 1f else DIMMED_ALPHA
    }

    private fun feedback() {
        Haptics.tap(context, VoicePreferences.levelOf(VoicePreferences.state.value))
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        const val GRID_COLUMNS = 8
        const val DOCK_TINT_MS = 200L
        /** How much text before the cursor must match before a held letter is replaced in a field that gives no position. */
        const val HELD_CONTEXT = 24
        const val SURROUNDING = 2048
        const val MAX_DOCUMENT = 100_000
        const val TAIL = 96
        /** How far a formatter moves the cursor when it adds or removes its own marks, as in +1 (555). */
        const val FORMAT_REACH = 3
        const val CAPS_CONTEXT = 16
        const val CAPS_PROBE_MS = 120L
        const val NOTICE_MS = 2500L
        const val DIMMED_ALPHA = 0.35f
        const val PAGE_RECENT = "Recent"
        const val GLIDE_CHOICES = 3
        /** Opening brackets, quotes, slash and hyphen: a glided word sticks to them. */
        const val GLIDE_NO_SPACE_AFTER = "([{\"'/-\u201C\u2018"
    }
}
