package app.odicto.mobile.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import app.odicto.mobile.BuildConfig
import app.odicto.mobile.R
import app.odicto.mobile.storage.KeySettings
import app.odicto.mobile.storage.VoicePreferences
import kotlin.math.abs
import kotlin.math.min
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/**
 * The Odicto key grid, built in code rather than from a platform `Keyboard` XML resource.
 *
 * A hand-drawn grid is used deliberately: the platform XML format addresses keys by `keyCode`, and
 * those constants collide with printable characters, so a layout-driven keyboard cannot tell a
 * backspace from the letter "c" without a side table. Owning the keys also lets the spacebar carry a
 * control gesture and lets every key be sized proportionally to the screen instead of to fixed dp.
 *
 * Non-character keys draw a vector icon rather than a text glyph. Arrow and enter symbols rendered as
 * text were unreadable at key size and were corrupted by encoding on the way into the build.
 */
class OdictoKeyboardView(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    fun interface OnKey {
        fun onKey(spec: KeySpec)
    }

    enum class Key {
        SHIFT, BACKSPACE, ENTER, SWITCH, LETTERS, NUMBERS, SYMBOLS, SPACE,
        CHARACTER,
    }

    /**
     * [weight] is the key's share of its row. Rows are normalised, so a row may not total exactly
     * 10 units: the bottom row is intentionally lighter on the left to leave room for the spacebar.
     */
    data class KeySpec(
        val key: Key,
        val label: String,
        val output: String,
        val weight: Float,
        val icon: Int = 0,
        /** Mode keys (123, ABC, #+=) draw a little smaller than the letters. */
        val control: Boolean = false,
        /**
         * Which deletion this is in a held backspace. 0 is the touch-down.
         * The controller uses it to switch from letters to words. Other keys leave it at 0.
         */
        val repeatOrdinal: Int = 0,
        val touchAtNanos: Long = 0L,
        val hapticAtNanos: Long = 0L,
    )

    private val handler = Handler(Looper.getMainLooper())
    private data class GeometryInputs(val width: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val density: Float, val orientation: Int)
    private var geometryInputs: GeometryInputs? = null
    private var geometryHeight = -1
    private var split = false
    private var splitPitch = 0
    private var splitEdge = 0
    private var splitGap = 0
    private var spaceHold: Runnable? = null
    private var holdCapture: ((KeySpec) -> ((String) -> Boolean)?)? = null
    private var deferLetter: (() -> ((KeySpec) -> Unit)?)? = null
    private var pendingLetter: PendingLetter? = null
    private var holdShow: Runnable? = null
    /** The pressed key's touch area while its hold is still pending: leaving it cancels the hold. */
    private var holdBounds: Rect? = null
    private var holdX = 0f
    private var hold: HoldChoice? = null
    private var spaceGesture: SpaceGesture? = null
    private var repeating = false
    private var repeatRunnable: Runnable? = null
    private var onKey: OnKey = OnKey { }
    private var onBackspaceReleased: (() -> Unit)? = null
    private var dragListener: ((Int, Int) -> Unit)? = null
    private var dragAllowed: () -> Boolean = { true }
    private val cells = mutableListOf<Cell>()
    private var activeCell: Cell? = null
    private var primaryId = -1
    private var secondaryId = -1
    private var secondaryCell: Cell? = null
    private var repeatOwnerId = -1
    private var oneShot = false
    private var capsLocked = false
    /** The owner says the next letter will be a capital (sentence start). Shown like a one-shot shift. */
    private var autoShift = false
    private var lockOnNextTap = false
    /** The finger that rests on Shift, or -1. Every letter typed beside it is a capital. */
    private var shiftId = -1
    private var shiftUsed = false
    private var onAutoShiftRefused: (() -> Unit)? = null
    private var lastShiftTap = 0L
    /** Drawn in [dispatchDraw] so the letter is visible on every row, including the top one. */
    private var magnifierText: String? = null
    private var magnifierAnchor: Rect? = null
    /** The comma hold in progress. Whoever ends it gets the redraw here, so an open strip never stays on screen. */
    private var punctual: ActivePunct? = null
        set(value) {
            val shown = field?.strip != null
            field = value
            if (shown) invalidate()
        }
    private var punctualShow: Runnable? = null
    private var enterKind = ImeActions.Kind.NEWLINE
    private var enterLabel: String? = null
    /** The action key also offers a new line on a hold. Then its action waits for the release. */
    private var enterNewLine = false
    private var pendingEnter: Cell? = null
    private var activePage: Page = Page.LETTERS
    // Read once from this view's own context, which is built for the day or night palette; a theme change
    // rebuilds the keyboard, so nothing here needs to repaint live.
    private val bubbleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.odicto_bubble_fill) }
    private val bubbleShade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.odicto_bubble_shade) }
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.odicto_key_label)
        textAlign = Paint.Align.CENTER
    }
    private val popFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.odicto_popup_fill) }
    private val popEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.odicto_popup_edge)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }
    private val popSelected = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.odicto_key_accent) }
    /** The pressed-key magnifier's hairline edge, the same ink as the hold pop-over's. */
    private val bubbleEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.odicto_popup_edge)
        style = Paint.Style.STROKE
        strokeWidth = 0.75f * resources.displayMetrics.density
    }
    private val keyColors = KeyColors(context)
    private val glidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.odicto_glide_trail) }

    /**
     * Glide (swipe) typing. The owner turns it on only for an eligible field (see
     * [EditorPolicy.glidePermits]); a view on its own never glides. A touch on a letter still types
     * that letter at once, exactly as with glide off. Only when the finger then travels across the
     * keys does the touch become a glide: the hold and preview end, a trail follows the finger, and
     * the release hands the path to the owner, who replaces the letter typed at touch-down.
     */
    private var glideEnabled = false
    private var onGlide: ((GlideGesture) -> Unit)? = null
    private val glideTrail = GlideTrail(GLIDE_STEP_DP * resources.displayMetrics.density)
    private var glideArmed = false
    private var gliding = false
    private var glideStart: Cell? = null
    private var glideAnchor: KeySpec? = null
    private var glideAnchorTyped = false
    private var glideCapsLock = false
    private var glideGeometry: Pair<GlideDecoder.Layout, Float>? = null

    /**
     * A finished glide. [points] are x, y pairs in key pitches, in the same units as [layout].
     * [anchor] is the letter the touch-down produced; [anchorTyped] says whether it was sent to the
     * editor (false when the editor could not confirm and the letter waited for the release).
     */
    internal class GlideGesture(
        val points: FloatArray,
        val layout: GlideDecoder.Layout,
        val anchor: KeySpec?,
        val anchorTyped: Boolean,
        val capsLock: Boolean,
    )

    init {
        orientation = VERTICAL
        isClickable = true
        Haptics.prepare(context)
        buildRows()
    }

    /**
     * Asked when a letter hold opens. A non-null answer can replace an already typed letter with the
     * symbol or capital the user releases on.
     */
    fun setHoldChoiceListener(capture: (KeySpec) -> ((String) -> Boolean)?) { holdCapture = capture }

    /** Lets the editor request one commit on release when an immediate letter couldn't be safely replaced. */
    internal fun setDeferredLetterListener(prepare: () -> ((KeySpec) -> Unit)?) { deferLetter = prepare }

    fun setAutoShiftRefusedListener(listener: () -> Unit) { onAutoShiftRefused = listener }

    internal fun setGlideListener(listener: (GlideGesture) -> Unit) { onGlide = listener }

    /** Turning glide off ends a glide in progress without handing it on. */
    internal fun setGlideEnabled(enabled: Boolean) {
        if (glideEnabled == enabled) return
        glideEnabled = enabled
        if (!enabled) resetGlide()
    }

    internal fun glideEnabled(): Boolean = glideEnabled

    internal fun gliding(): Boolean = gliding

    /** The choices of the open hold strip, left to right, or null while none is open. */
    internal fun visibleHold(): List<String>? = hold?.options
    /** The marks of the comma or period strip while it is open, in drawn order. */
    internal fun visiblePunctuation(): List<String>? = punctual?.strip?.options
    internal fun selectedPunctuation(): String? = punctual?.let { active -> active.strip?.options?.getOrNull(active.index) }

    /** The choice a release would type now, or null. */
    internal fun selectedHold(): String? = hold?.let { it.options.getOrNull(it.index) }

    internal fun autoShifted(): Boolean = autoShift

    internal fun showsLetters(): Boolean = activePage == Page.LETTERS && !quick && visibility == VISIBLE

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelTouch()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    fun setOnKeyListener(listener: OnKey) { onKey = listener }
    private var backspaceRepeatGate: () -> Boolean = { true }
    fun setBackspaceRepeatGate(gate: () -> Boolean) { backspaceRepeatGate = gate }
    fun setBackspaceReleaseListener(listener: () -> Unit) { onBackspaceReleased = listener }
    fun setDragListener(listener: (Int, Int) -> Unit, allowed: () -> Boolean) { dragListener = listener; dragAllowed = allowed }

    /** Stops a held backspace. Does not cancel other work posted on this view. */
    fun stopRepeating() {
        repeatRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable = null
        repeating = false
    }

    fun cancelTouch(countInvalidation: Boolean = true) {
        if (countInvalidation && (activeCell != null || secondaryCell != null)) KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.INTERACTION_INVALIDATED)
        spaceGesture?.cancel()
        spaceGesture = null
        resetGlide()
        releaseActive()
        clearSecondary()
        releaseBackspace()
        primaryId = -1
    }

    override fun onDetachedFromWindow() {
        cancelTouch()
        super.onDetachedFromWindow()
    }

    internal fun enterAction(): ImeActions.Kind = enterKind

    /**
     * What the bottom-right key does. With [newLine], an action key (Done, Send and the like) also types a new line
     * when it is held: the action then fires on release, as it must once a hold can mean something else.
     */
    internal fun setEnterAction(kind: ImeActions.Kind, label: String? = kind.label, newLine: Boolean = false) {
        enterKind = kind
        enterLabel = label
        enterNewLine = newLine && kind != ImeActions.Kind.NEWLINE
        applyEnterFace()
    }

    /** The labels of the keys that show the mark for "a hold offers more", in layout order. */
    internal fun keysMarkedForHold(): List<String> = (0 until childCount).flatMap { row ->
        val line = getChildAt(row) as? LinearLayout ?: return@flatMap emptyList()
        (0 until line.childCount).mapNotNull { (line.getChildAt(it) as? KeyCap)?.takeIf { cap -> cap.more }?.contentDescription?.toString() }
    }

    internal fun keyGapDp(): Float = 2f

    /** The character drawn above the pressed key, if a finger is down on one. */
    internal fun visiblePreview(): String? = magnifierText

    /**
     * Feeds a key press through the shared haptic setting. The keyboard produced no feedback at all
     * before, so there was no way to confirm a key had registered without watching the text appear.
     */
    private var touchEntryNanos = 0L

    private fun tapFeedback(touchAtNanos: Long = touchEntryNanos): Long {
        val level = VoicePreferences.levelOf(VoicePreferences.state.value)
        if (level <= 0) return 0L
        return Haptics.tapMeasured(context, level, touchAtNanos = touchAtNanos)
    }

    fun setShifted(shifted: Boolean) {
        oneShot = shifted
        if (!shifted) {
            capsLocked = false
            autoShift = false
            lockOnNextTap = false
        }
        relabel()
    }

    /**
     * One tap arms the next letter. A second tap while that is armed locks capitals.
     * A tap during caps lock turns it off.
     */
    fun cycleShift() {
        val now = android.os.SystemClock.uptimeMillis()
        val quick = now - lastShiftTap < SHIFT_DOUBLE_MS
        if (capsLocked) {
            capsLocked = false
            lockOnNextTap = false
            refuseShift()
        } else if ((oneShot || lockOnNextTap) && quick) {
            capsLocked = true
            oneShot = false
            lockOnNextTap = false
        } else if (autoShift || oneShot) {
            // Both can be true if a cursor read completed after a manual Shift press.
            lockOnNextTap = autoShift
            refuseShift()
        } else {
            oneShot = true
            lockOnNextTap = false
        }
        lastShiftTap = now
        relabel()
    }

    private fun refuseShift() {
        oneShot = false
        autoShift = false
        onAutoShiftRefused?.invoke()
    }

    /**
     * Shows that the next letter will be a capital without the user asking. The owner decides when;
     * the keys, the shift key and the pressed-key preview then all show what will be typed.
     */
    fun setAutoShift(on: Boolean) {
        if (autoShift == on) return
        autoShift = on
        relabel()
    }

    fun currentShift(): Boolean = activePage == Page.LETTERS && upperCase()

    private fun upperCase(): Boolean = capsLocked || oneShot || autoShift || shiftId != -1

    private fun consumeOneShot() {
        lockOnNextTap = false
        if (shiftId != -1) { shiftUsed = true; return }
        if (!oneShot || capsLocked) return
        oneShot = false
        relabel()
    }

    /** A Shift that was held for the letters typed meanwhile ends with them. Only tapped, it stays for the next one. */
    private fun releaseShift(ownerId: Int) {
        if (ownerId == -1 || shiftId != ownerId) return
        shiftId = -1
        if (shiftUsed) oneShot = false
        shiftUsed = false
        relabel()
    }

    private var enterMatched = false

    /**
     * Shows [page]. Refocusing the same page keeps its key views. Shift only ever capitalises the
     * letters page.
     */
    fun showPage(page: Page) {
        // Geometry and appearance changes call rebuild() themselves, so matching rows are current rows.
        if (page == activePage && childCount > 0) {
            cancelTouch()
            return
        }
        rebuild(page)
    }

    private fun rebuild(page: Page) {
        cancelTouch()
        glideGeometry = null
        if (activePage.isNumpad != page.isNumpad) geometryInputs = null
        if (page.isNumpad) split = false
        removeAllViews()
        cells.clear()
        releaseActive()
        enterMatched = false
        activePage = page
        for (row in layoutFor(page)) addRow(row)
        relabel()
        applyEnterFace()
        requestLayout()
    }

    enum class Page {
        LETTERS, NUMBERS, SYMBOLS, NUMPAD, NUMPAD_SIGNED, NUMPAD_DECIMAL, NUMPAD_SIGNED_DECIMAL, PHONE;

        val isNumpad: Boolean get() = this != LETTERS && this != NUMBERS && this != SYMBOLS
    }

    private var quick = false

    /**
     * Turns this view into the always-visible quick-edit row: comma, period, space, backspace and
     * enter. It is the same key engine as the grid (cursor-drag space, repeating backspace, held
     * punctuation), one fixed row high and never split, so the owner can wire it to the same handlers.
     * A mode of the view rather than a [Page]: there is nothing to navigate to or from.
     */
    fun useQuickRow() {
        quick = true
        geometryInputs = null
        rebuild(Page.LETTERS)
    }

    private fun quickRowPx(): Int = (QUICK_ROW_DP * density).toInt()

    /** Send, Search, Go, Done and Next wear the forest action fill on every Enter key; a plain new line does not. */
    private fun emphasizeEnter(): Boolean = enterKind != ImeActions.Kind.NEWLINE

    private fun buildRows() { rebuild(Page.LETTERS) }

    private fun layoutFor(page: Page): List<List<KeySpec>> = if (quick) QUICK_LAYOUT else when (page) {
        Page.LETTERS -> LAYOUT
        Page.NUMBERS -> NUMBERS_LAYOUT
        Page.SYMBOLS -> SYMBOLS_LAYOUT
        else -> numpadLayout(page)
    }

    private fun addRow(row: List<KeySpec>) {
        val spaceRow = row.any { it.key == Key.SPACE }
        val line = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // A fixed height per row keeps the rows evenly split; weight 0 on height is what
            // previously collapsed every row onto its own line. The space row is taller so the
            // bar is thick enough for a thumb that used to land on the comma or the period.
            val height = if (quick) quickRowPx() else if (spaceRow) (rowHeightPx * SPACE_ROW_SCALE).toInt() else rowHeightPx
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, height, ROW_HEIGHT_WEIGHT)
        }
        // Nine letters in a ten-column grid: half a key of space on each side, so a–l match q–p.
        val centeredNine = row.size == 9 && row.all { it.key == Key.CHARACTER }
        val letters = activePage == Page.LETTERS && !quick
        if (letters && centeredNine && !split) line.tag = EDGE_REACH
        fun addKey(spec: KeySpec, weight: Float = spec.weight) {
            if (spec.label.isEmpty()) {
                line.addView(gapView(), keyParams(weight))
                return
            }
            val symbol = if (letters && spec.key == Key.CHARACTER) HoldSymbols.symbolFor(spec.output) else null
            // The number row above QWERTY is drawn a step smaller so the letters lead the grid; the row keeps its height.
            val calm = letters && spec.key == Key.CHARACTER && spec.output.singleOrNull()?.isDigit() == true
            val cap = KeyCap(context, spec, keyColors, quick, activePage.isNumpad && !quick, symbol, calm)
            // Comma and period open a strip of marks on a hold. A letter's corner symbol already says so.
            cap.more = spec.key == Key.CHARACTER && !activePage.isNumpad && Punctuation.options(spec.output) != null
            cap.setOnClickListener { cancelTouch(); press(spec) }
            if (spec.key == Key.CHARACTER && spec.output.singleOrNull()?.isLetter() == true) {
                cap.setOnLongClickListener {
                    cancelTouch()
                    press(spec.copy(label = spec.output.uppercase(), output = spec.output.uppercase()))
                    true
                }
                androidx.core.view.ViewCompat.replaceAccessibilityAction(cap,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                    "Type uppercase ${spec.output.uppercase()}") { _, _ -> cap.performLongClick() }
                if (symbol != null) androidx.core.view.ViewCompat.addAccessibilityAction(cap, "Type $symbol") { _, _ ->
                    cancelTouch()
                    press(spec.copy(label = symbol, output = symbol))
                    true
                }
            }
            val params = keyParams(if (split) 0f else weight)
            if (split) params.width = (splitPitch * weight).toInt() - gapPx() * 2
            line.addView(cap, params)
        }
        if (split) {
            fun blank(pixels: Int) {
                if (pixels > 0) line.addView(gapView(), LayoutParams(pixels, LayoutParams.MATCH_PARENT))
            }
            val spaceIndex = row.indexOfFirst { it.key == Key.SPACE }
            val halves = if (spaceIndex >= 0) {
                (row.take(spaceIndex) + row[spaceIndex]) to (listOf(row[spaceIndex]) + row.drop(spaceIndex + 1))
            } else row.take((row.size + 1) / 2) to row.drop((row.size + 1) / 2)
            val spaceUnits = SPLIT_COLUMNS - maxOf(halves.first.size - 1, halves.second.size - 1)
            fun addHalf(half: List<KeySpec>, right: Boolean) {
                val used = half.sumOf { if (it.key == Key.SPACE) spaceUnits else 1 }
                val empty = (SPLIT_COLUMNS - used) * splitPitch
                if (right && spaceIndex < 0) blank(empty)
                half.forEach {
                    addKey(it, if (it.key == Key.SPACE) spaceUnits.toFloat() else 1f)
                    if (right && it.key == Key.SPACE) blank(empty)
                }
                if (!right) blank(empty)
            }
            blank(splitEdge)
            addHalf(halves.first, false)
            blank(splitGap)
            addHalf(halves.second, true)
            blank(splitEdge)
        } else {
            if (centeredNine) line.addView(gapView(), keyParams(0.5f))
            row.forEach { addKey(it) }
            if (centeredNine) line.addView(gapView(), keyParams(0.5f))
        }
        addView(line)
    }

    private fun gapView(): View = View(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun keyParams(weight: Float): LayoutParams {
        val gap = gapPx()
        return LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
            marginStart = gap
            marginEnd = gap
            topMargin = gap
            bottomMargin = gap
        }
    }

    /**
     * Dispatches a key with synchronous feedback. [startRepeat] belongs to the touch lifecycle:
     * an accessibility activation must not start a repeat that never stops.
     */
    private fun press(spec: KeySpec, touchAtNanos: Long = 0L): KeySpec {
        val hapticAtNanos = tapFeedback(touchAtNanos)
        if (spec.key == Key.SPACE) {
            if (touchAtNanos == 0L) onKey.onKey(spec)
            return spec
        }
        if (spec.key == Key.CHARACTER) {
            val dispatched = characterSpec(spec, touchAtNanos, hapticAtNanos)
            onKey.onKey(dispatched)
            if (dispatched.output.singleOrNull()?.isLetter() == true) consumeOneShot()
            return dispatched
        }
        val dispatched = spec.copy(touchAtNanos = touchAtNanos, hapticAtNanos = hapticAtNanos)
        onKey.onKey(dispatched)
        return dispatched
    }

    private fun characterSpec(spec: KeySpec, touchAtNanos: Long, hapticAtNanos: Long): KeySpec {
        val text = previewText(spec)
        return spec.copy(label = text, output = text, touchAtNanos = touchAtNanos, hapticAtNanos = hapticAtNanos)
    }

    private fun startRepeat(ownerId: Int) {
        if (repeatOwnerId != -1) return
        repeatOwnerId = ownerId
        repeating = true
        var next = 1
        var deadline = android.os.SystemClock.uptimeMillis() + BackspacePace.HOLD_MS
        val runnable = object : Runnable {
            override fun run() {
                if (!repeating || repeatRunnable !== this) return
                if (BuildConfig.DEBUG) KeyLatencyProbe.repeatDeadline(deadline, android.os.SystemClock.uptimeMillis())
                val allowed = backspaceRepeatGate()
                if (!repeating || repeatRunnable !== this) return
                if (allowed) {
                    val touched = if (BuildConfig.DEBUG) android.os.SystemClock.elapsedRealtimeNanos() else 0L
                    val feedback = tapFeedback(touched)
                    onKey.onKey(backspaceSpec(next).copy(touchAtNanos = touched, hapticAtNanos = feedback))
                    next += 1
                }
                if (!repeating || repeatRunnable !== this) return
                val interval = if (next <= 1) BackspacePace.LETTER_INTERVAL_MS else BackspacePace.delayUntil(next)
                val now = android.os.SystemClock.uptimeMillis()
                deadline += ((now - deadline).coerceAtLeast(0L) / interval + 1L) * interval
                handler.postAtTime(this, deadline)
            }
        }
        repeatRunnable = runnable
        handler.postAtTime(runnable, deadline)
    }

    private fun releaseRepeat(ownerId: Int) {
        if (ownerId == -1 || repeatOwnerId != ownerId) return
        stopRepeating()
        repeatOwnerId = -1
        onBackspaceReleased?.invoke()
    }

    /** Backspace held on a control beside the keys: one character now, and more until [releaseBackspace]. */
    fun holdBackspace() {
        press(backspaceSpec(0))
        startRepeat(OUTSIDE_THE_KEYS)
    }

    fun releaseBackspace() = releaseRepeat(OUTSIDE_THE_KEYS)

    private fun backspaceSpec(ordinal: Int) = KeySpec(
        Key.BACKSPACE, "", "", BACKSPACE_WEIGHT, R.drawable.odicto_ic_backspace, repeatOrdinal = ordinal,
    )

    private fun applyEnterFace() {
        for (index in 0 until childCount) {
            val line = getChildAt(index) as? LinearLayout ?: continue
            for (keyIndex in 0 until line.childCount) {
                val cap = line.getChildAt(keyIndex) as? KeyCap ?: continue
                if (cap.spec.key == Key.ENTER) {
                    cap.setActionLabel(enterLabel)
                    cap.setAccent(emphasizeEnter())
                    cap.more = enterNewLine
                    if (cap.newLineAction != View.NO_ID) androidx.core.view.ViewCompat.removeAccessibilityAction(cap, cap.newLineAction)
                    cap.newLineAction = if (!enterNewLine) View.NO_ID else androidx.core.view.ViewCompat.addAccessibilityAction(cap, "New line") { _, _ ->
                        cancelTouch()
                        press(cap.spec.copy(output = "\n"))
                        true
                    }
                }
            }
        }
    }

    private fun relabel() {
        for (index in 0 until childCount) {
            val line = getChildAt(index) as? LinearLayout ?: continue
            for (keyIndex in 0 until line.childCount) {
                val cap = line.getChildAt(keyIndex) as? KeyCap ?: continue
                val shifted = upperCase() && activePage == Page.LETTERS
                cap.applyShift(shifted)
                if (cap.spec.key == Key.SHIFT) cap.setShift(next = shifted && !capsLocked, locked = capsLocked)
                else cap.setAccent(cap.spec.key == Key.ENTER && emphasizeEnter())
            }
        }
    }

    /** The grid owns every touch: children are visuals only, so keys register on press. */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!BuildConfig.DEBUG) return handleTouch(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.CONTACT_RECEIVED)
        }
        val previous = touchEntryNanos
        val entry = android.os.SystemClock.elapsedRealtimeNanos()
        touchEntryNanos = entry
        KeyLatencyProbe.event(event.eventTime, entry, android.os.SystemClock.uptimeMillis())
        return try { handleTouch(event) } finally {
            KeyLatencyProbe.handler(entry, android.os.SystemClock.elapsedRealtimeNanos())
            touchEntryNanos = previous
        }
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val touched = touchEntryNanos
                requestUnbufferedDispatch(event)
                cancelTouch(false)
                primaryId = event.getPointerId(0)
                pressAt(event.x, event.y, primary = true, touchAtNanos = touched)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger means tapping. A glide in progress ends here, before the new key, so
                // the word lands first; a touch that had not yet become a glide stays a tapped letter.
                if (gliding) {
                    finishGlide()
                    releaseActive()
                } else resetGlide()
                val owner = primaryId
                val stripOpen = hold != null
                abandonHold()
                abandonPunctuation()
                commitPendingLetter()
                // A waiting action follows the rule of a release: its finger is still on the key, and no open
                // strip had taken the decision. Otherwise the second finger sends nothing for it.
                val first = event.findPointerIndex(owner)
                if (stripOpen || first < 0) pendingEnter = null else commitPendingEnter(event.getX(first), event.getY(first))
                flushPendingSpace()
                if (owner != -1 && primaryId != owner) return true
                val touched = touchEntryNanos
                requestUnbufferedDispatch(event)
                val index = event.actionIndex
                if (primaryId == -1) {
                    primaryId = event.getPointerId(index)
                    pressAt(event.getX(index), event.getY(index), primary = true, touchAtNanos = touched)
                } else if (secondaryId == -1) {
                    clearSecondary()
                    secondaryId = event.getPointerId(index)
                    pressAt(event.getX(index), event.getY(index), primary = false, touchAtNanos = touched)
                } else KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.EXTRA_CONTACT)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (secondaryCell?.spec?.key == Key.BACKSPACE) {
                    val index = event.findPointerIndex(secondaryId)
                    if (index < 0 || cellAt(event.getX(index), event.getY(index))?.cap !== secondaryCell?.cap) clearSecondary()
                }
                val pointer = event.findPointerIndex(primaryId)
                if (pointer < 0) return true
                if (glideArmed && trackGlide(event, pointer)) return true
                trackHold(event.getX(pointer), event.getY(pointer))
                if (punctual != null) {
                    trackPunctuation(event)
                    return true
                }
                val gesture = spaceGesture
                if (gesture != null) {
                    val wasArmed = gesture.armed
                    val action = gesture.move(event.getX(pointer), event.getY(pointer))
                    if (!dragAllowed()) {
                        if (gesture.armed) gesture.cancel()
                        clearSpaceHold()
                        return true
                    }
                    if (!wasArmed && gesture.armed) cursorFeedback()
                    if (action != null) {
                        when (action) {
                            is SpaceGesture.Action.Cursor -> dragListener?.invoke(action.steps, 0)
                            is SpaceGesture.Action.Line -> dragListener?.invoke(0, action.steps)
                            else -> Unit
                        }
                    }
                    return true
                }
                // A short tap wobbles. That must not cancel the letter. Only a held backspace
                // stops when the finger has actually moved onto another key.
                if (activeCell?.spec?.key == Key.BACKSPACE) {
                    val index = event.findPointerIndex(primaryId).coerceAtLeast(0)
                    val cell = cellAt(event.getX(index), event.getY(index))
                    if (cell?.cap !== activeCell?.cap) releaseActive()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                if (id == secondaryId) clearSecondary()
                else if (id == primaryId) releasePrimary(event)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (event.getPointerId(event.actionIndex) == primaryId) releasePrimary(event)
                cancelTouch(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (primaryId != -1 || secondaryId != -1) KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.PLATFORM_CANCEL)
                cancelTouch(false)
                return true
            }
        }
        return true
    }

    private fun pressAt(x: Float, y: Float, primary: Boolean, touchAtNanos: Long) {
        val cell = cellAt(x, y)
        if (cell == null) {
            if (BuildConfig.DEBUG) {
                val margin = gapPx()
                val inMargin = cells.any {
                    val row = it.cap.parent as View
                    x >= it.cap.left + row.left - margin && x < it.cap.right + row.left + margin &&
                        y >= it.cap.top + row.top - margin && y < it.cap.bottom + row.top + margin
                }
                KeyLatencyProbe.outcome(if (inMargin) KeyLatencyProbe.Outcome.KEY_MARGIN_MISS else KeyLatencyProbe.Outcome.STRUCTURAL_MISS)
            }
            return
        }
        if (BuildConfig.DEBUG) {
            KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.KEY_CONTACT)
            val row = cell.cap.parent as View
            if (x < cell.cap.left + row.left || x >= cell.cap.right + row.left ||
                y < cell.cap.top + row.top || y >= cell.cap.bottom + row.top) {
                KeyLatencyProbe.outcome(KeyLatencyProbe.Outcome.MARGIN_RECOVERED)
            }
            KeyLatencyProbe.hit(touchAtNanos, android.os.SystemClock.elapsedRealtimeNanos())
        }
        if (cell.spec.key == Key.SHIFT) shiftId = if (primary) primaryId else secondaryId
        if (!primary) {
            secondaryCell = cell
            cell.cap.setPressedVisual(true)
            if (cell.spec.key == Key.BACKSPACE) startRepeat(secondaryId)
            if (cell.spec.key == Key.SPACE) {
                tapFeedback()
                onKey.onKey(KeySpec(Key.SPACE, "Space", " ", SPACE_WEIGHT))
            } else {
                press(cell.spec, touchAtNanos)
            }
            return
        }
        activeCell = cell
        cell.cap.setPressedVisual(true)
        if (cell.spec.key == Key.SPACE) {
            tapFeedback()
            val gesture = SpaceGesture((4f * density).toInt().coerceAtLeast(1), 1,
                (8f * density).toInt().coerceAtLeast(1))
            spaceGesture = gesture.also { it.down(x, y) }
            spaceHold = Runnable {
                if (spaceGesture === gesture && dragAllowed() && gesture.hold()) cursorFeedback()
            }.also { handler.postDelayed(it, 250L) }
            return
        }
        if (cell.spec.key == Key.ENTER && enterNewLine) {
            // The action waits for the release: a hold turns it into a new line, and a slide off the key drops it.
            tapFeedback(touchAtNanos)
            pendingEnter = cell
            armEnterHold(cell, x)
            return
        }
        val submitOnRelease = if (cell.cap.hint != null) deferLetter?.invoke() else null
        if (submitOnRelease != null) {
            val letter = characterSpec(cell.spec, touchAtNanos, tapFeedback(touchAtNanos))
            pendingLetter = PendingLetter(letter, submitOnRelease)
            revealPreview(cell, letter.output)
            armHold(cell, x, letter)
            armGlide(cell, x, y, letter, typed = false)
            return
        }
        if (cell.spec.key == Key.BACKSPACE) startRepeat(primaryId)
        val capsAtPress = capsLocked
        val dispatched = press(cell.spec, touchAtNanos)
        if (activeCell !== cell) return
        armGlide(cell, x, y, dispatched, typed = true, capsLock = capsAtPress)
        revealPreview(cell, dispatched.output)
        if (cell.spec.key != Key.BACKSPACE) {
            armPunctuation(cell, x, y)
            if (cell.cap.hint != null && holdCapture != null) armHold(cell, x, dispatched)
        }
    }

    /**
     * Records a letter touch that may become a glide. Only a primary finger on a letter of the
     * letters page, with glide on; never in the quick row.
     */
    private fun armGlide(cell: Cell, x: Float, y: Float, anchor: KeySpec, typed: Boolean, capsLock: Boolean = capsLocked) {
        resetGlide()
        if (!glideEnabled || quick || activePage != Page.LETTERS || secondaryId != -1) return
        val letter = cell.spec.output.singleOrNull() ?: return
        if (cell.spec.key != Key.CHARACTER || letter !in 'a'..'z') return
        glideArmed = true
        glideStart = cell
        glideAnchor = anchor
        glideAnchorTyped = typed
        glideCapsLock = capsLock
        glideTrail.start(x, y, android.os.SystemClock.uptimeMillis())
    }

    /**
     * Follows an armed touch. Returns true once it is a glide, when the move belongs to the trail
     * alone. Before that the touch is an ordinary key press and the move goes on to the hold.
     */
    private fun trackGlide(event: MotionEvent, pointer: Int): Boolean {
        // An open hold strip means the finger is choosing a symbol, and a second finger means tapping.
        if (!glideEnabled || hold != null || secondaryId != -1) {
            resetGlide()
            return false
        }
        for (h in 0 until event.historySize) {
            glideTrail.add(event.getHistoricalX(pointer, h), event.getHistoricalY(pointer, h), event.getHistoricalEventTime(h))
        }
        val x = event.getX(pointer)
        val y = event.getY(pointer)
        glideTrail.add(x, y, event.eventTime)
        if (!gliding) {
            val start = glideStart ?: return false
            val keyWidth = start.face.width().toFloat().coerceAtLeast(1f)
            val reach = glideTrail.reach
            val onOtherLetter = cellAt(x, y)?.let { it !== start && it.spec.key == Key.CHARACTER &&
                it.spec.output.singleOrNull() in 'a'..'z' } == true
            if (reach < GLIDE_START_KEYS * keyWidth && !(onOtherLetter && reach >= GLIDE_CROSS_KEYS * keyWidth)) return false
            startGlide()
        }
        invalidate()
        return true
    }

    private fun startGlide() {
        gliding = true
        abandonHold()
        abandonPunctuation()
        clearPreview()
        // A letter still waiting for its release is never typed: the glided word takes its place.
        pendingLetter = null
        activeCell?.cap?.setPressedVisual(false)
    }

    /** Hands the path to the owner. The geometry is the measured key centres of this layout. */
    private fun finishGlide() {
        val geometry = glideGeometry()
        val gesture = if (geometry != null && glideTrail.count >= 2) GlideGesture(glideTrail.normalized(geometry.second),
            geometry.first, glideAnchor, glideAnchorTyped, glideCapsLock) else null
        resetGlide()
        if (gesture != null) onGlide?.invoke(gesture)
    }

    private fun resetGlide() {
        val wasGliding = gliding
        glideArmed = false
        gliding = false
        glideStart = null
        glideAnchor = null
        glideAnchorTyped = false
        glideCapsLock = false
        glideTrail.clear()
        if (wasGliding) invalidate()
    }

    /** The letter key centres and the key pitch (Q to W), in pixels, for the current layout. */
    private fun glideGeometry(): Pair<GlideDecoder.Layout, Float>? {
        glideGeometry?.let { return it }
        val centers = HashMap<Char, Pair<Float, Float>>(32)
        for (cell in cells) {
            val letter = cell.spec.output.singleOrNull() ?: continue
            if (cell.spec.key == Key.CHARACTER && letter in 'a'..'z') centers[letter] = cell.face.exactCenterX() to cell.face.exactCenterY()
        }
        val q = centers['q'] ?: return null
        val w = centers['w'] ?: return null
        val unit = abs(w.first - q.first)
        val layout = GlideDecoder.Layout.fromPixels(centers, unit) ?: return null
        return (layout to unit).also { glideGeometry = it }
    }

    private fun commitPendingLetter(choice: String? = null) {
        val pending = pendingLetter ?: return
        pendingLetter = null
        val spec = pending.spec
        pending.submit(if (choice == null) spec else spec.copy(label = choice, output = choice))
        consumeOneShot()
    }

    /**
     * A second finger means typing, not a cursor drag. The pending space goes in first, so two thumbs
     * that overlap ("a", space down, "b" down, space up) still type in the order they landed.
     */
    private fun flushPendingSpace() {
        val gesture = spaceGesture ?: return
        if (gesture.armed) return
        spaceGesture = null
        clearSpaceHold()
        if (gesture.up() == SpaceGesture.Action.Tap) onKey.onKey(KeySpec(Key.SPACE, "Space", " ", SPACE_WEIGHT))
    }

    private fun cursorFeedback() {
        tapFeedback()
        activeCell?.cap?.setAccent(true)
        announceForAccessibility("Cursor control")
    }

    private fun clearSpaceHold() {
        spaceHold?.let { handler.removeCallbacks(it) }
        spaceHold = null
    }

    /**
     * A held letter offers its symbol under the finger and, for a small letter, its capital one
     * cell away. The popup uses the actual contact even when it is near the end of a wide key.
     */
    private fun armHold(cell: Cell, x: Float, letter: KeySpec) {
        holdX = x
        holdBounds = cell.rect
        val show = object : Runnable {
            override fun run() {
                if (activeCell !== cell || holdShow !== this) return
                holdShow = null
                holdBounds = null
                val accept: (String) -> Unit = if (pendingLetter?.spec === letter) {
                    { commitPendingLetter(it) }
                } else {
                    val replace = holdCapture?.invoke(letter) ?: return
                    { replace(it) }
                }
                openHold(cell, HoldSymbols.choices(letter.output), accept = accept)
            }
        }
        holdShow = show
        handler.postDelayed(show, HOLD_MS)
    }

    /**
     * An action key that offers a new line: the strip opens with the new line under the finger and the action one
     * cell away, so a press that only lasted long can still slide to the action. Off the strip, nothing is sent.
     */
    private fun armEnterHold(cell: Cell, x: Float) {
        holdX = x
        holdBounds = cell.rect
        val show = object : Runnable {
            override fun run() {
                if (activeCell !== cell || holdShow !== this || pendingEnter !== cell) return
                holdShow = null
                holdBounds = null
                val action = enterLabel ?: enterKind.label ?: return
                openHold(cell, listOf(NEW_LINE, action), ENTER_CELL_DP * density) { choice ->
                    onKey.onKey(if (choice == NEW_LINE) cell.spec.copy(output = "\n") else cell.spec)
                }
            }
        }
        holdShow = show
        handler.postDelayed(show, HOLD_MS)
    }

    /** Sends a waiting action. After a release it needs the finger still on its key, as any button does. */
    private fun commitPendingEnter(x: Float = Float.NaN, y: Float = Float.NaN) {
        val cell = pendingEnter ?: return
        pendingEnter = null
        if (!x.isNaN() && (x < cell.rect.left || x >= cell.rect.right || y < cell.rect.top || y >= cell.rect.bottom)) return
        onKey.onKey(cell.spec)
    }

    private fun openHold(cell: Cell, choices: List<String>, cellPx: Float = punctCellPx(), accept: (String) -> Unit) {
        val margin = 2f * density
        val stripWidth = cellPx * choices.size
        val roomOnRight = width - margin - holdX
        val home = if (choices.size == 2 && roomOnRight < cellPx * 1.5f && holdX - margin > roomOnRight) 1 else 0
        val left = (holdX - cellPx * (home + 0.5f)).coerceIn(margin, (width - stripWidth - margin).coerceAtLeast(margin))
        val active = HoldChoice(HoldSymbols.arrange(choices, home), cell.face, left, home, cellPx, accept)
        hold = active
        clearPreview()
        tapFeedback()
        announceForAccessibility("Hold choices")
        invalidate()
    }

    private fun trackHold(x: Float, y: Float) {
        val pending = holdBounds
        if (pending != null) {
            if (x < pending.left || x >= pending.right || y < pending.top || y >= pending.bottom) abandonHold()
            else holdX = x
            return
        }
        val active = hold ?: return
        val cellPx = active.cellPx
        // Half a cell of grace on each side and the whole key below: a thumb that rolls stays on its
        // choice. Farther than that selects nothing, and the release keeps the letter already typed.
        val grace = punctCellPx() / 2f
        val inside = x >= active.left - grace && x < active.left + cellPx * active.options.size + grace &&
            y >= holdTop(active) - grace * 2f && y < active.anchor.bottom + active.anchor.height() / 2f
        val next = if (inside) Punctuation.indexFromLeft(active.options.size, active.left, x, cellPx) else -1
        if (next == active.index) return
        active.index = next
        if (next >= 0) tapFeedback()
        invalidate()
    }

    private fun abandonHold() {
        holdShow?.let { handler.removeCallbacks(it) }
        holdShow = null
        holdBounds = null
        if (hold == null) return
        hold = null
        invalidate()
    }

    private fun holdHeight(): Float = punctCellPx() * 1.25f

    private fun holdTop(strip: HoldChoice): Float = (strip.anchor.top - holdHeight() - 4f * density).coerceAtLeast(2f * density)

    private fun releasePrimary(event: MotionEvent) {
        if (event.flags and MotionEvent.FLAG_CANCELED != 0) {
            resetGlide()
            spaceGesture = null
            releaseActive()
            primaryId = -1
            return
        }
        if (gliding) {
            glideTrail.add(event.getX(event.actionIndex), event.getY(event.actionIndex), event.eventTime)
            finishGlide()
            releaseActive()
            primaryId = -1
            return
        }
        resetGlide()
        trackHold(event.getX(event.actionIndex), event.getY(event.actionIndex))
        val strip = hold
        val chosen = strip?.takeIf { it.index >= 0 }
        abandonHold()
        chosen?.let { it.accept(it.options[it.index]) }
        // An open strip decided for the action key; without one, the release on the key is the action.
        if (strip != null) pendingEnter = null else commitPendingEnter(event.getX(event.actionIndex), event.getY(event.actionIndex))
        commitPendingLetter()
        finishPunctuation()
        commitSpaceIfTap()
        releaseActive()
        primaryId = -1
    }

    private fun clearSecondary() {
        val cell = secondaryCell
        secondaryCell = null
        if (cell?.cap !== activeCell?.cap) cell?.cap?.setPressedVisual(false)
        releaseRepeat(secondaryId)
        releaseShift(secondaryId)
        secondaryId = -1
    }

    private fun previewText(spec: KeySpec): String {
        if (spec.key != Key.CHARACTER) return spec.label
        val letter = spec.output.length == 1 && spec.output[0].isLetter()
        return if (letter && upperCase() && activePage == Page.LETTERS) spec.output.uppercase() else spec.output
    }

    /**
     * Paints the pressed character inside this view. A separate popup was clipped by the IME window,
     * so only a key whose bubble happened to land on the toolbar (Q) ever showed, and a later swap
     * turned that bubble into a different symbol.
     */
    private fun revealPreview(cell: Cell, text: String) {
        if (text.isEmpty() || cell.spec.key != Key.CHARACTER) {
            clearPreview()
            return
        }
        magnifierText = text
        magnifierAnchor = Rect(cell.face)
        bubbleText.typeface = typefaceFor(context)
        bubbleText.textSize = (GLYPH_SP[keys.keySize] ?: 17.6f) * density * PREVIEW_TEXT_FACTOR
        invalidate()
    }

    /**
     * Comma and period insert on touch-down, same as every other key. Holding, or a slide away from
     * where the finger landed, opens the neighbours with the first mark chosen. Another mark needs a
     * deliberate move ([Punctuation.Strip.index]). Releasing replaces the mark just inserted.
     */
    private fun armPunctuation(cell: Cell, x: Float, y: Float) {
        if (activePage.isNumpad) return
        if (Punctuation.options(cell.spec.output) == null) return
        val active = ActivePunct(Rect(cell.face), cell.spec.output, x, y)
        punctual = active
        val show = Runnable { if (punctual === active) openPunctuation(active, active.fingerX) }
        punctualShow = show
        handler.postDelayed(show, PUNCT_SHOW_MS)
    }

    /** Opens the strip with its first mark over [originX]. The tick says the comma is now that mark. */
    private fun openPunctuation(active: ActivePunct, originX: Float) {
        if (active.strip != null) return
        val strip = Punctuation.open(active.inserted, originX, width.toFloat(), punctCellPx(), 2f * density) ?: return
        active.strip = strip
        active.index = strip.home
        clearPreview()
        tapFeedback()
        invalidate()
    }

    private fun trackPunctuation(event: MotionEvent) {
        val active = punctual ?: return
        val pointer = event.findPointerIndex(primaryId).coerceAtLeast(0)
        val x = event.getX(pointer)
        val y = event.getY(pointer)
        active.fingerX = x
        if (active.strip == null) {
            // A fast tap always drifts a few pixels. Only a deliberate slide opens the strip, and it is
            // measured from where the finger landed: measured from the middle of the key, a tap near
            // the key's edge was already most of a slide.
            val slide = PUNCT_SLIDE_DP * density
            when {
                // A sideways slide already says how far to go.
                abs(x - active.downX) > slide -> openPunctuation(active, active.downX)
                active.downY - y > slide -> openPunctuation(active, x)
                else -> return
            }
        }
        val strip = active.strip ?: return
        val next = strip.index(x, active.index)
        if (next == active.index) return
        active.index = next
        tapFeedback()
        invalidate()
    }

    private fun finishPunctuation() {
        val active = punctual ?: return
        punctual = null
        clearPunctualShow()
        val strip = active.strip ?: return
        val chosen = strip.options[active.index]
        if (chosen == active.inserted) return
        onKey.onKey(backspaceSpec(0))
        onKey.onKey(KeySpec(Key.CHARACTER, chosen, chosen, 1f))
    }

    internal fun abandonPunctuation() {
        punctual = null
        clearPunctualShow()
    }

    private fun clearPunctualShow() {
        punctualShow?.let { handler.removeCallbacks(it) }
        punctualShow = null
    }

    private fun punctCellPx(): Float = PUNCT_CELL_DP * density

    private fun clearPreview() {
        if (magnifierText == null && magnifierAnchor == null) return
        magnifierText = null
        magnifierAnchor = null
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (gliding) {
            val density = this.density
            val fading = glideTrail.draw(canvas, glidePaint, android.os.SystemClock.uptimeMillis(),
                GLIDE_HEAD_DP * density, GLIDE_TAIL_DP * density, GLIDE_FADE_MS)
            if (fading) postInvalidateOnAnimation()
            return
        }
        val choices = hold
        if (choices != null) {
            drawHold(canvas, choices)
            return
        }
        val marks = punctual
        val strip = marks?.strip
        if (marks != null && strip != null) {
            drawPunctuation(canvas, strip, marks.index)
            return
        }
        val text = magnifierText ?: return
        val anchor = magnifierAnchor ?: return
        val density = this.density
        bubbleText.textSize = (GLYPH_SP[keys.keySize] ?: 17.6f) * density * PREVIEW_TEXT_FACTOR
        val bubbleW = (anchor.width() * PREVIEW_WIDTH_FACTOR).coerceAtLeast(PREVIEW_MIN_DP * density)
        val bubbleH = anchor.height() * PREVIEW_HEIGHT_FACTOR
        var top = anchor.top - bubbleH + 4f * density
        // The top row has no keys above it. Sit the bubble on the key so it stays inside the IME.
        if (top < 2f * density) top = anchor.top + 2f * density
        if (top + bubbleH > height - 2f * density) top = (height - bubbleH - 2f * density).coerceAtLeast(0f)
        var left = anchor.centerX() - bubbleW / 2f
        val maxLeft = (width - bubbleW - 2f * density).coerceAtLeast(2f * density)
        left = left.coerceIn(2f * density, maxLeft)
        val radius = 10f * density
        canvas.drawRoundRect(left + density, top + density, left + bubbleW + density, top + bubbleH + density, radius, radius, bubbleShade)
        canvas.drawRoundRect(left, top, left + bubbleW, top + bubbleH, radius, radius, bubbleFill)
        val edge = bubbleEdge.strokeWidth / 2f
        canvas.drawRoundRect(left + edge, top + edge, left + bubbleW - edge, top + bubbleH - edge, radius - edge, radius - edge, bubbleEdge)
        val baseline = top + bubbleH / 2f - (bubbleText.descent() + bubbleText.ascent()) / 2f
        canvas.drawText(text, left + bubbleW / 2f, baseline, bubbleText)
    }

    /** An opaque pop-over above the held key: the selected choice on jade, the other in plain ink. */
    private fun drawHold(canvas: Canvas, strip: HoldChoice) {
        val density = this.density
        val cell = strip.cellPx
        val width = cell * strip.options.size
        val height = holdHeight()
        val left = strip.left
        val top = holdTop(strip)
        drawPop(canvas, left, top, width, height, cell, strip.index)
        bubbleText.typeface = typefaceFor(context)
        bubbleText.textSize = (GLYPH_SP[keys.keySize] ?: 17.6f) * density * 1.1f
        val baseline = top + height / 2f - (bubbleText.descent() + bubbleText.ascent()) / 2f
        val ink = bubbleText.color
        val size = bubbleText.textSize
        strip.options.forEachIndexed { index, choice ->
            if (index == strip.index) bubbleText.color = keyColors.onAccent
            val cx = left + cell * index + cell / 2f
            if (choice == NEW_LINE) {
                // The same arrow the key wears when it is a plain Enter.
                val half = height * 0.24f
                newLineIcon?.let {
                    it.setBounds((cx - half).toInt(), (top + height / 2f - half).toInt(), (cx + half).toInt(), (top + height / 2f + half).toInt())
                    it.setTint(bubbleText.color)
                    it.draw(canvas)
                }
            } else {
                // A word (Done, Search) is drawn to fit its cell.
                val room = cell - 10f * density
                val wide = bubbleText.measureText(choice)
                if (wide > room) bubbleText.textSize = size * room / wide
                val line = top + height / 2f - (bubbleText.descent() + bubbleText.ascent()) / 2f
                canvas.drawText(choice, cx, if (bubbleText.textSize == size) baseline else line, bubbleText)
                bubbleText.textSize = size
            }
            bubbleText.color = ink
        }
    }

    private val newLineIcon: Drawable? by lazy { ContextCompat.getDrawable(context, R.drawable.odicto_ic_enter)?.mutate() }

    /**
     * The one look of every strip a hold opens (a letter's symbol, the marks behind the comma, the new line behind
     * an action key): an opaque card with a soft shade and a hairline edge, so the keys under it do not show
     * through, and the brand jade on the cell a release would take.
     */
    private fun drawPop(canvas: Canvas, left: Float, top: Float, width: Float, height: Float, cell: Float, chosen: Int) {
        val density = this.density
        val radius = 12f * density
        canvas.drawRoundRect(left + density, top + density, left + width + density, top + height + density, radius, radius, bubbleShade)
        canvas.drawRoundRect(left, top, left + width, top + height, radius, radius, popFill)
        canvas.drawRoundRect(left + 0.5f * density, top + 0.5f * density, left + width - 0.5f * density,
            top + height - 0.5f * density, radius, radius, popEdge)
        if (chosen < 0) return
        val selectedLeft = left + cell * chosen
        canvas.drawRoundRect(selectedLeft + 3f * density, top + 3f * density, selectedLeft + cell - 3f * density,
            top + height - 3f * density, radius - 3f * density, radius - 3f * density, popSelected)
    }

    private fun drawPunctuation(canvas: Canvas, strip: Punctuation.Strip, chosen: Int) {
        val density = this.density
        val cell = strip.cellPx
        val width = cell * strip.options.size
        // Nothing sits above the quick row, so its strip lies on the row itself, at the row's own height.
        // The grid's strip floats above its key.
        val height = if (quick) this.height - 4f * density else holdHeight()
        val left = strip.left
        val anchor = punctual?.anchor ?: return
        var top = anchor.top - height - 4f * density
        if (quick) top = 2f * density else if (top < 2f * density) top = 2f * density
        drawPop(canvas, left, top, width, height, cell, chosen)
        bubbleText.typeface = typefaceFor(context)
        bubbleText.textSize = (GLYPH_SP[keys.keySize] ?: 17.6f) * density * 1.1f
        val baseline = top + height / 2f - (bubbleText.descent() + bubbleText.ascent()) / 2f
        val ink = bubbleText.color
        strip.options.forEachIndexed { index, symbol ->
            if (index == chosen) bubbleText.color = keyColors.onAccent
            canvas.drawText(symbol, left + cell * index + cell / 2f, baseline, bubbleText)
            bubbleText.color = ink
        }
    }

    private fun commitSpaceIfTap() {
        val gesture = spaceGesture ?: return
        spaceGesture = null
        if (gesture.up() == SpaceGesture.Action.Tap) {
            onKey.onKey(KeySpec(Key.SPACE, "Space", " ", SPACE_WEIGHT))
        }
    }

    private fun releaseActive() {
        clearSpaceHold()
        abandonHold()
        pendingLetter = null
        pendingEnter = null
        if (activeCell?.spec?.key == Key.SPACE) activeCell?.cap?.setAccent(false)
        abandonPunctuation()
        clearPreview()
        val cell = activeCell
        activeCell = null
        if (cell?.cap !== secondaryCell?.cap) cell?.cap?.setPressedVisual(false)
        releaseRepeat(primaryId)
        releaseShift(primaryId)
    }

    private fun gapPx(): Int = (keyGapDp() * density).toInt().coerceAtLeast(1)

    private fun cellAt(x: Float, y: Float): Cell? = cells.firstOrNull {
        x >= it.rect.left && x < it.rect.right && y >= it.rect.top && y < it.rect.bottom
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val inputs = GeometryInputs(available, paddingLeft, paddingTop, paddingRight, paddingBottom, density, resources.configuration.orientation)
        if (inputs != geometryInputs) {
            geometryInputs = inputs
            val content = (available - paddingLeft - paddingRight).coerceAtLeast(0)
            val landscape = inputs.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val budget = if (landscape) content / density - SPLIT_PITCH_BUDGET * MIN_SPLIT_PITCH_DP
                else content / density - PORTRAIT_UNSPLIT_DP
            val gapDp = budget.coerceIn(0f, if (landscape) SPLIT_GAP_DP else PORTRAIT_GAP_DP)
                .let { if (it < MIN_SPLIT_GAP_DP) 0f else it }
            split = gapDp > 0f && !quick && !activePage.isNumpad
            val gap = if (split) (gapDp * density).toInt() else 0
            splitEdge = if (split) (content - gap) / SPLIT_PITCH_BUDGET else 0
            splitPitch = (content - gap - splitEdge * 2) / (SPLIT_COLUMNS * 2)
            val remainder = content - gap - splitEdge * 2 - splitPitch * SPLIT_COLUMNS * 2
            splitEdge += remainder / 2
            splitGap = gap + remainder % 2
            rebuild(activePage)
        }
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0)
        rowHeights(limit).forEachIndexed { index, rowHeight ->
            val row = getChildAt(index)
            if (row.layoutParams.height != rowHeight) row.layoutParams = row.layoutParams.apply { height = rowHeight }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * The height of every row within [limit] pixels. A window measures its keyboard several times for one layout,
     * each time with what the pass before gave, so the same rows must come out again: they add up in whole pixels,
     * and the spacebar takes what is left over when they do not fit.
     */
    private fun rowHeights(limit: Int): List<Int> {
        if (quick) return List(childCount) { quickRowPx() }
        val above = childCount - 1
        val numpad = activePage.isNumpad
        val row = if (numpad) (rowHeightPx * NUMPAD_ROW_SCALE).toInt() else rowHeightPx
        val last = if (numpad) row else (rowHeightPx * SPACE_ROW_SCALE).toInt()
        if (row * above + last <= limit) return List(childCount) { if (it == above) last else row }
        val tight = (limit / (above + if (numpad) 1f else SPACE_ROW_SCALE)).toInt()
        return List(childCount) { if (it == above && !numpad) limit - tight * above else tight }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        cancelTouch()
        geometryInputs = null
        super.onConfigurationChanged(newConfig)
        requestLayout()
    }

    private val density get() = resources.displayMetrics.density

    /** Key height and glyph scale follow the user's size preference, re-read whenever it changes. */
    private val keys get() = VoicePreferences.state.value.keys
    private val rowHeightPx get() = ((KEY_HEIGHT_DP[keys.keySize] ?: 48f) * density).toInt()

    /**
     * Standard weight-based measurement, with one addition: each key rectangle is recorded here so
     * the touch handler knows which pixels belong to which key. Row coordinates are relative to the
     * row, so the row's own offset is added to put every rectangle in the grid's coordinate space.
     */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // Only the size that is really laid out counts: a measuring pass on the way to it moves no key.
        if (geometryHeight != bottom - top) {
            cancelTouch()
            geometryHeight = bottom - top
        }
        super.onLayout(changed, left, top, right, bottom)
        // Fewer keys on the bottom row means less margin, so the same weight draws wider than
        // backspace. Pin enter to backspace's width and give the difference to the spacebar.
        // 123 and comma keep the widths they already have.
        if (alignEnterWithBackspace()) {
            measure(
                MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY),
            )
            super.onLayout(changed, left, top, right, bottom)
        }
        cells.clear()
        glideGeometry = null
        val touchInset = 2 - VoicePreferences.toleranceOf(VoicePreferences.state.value)
        val insetPx = if (touchInset == 0) 0 else (touchInset * density).toInt().coerceAtLeast(1)
        val expansion = (gapPx() - insetPx).coerceAtLeast(0)
        for (row in 0 until childCount) {
            val line = getChildAt(row) as? LinearLayout ?: continue
            val first = cells.size
            for (column in 0 until line.childCount) {
                val cap = line.getChildAt(column) as? KeyCap ?: continue
                val face = Rect(cap.left + line.left, cap.top + line.top, cap.right + line.left, cap.bottom + line.top)
                val touch = Rect(face).apply { inset(-expansion, -expansion) }
                cells += Cell(touch, face, cap.spec, cap)
            }
            // Forgiving only: the half-key slots beside A and L belong to A and L, so a thumb that
            // lands short of the row's end still types. Bounded by the row; nothing overlaps.
            if (insetPx == 0 && line.tag === EDGE_REACH && cells.size > first) {
                val rowCells = cells.subList(first, cells.size)
                rowCells.minBy { it.rect.left }.rect.left = line.left
                rowCells.maxBy { it.rect.right }.rect.right = line.right
            }
        }
    }

    private fun alignEnterWithBackspace(): Boolean {
        if (split || enterMatched) return false
        val backspace = findCap(Key.BACKSPACE) ?: return false
        val enter = findCap(Key.ENTER) ?: return false
        val enterRow = enter.parent as? LinearLayout ?: return false
        val space = (0 until enterRow.childCount).mapNotNull { enterRow.getChildAt(it) as? KeyCap }
            .lastOrNull { it.spec.key == Key.SPACE } ?: return false
        val delta = enter.width - backspace.width
        enterMatched = true
        if (backspace.width <= 0 || delta == 0) return false
        val row = enter.parent as? LinearLayout ?: return false
        for (index in 0 until row.childCount) {
            val cap = row.getChildAt(index) as? KeyCap ?: continue
            val width = when (cap.spec.key) {
                Key.ENTER -> backspace.width
                Key.SPACE -> if (cap === space) cap.width + delta else cap.width
                else -> cap.width
            }
            val params = cap.layoutParams as LayoutParams
            params.width = width.coerceAtLeast(1)
            params.weight = 0f
            cap.layoutParams = params
        }
        return true
    }

    private fun findCap(key: Key): KeyCap? {
        for (row in 0 until childCount) {
            val line = getChildAt(row) as? LinearLayout ?: continue
            for (column in 0 until line.childCount) {
                val cap = line.getChildAt(column) as? KeyCap ?: continue
                if (cap.spec.key == key) return cap
            }
        }
        return null
    }

    /** [rect] is where a touch counts as this key; [face] is where the key is drawn, for anything shown above it. */
    private class Cell(val rect: Rect, val face: Rect, val spec: KeySpec, val cap: KeyCap)

    private class PendingLetter(val spec: KeySpec, val submit: (KeySpec) -> Unit)

    /** [index] is the selected cell, or -1 while the finger is off the strip. */
    private class HoldChoice(
        val options: List<String>,
        val anchor: Rect,
        val left: Float,
        var index: Int,
        val cellPx: Float,
        val accept: (String) -> Unit,
    )

    /** A touch on comma or period. [strip] is null until the strip opens; [index] is its chosen cell. */
    private class ActivePunct(val anchor: Rect, val inserted: String, val downX: Float, val downY: Float) {
        var fingerX = downX
        var strip: Punctuation.Strip? = null
        var index = 0
    }

    /** The keys' colours, read once from the day or night palette of the context the keyboard was built with. */
    private class KeyColors(context: Context) {
        val normal = context.getColor(R.color.odicto_key_normal)
        val function = context.getColor(R.color.odicto_key_function)
        val pressed = context.getColor(R.color.odicto_key_pressed)
        val accent = context.getColor(R.color.odicto_key_accent)
        val onAccent = context.getColor(R.color.odicto_on_accent)
        val disabled = context.getColor(R.color.odicto_key_disabled)
        val label = context.getColor(R.color.odicto_key_label)
        val labelDisabled = context.getColor(R.color.odicto_key_label_disabled)
        val spaceTick = context.getColor(R.color.odicto_space_tick)
        val spaceCue = context.getColor(R.color.odicto_space_cue)
        val hint = context.getColor(R.color.odicto_key_hint)
        val armed = context.getColor(R.color.odicto_accent)
        /** The underside lip of each key family, and the faint top rim glint (transparent in the light theme). */
        val shadow = context.getColor(R.color.odicto_key_shadow)
        val functionShadow = context.getColor(R.color.odicto_key_function_shadow)
        val accentShadow = context.getColor(R.color.odicto_key_accent_shadow)
        val highlight = context.getColor(R.color.odicto_key_highlight)
    }

    /** [hint] is the symbol this key types when held, drawn small in its corner. */
    private class KeyCap(
        context: Context,
        val spec: KeySpec,
        private val colors: KeyColors,
        private val quick: Boolean = false,
        private val numpad: Boolean = false,
        val hint: String? = null,
        /** A number-row digit on the letters page: drawn at [CALM_DIGIT_SCALE] so the letters lead. */
        private val calm: Boolean = false,
    ) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.label
            textAlign = Paint.Align.CENTER
        }
        private val baseIcon: Drawable? = if (spec.icon != 0) ContextCompat.getDrawable(context, spec.icon)?.mutate() else null
        private val lockedIcon: Drawable? by lazy { ContextCompat.getDrawable(context, R.drawable.odicto_ic_shift_locked)?.mutate() }
        private val armedIcon: Drawable? by lazy { ContextCompat.getDrawable(context, R.drawable.odicto_ic_shift_on)?.mutate() }
        private val icon: Drawable? get() = when {
            spec.key != Key.SHIFT -> baseIcon
            accent -> lockedIcon
            armed -> armedIcon
            else -> baseIcon
        }
        /** Shift, backspace, mode and enter keys sit one step darker than the letters. */
        private val function = spec.key != Key.CHARACTER && spec.key != Key.SPACE
        private var label: String = spec.label
        private var actionLabel: String? = null
        /** A hold on this key offers more than one thing: drawn as three small dots in the corner. */
        var more = false
            set(value) { if (field != value) { field = value; invalidate() } }
        var newLineAction = NO_ID
        /** When the finger left this key, while its pressed colour still settles. 0 when it is at rest. */
        private var releasedAt = 0L
        private var pressed = false
        private var accent = false
        private var armed = false

        init {
            isClickable = true
            isFocusable = true
            contentDescription = spec.label
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            describeShift()
        }

        /** A screen reader may then type when the finger lifts, as it does on other keyboards. */
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            AccessibilityNodeInfoCompat.wrap(info).isTextEntryKey = true
        }

        /** What a screen reader says after the name of the Shift key. */
        private fun describeShift() {
            if (spec.key == Key.SHIFT) ViewCompat.setStateDescription(this, if (accent) "Caps lock" else if (armed) "On" else "Off")
        }

        /**
         * A short dip and settle while the finger is down. Colour alone is a weak signal on a dark
         * keyboard, and it is invisible to anyone who cannot distinguish the pressed fill from the
         * resting one. Driven by the grid's touch handling, not by this view's own events.
         */
        fun setPressedVisual(down: Boolean) {
            if (pressed == down) return
            pressed = down
            isPressed = down
            // A colour change on contact. A scale animation read as lag between the finger and the key.
            // The way back is different: the cap rises at once and only its colour settles, so a run of
            // quick taps leaves a short trail instead of a flicker.
            releasedAt = if (!down && PressSurface.canAnimate(this)) android.os.SystemClock.uptimeMillis() else 0L
            invalidate()
        }

        override fun onDetachedFromWindow() {
            animate().cancel()
            super.onDetachedFromWindow()
        }

        fun applyShift(shifted: Boolean) {
            val letter = spec.output.length == 1 && spec.output[0].isLetter()
            val next = if (spec.key == Key.CHARACTER && letter && shifted) spec.output.uppercase() else spec.label
            // Shift changes only the letters; the other forty keys keep their picture.
            if (next == label) return
            label = next
            contentDescription = actionLabel ?: label
            invalidate()
        }

        /** Shift is on for the [next] letter only (by a tap, or by the keyboard at a sentence start), or [locked]. */
        fun setShift(next: Boolean, locked: Boolean) {
            if (armed == next && accent == locked) return
            armed = next
            accent = locked
            describeShift()
            invalidate()
        }

        fun setActionLabel(value: String?) {
            actionLabel = value
            contentDescription = value ?: label
            invalidate()
        }

        fun setAccent(on: Boolean) {
            if (accent == on) return
            accent = on
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = resources.displayMetrics.density
            val radius = KEY_RADIUS_DP * density
            val w = width.toFloat()
            val h = height.toFloat()
            // A resting key is a cap on a 1.5dp underside lip. On contact the lip disappears and the face drops
            // 0.8dp into the deck, in the same frame as the touch: no animation stands between finger and key.
            val lip = KEY_LIP_DP * density
            val faceTop = if (pressed) KEY_SINK_DP * density else 0f
            val faceBottom = if (pressed) h else h - lip
            val mid = (faceTop + faceBottom) / 2f

            fill.style = Paint.Style.FILL
            fill.shader = null
            if (!pressed && isEnabled) {
                fill.color = when {
                    accent -> colors.accentShadow
                    function -> colors.functionShadow
                    else -> colors.shadow
                }
                canvas.drawRoundRect(0f, lip, w, h, radius, radius, fill)
            }
            fill.color = when {
                pressed -> colors.pressed
                accent -> colors.accent
                !isEnabled -> colors.disabled
                function -> colors.function
                else -> colors.normal
            }
            if (!pressed && releasedAt != 0L) {
                val t = (android.os.SystemClock.uptimeMillis() - releasedAt) / RELEASE_FADE_MS
                if (t >= 1f || t < 0f) releasedAt = 0L else {
                    fill.color = androidx.core.graphics.ColorUtils.blendARGB(colors.pressed, fill.color, t * (2f - t))
                    postInvalidateOnAnimation()
                }
            }
            canvas.drawRoundRect(0f, faceTop, w, faceBottom, radius, radius, fill)
            if (!pressed && isEnabled && android.graphics.Color.alpha(colors.highlight) != 0) drawRim(canvas, density, radius, faceBottom)
            if (more) drawMore(canvas, density, w, faceTop)

            if (spec.key == Key.SPACE) {
                val tickW = w * 0.14f
                val tickH = 2.5f * density
                val left = (w - tickW) / 2f
                val top = mid - tickH / 2f
                fill.color = if (pressed) colors.label else colors.spaceTick
                canvas.drawRoundRect(left, top, left + tickW, top + tickH, tickH, tickH, fill)
                drawCursorCue(canvas, density, left, left + tickW, mid)
                return
            }

            val action = actionLabel
            if (action != null) {
                val scale = if (action.length > 4) 0.64f else 0.8f
                text.textSize = glyphSp() * density * scale
                text.typeface = typefaceFor(context)
                // The label is drawn with the text paint: on the jade action key it needs the on-accent ink.
                text.color = if (accent) colors.onAccent else if (isEnabled) colors.label else colors.labelDisabled
                val baseline = mid - (text.descent() + text.ascent()) / 2f
                canvas.drawText(action, w / 2f, baseline, text)
                text.color = colors.label
                return
            }

            val drawable = icon
            if (drawable != null) {
                val size = min(width, height) * 0.42f
                val left = (w - size) / 2f
                val top = mid - size / 2f
                drawable.setBounds(left.toInt(), top.toInt(), (left + size).toInt(), (top + size).toInt())
                // Tint the vector to the label colour so it matches the text keys.
                drawable.setTint(when {
                    accent -> colors.onAccent
                    armed && spec.key == Key.SHIFT -> colors.armed
                    isEnabled -> colors.label
                    else -> colors.labelDisabled
                })
                drawable.draw(canvas)
                return
            }

            fill.style = Paint.Style.FILL
            fill.color = if (isEnabled) colors.label else colors.labelDisabled
            if (quick && spec.key == Key.CHARACTER && label.length == 1 && !label[0].isLetterOrDigit()) {
                // Comma and period are the only glyphs on this row, so they get room, and are centred by
                // their ink: a text baseline leaves a full stop sitting well below the middle of its key.
                text.textSize = glyphSp() * density * 1.45f
                text.typeface = typefaceFor(context)
                text.getTextBounds(label, 0, 1, inkBounds)
                canvas.drawText(label, w / 2f, mid - inkBounds.exactCenterY(), text)
                return
            }
            // Size and typeface follow the user's key preference rather than a fixed value baked in.
            val scale = if (numpad) 1.45f else if (spec.control) 0.78f else if (calm) CALM_DIGIT_SCALE else 1f
            text.typeface = typefaceFor(context)
            if (hint != null) {
                // Quiet and in the corner: it tells where the symbol is without competing with the letter.
                text.textSize = glyphSp() * density * HINT_SCALE
                text.color = if (pressed) colors.label else colors.hint
                text.textAlign = Paint.Align.RIGHT
                canvas.drawText(hint, w - HINT_INSET_END_DP * density, faceTop + HINT_INSET_TOP_DP * density - text.ascent(), text)
                text.color = colors.label
                text.textAlign = Paint.Align.CENTER
            }
            text.textSize = glyphSp() * density * scale
            val baseline = mid - (text.descent() + text.ascent()) / 2f
            canvas.drawText(label, w / 2f, baseline, text)
        }

        /**
         * The mark for "hold for more": three dots in the corner where a letter shows its symbol, so every key
         * says in the same place that a hold does something. Quiet at rest, full ink while the key is down.
         */
        private fun drawMore(canvas: Canvas, density: Float, w: Float, faceTop: Float) {
            val r = MORE_DOT_DP * density
            val pitch = MORE_PITCH_DP * density
            val cy = faceTop + (HINT_INSET_TOP_DP + 3f) * density
            var cx = w - HINT_INSET_END_DP * density - r
            val ink = when {
                !isEnabled -> colors.labelDisabled
                accent -> colors.onAccent
                pressed -> colors.label
                else -> colors.hint
            }
            fill.style = Paint.Style.FILL
            fill.color = ink
            if (accent && !pressed) fill.alpha = MORE_ON_ACCENT_ALPHA
            repeat(3) { canvas.drawCircle(cx, cy, r, fill); cx -= pitch }
            fill.alpha = 255
        }

        private var rimShader: android.graphics.Shader? = null
        private var rimShaderFor = -1f

        /**
         * A 0.75dp specular rim along the top of a dark keycap. It fades out down the corners, so it reads as light
         * catching a milled edge rather than as an outline.
         */
        private fun drawRim(canvas: Canvas, density: Float, radius: Float, faceBottom: Float) {
            val stroke = KEY_RIM_DP * density
            val fade = radius * 1.2f
            if (rimShaderFor != fade) {
                rimShader = android.graphics.LinearGradient(0f, 0f, 0f, fade, colors.highlight,
                    colors.highlight and 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP)
                rimShaderFor = fade
            }
            val half = stroke / 2f
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = stroke
            fill.shader = rimShader
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), fade)
            canvas.drawRoundRect(half, half, width - half, faceBottom - half, radius - half, radius - half, fill)
            canvas.restore()
            fill.shader = null
            fill.style = Paint.Style.FILL
        }

        private fun glyphSp(): Float = GLYPH_SP[VoicePreferences.state.value.keys.keySize] ?: 17.6f

        private val inkBounds = Rect()
        private val cuePath = android.graphics.Path()

        /** Small chevrons either side of the grip on every space bar: it slides the cursor when held and dragged. */
        private fun drawCursorCue(canvas: Canvas, density: Float, gripLeft: Float, gripRight: Float, cy: Float) {
            val gap = 12f * density
            val reach = 3.5f * density
            val half = 4.5f * density
            val style = fill.style
            val color = fill.color
            val stroke = fill.strokeWidth
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 1.4f * density
            fill.strokeCap = Paint.Cap.ROUND
            fill.strokeJoin = Paint.Join.ROUND
            fill.color = if (pressed) colors.label else colors.spaceCue
            cuePath.reset()
            val leftTip = gripLeft - gap
            cuePath.moveTo(leftTip + reach, cy - half); cuePath.lineTo(leftTip, cy); cuePath.lineTo(leftTip + reach, cy + half)
            val rightTip = gripRight + gap
            cuePath.moveTo(rightTip - reach, cy - half); cuePath.lineTo(rightTip, cy); cuePath.lineTo(rightTip - reach, cy + half)
            canvas.drawPath(cuePath, fill)
            fill.style = style
            fill.color = color
            fill.strokeWidth = stroke
        }
    }

    /**
     * Re-measures and repaints when the size or font preference changes, so a settings change is
     * visible on the next keyboard open instead of after a restart.
     */
    fun refreshAppearance() {
        rebuild(activePage)
        invalidate()
    }

    companion object {
        /** Keycap craft: corner radius, underside lip, how far a pressed face sinks, and the dark-theme rim glint. */
        private const val KEY_RADIUS_DP = 8.5f
        private const val KEY_LIP_DP = 1.5f
        private const val KEY_SINK_DP = 0.8f
        private const val KEY_RIM_DP = 0.75f
        /** The hold-symbol hint: a share of the letter size, inset from the face's top-end corner. */
        private const val HINT_SCALE = 0.45f
        private const val HINT_INSET_END_DP = 5.5f
        private const val HINT_INSET_TOP_DP = 3.5f
        /** The "hold for more" mark: three dots of this radius, this far apart, and this strong on the jade action key. */
        /** How long a released key takes to settle back to its resting colour. Contact itself is never animated. */
        private const val RELEASE_FADE_MS = 110f
        private const val MORE_DOT_DP = 1.1f
        private const val MORE_PITCH_DP = 3.9f
        private const val MORE_ON_ACCENT_ALPHA = 170
        /** The new-line choice of the action key's strip. Never typed: the strip draws the Enter arrow for it. */
        internal const val NEW_LINE = "\u21B5"
        /** Wide enough for the action's word beside the arrow. */
        private const val ENTER_CELL_DP = 54f
        private const val CALM_DIGIT_SCALE = 0.9f
        private val KEY_HEIGHT_DP = mapOf(
            KeySettings.SIZE_SMALL to 46f,
            KeySettings.SIZE_MEDIUM to 52f,
            KeySettings.SIZE_LARGE to 58f,
        )
        /** Ten percent above the previous 14 / 16 / 18sp key labels. */
        private val GLYPH_SP = mapOf(
            KeySettings.SIZE_SMALL to 15.4f,
            KeySettings.SIZE_MEDIUM to 17.6f,
            KeySettings.SIZE_LARGE to 19.8f,
        )
        private var cachedBrand: android.graphics.Typeface? = null
        private val SYSTEM_TYPEFACE: android.graphics.Typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)

        /**
         * The typeface every keyboard surface draws with. Instrument Sans, the brand face shared
         * with the app screens, is the default.
         * System is the only other choice. One place so keys and panels never disagree.
         */
        fun typefaceFor(context: Context): android.graphics.Typeface {
            val choice = VoicePreferences.state.value.keys.keyFont
            return if (choice == KeySettings.FONT_SYSTEM) SYSTEM_TYPEFACE else brandTypeface(context)
        }

        /**
         * Instrument Sans, bundled under the SIL Open Font License 1.1. Loaded once and cached.
         *
         * Weight 460 and full width: a touch above regular so letters hold up on the dark keys
         * without reading as bold.
         * The system sans is chained afterwards so a symbol the file does not contain still draws.
         */
        fun brandTypeface(context: Context): android.graphics.Typeface {
            cachedBrand?.let { return it }
            val resolved = loadBrand(context)
            cachedBrand = resolved
            return resolved
        }

        private fun loadBrand(context: Context): android.graphics.Typeface {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val chained = runCatching {
                    val font = android.graphics.fonts.Font.Builder(context.assets, BRAND_ASSET)
                        .setFontVariationSettings("'wght' 460, 'wdth' 100")
                        .build()
                    val family = android.graphics.fonts.FontFamily.Builder(font).build()
                    android.graphics.Typeface.CustomFallbackBuilder(family)
                        .setSystemFallback("sans-serif")
                        .build()
                }.getOrNull()
                if (chained != null) return chained
            }
            return runCatching { android.graphics.Typeface.createFromAsset(context.assets, BRAND_ASSET) }.getOrNull()
                ?: android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }

        /** Variable Instrument Sans from google/fonts. The OFL file sits beside it. */
        const val BRAND_ASSET = "fonts/InstrumentSans.ttf"

        private const val ROW_HEIGHT_WEIGHT = 0f
        /** Same height as the voice row above it, whatever the key-size preference. */
        private const val QUICK_ROW_DP = 48f
        private const val SHIFT_DOUBLE_MS = 400L

        /** Center gap of the split keyboard, wide enough that both thumbs stay on their own half. */
        private const val SPLIT_GAP_DP = 375f
        private const val PORTRAIT_GAP_DP = 64f
        private const val PORTRAIT_UNSPLIT_DP = 600f
        private const val MIN_SPLIT_GAP_DP = 16f
        private const val MIN_SPLIT_PITCH_DP = 48f
        private const val SPLIT_PITCH_BUDGET = 12
        private const val SPLIT_COLUMNS = 5
        /** Marks the nine-letter row, whose end keys take the empty half-slots beside them. */
        private val EDGE_REACH = Any()
        private const val HOLD_MS = 300L
        /** A touch becomes a glide after travelling this many key widths from where it landed... */
        private const val GLIDE_START_KEYS = 0.65f
        /** ...or this many, when it has already reached another letter key. */
        private const val GLIDE_CROSS_KEYS = 0.4f
        private const val GLIDE_STEP_DP = 3f
        private const val GLIDE_HEAD_DP = 6.5f
        private const val GLIDE_TAIL_DP = 1.5f
        private const val GLIDE_FADE_MS = 280L
        private const val PUNCT_SHOW_MS = 170L
        private const val PUNCT_SLIDE_DP = 28f
        private const val PUNCT_CELL_DP = 34f
        /** Twenty percent under the previous 1.35 / 1.08 / 48dp / 1.45 preview. */
        private const val PREVIEW_WIDTH_FACTOR = 1.08f
        private const val PREVIEW_HEIGHT_FACTOR = 0.864f
        private const val PREVIEW_MIN_DP = 38.4f
        private const val PREVIEW_TEXT_FACTOR = 1.16f
        private const val BACKSPACE_WEIGHT = 1.4f
        /** Five percent under the previous 6.45, after the period key left the row. */
        private const val SPACE_WEIGHT = 6.13f
        /** The bottom row is the letter-key height times 1.2. Q and the spacebar share that rule. */
        private const val SPACE_ROW_SCALE = 1.2f
        /** The owner of a repeat that no finger on the keys holds. A pointer id is never negative. */
        private const val OUTSIDE_THE_KEYS = -2
        private const val NUMPAD_ROW_SCALE = 1.3f

        private fun numpadLayout(page: Page): List<List<KeySpec>> {
            val phone = page == Page.PHONE
            val signed = page == Page.NUMPAD_SIGNED || page == Page.NUMPAD_SIGNED_DECIMAL
            val decimal = page == Page.NUMPAD_DECIMAL || page == Page.NUMPAD_SIGNED_DECIMAL
            return listOf(
                listOf(char("1"), char("2"), char("3"), icon(Key.BACKSPACE, "Backspace", 1f, R.drawable.odicto_ic_backspace)),
                listOf(char("4"), char("5"), char("6"), char(if (phone) "+" else if (signed) "-" else "")),
                listOf(char("7"), char("8"), char("9"), char(if (decimal) "." else "")),
                listOf(char(if (phone) "*" else ""), char("0"), char(if (phone) "#" else ""),
                    icon(Key.ENTER, "Enter", 1f, R.drawable.odicto_ic_enter)),
            )
        }

        private fun char(c: String) = KeySpec(Key.CHARACTER, c, c, 1f)
        private fun icon(key: Key, description: String, weight: Float, drawable: Int) =
            KeySpec(key, description, "", weight, drawable)
        private fun control(key: Key, label: String, weight: Float) = KeySpec(key, label, "", weight, control = true)

        // Row weights are relative, so each row is normalised by LinearLayout. A light first key
        // inset on the middle letter rows is what a real keyboard does, not an accident.
        private val LAYOUT: List<List<KeySpec>> = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { char(it) },
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map { char(it) },
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map { char(it) },
            listOf(
                icon(Key.SHIFT, "Shift", 1.5f, R.drawable.odicto_ic_shift),
                char("z"), char("x"), char("c"), char("v"), char("b"), char("n"), char("m"),
                icon(Key.BACKSPACE, "Backspace", 1.5f, R.drawable.odicto_ic_backspace),
            ),
            listOf(
                control(Key.NUMBERS, "123", 1.15f),
                KeySpec(Key.CHARACTER, ",", ",", 1f),
                KeySpec(Key.SPACE, "Space", " ", 6.35f),
                icon(Key.ENTER, "Enter", 1.5f, R.drawable.odicto_ic_enter),
            ),
        )

        /** The quick-edit row: the keys needed to touch up dictated text without opening the grid. */
        private val QUICK_LAYOUT: List<List<KeySpec>> = listOf(
            listOf(
                char(","), char("."),
                KeySpec(Key.SPACE, "Space", " ", 4.6f),
                icon(Key.BACKSPACE, "Backspace", 1.5f, R.drawable.odicto_ic_backspace),
                icon(Key.ENTER, "Enter", 1.5f, R.drawable.odicto_ic_enter),
            ),
        )

        /**
         * The 123 page has the shape of the letters page, and every symbol sits where the letter that
         * types it on a hold sits (see [HoldSymbols]): one map to learn, not two. The marks used most
         * are on the two lower rows, next to the thumbs.
         */
        private val NUMBERS_LAYOUT: List<List<KeySpec>> = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { char(it) },
            HoldSymbols.TOP_ROW.map { char(it) },
            HoldSymbols.HOME_ROW.map { char(it) },
            listOf(control(Key.SYMBOLS, "#+=", 1.5f)) + HoldSymbols.BOTTOM_ROW.map { char(it) } +
                icon(Key.BACKSPACE, "Backspace", 1.5f, R.drawable.odicto_ic_backspace),
            symbolBottomRow(),
        )

        // The user asked for currency, bullets, and arrows, so they are first on the page rather
        // than buried: ₹ and • are the first entries a writer looks for on a symbols keyboard.
        private val SYMBOLS_LAYOUT: List<List<KeySpec>> = listOf(
            listOf("₹", "€", "£", "¥", "¢", "•", "▪", "‣", "⁃", "◦").map { char(it) },
            listOf("→", "←", "↑", "↓", "↔", "↕", "▶", "◀", "▲", "▼").map { char(it) },
            listOf("~", "^", "`", "°", "“", "”", "‘", "’", "…", "—").map { char(it) },
            listOf(control(Key.NUMBERS, "123", 1.5f)) + listOf("¡", "¿", "×", "÷", "𝕏", "™", "©").map { char(it) } +
                icon(Key.BACKSPACE, "Backspace", 1.5f, R.drawable.odicto_ic_backspace),
            symbolBottomRow(),
        )

        /**
         * One bottom row for both symbol pages. Slash sits beside period for URLs and fractions.
         * Keeping it out of the home row aligns both halves with the letters on a split keyboard.
         */
        private fun symbolBottomRow() = listOf(
            control(Key.LETTERS, "ABC", 1.5f),
            char(","),
            KeySpec(Key.SPACE, "Space", " ", 4f),
            char("."),
            char("/"),
            icon(Key.ENTER, "Enter", 1.5f, R.drawable.odicto_ic_enter),
        )
    }
}
