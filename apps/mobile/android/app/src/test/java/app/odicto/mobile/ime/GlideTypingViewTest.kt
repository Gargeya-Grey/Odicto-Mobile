package app.odicto.mobile.ime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.Selection
import android.view.InputDevice
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.R
import app.odicto.mobile.storage.PersonalDictionary
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.VoiceSettings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * Glide typing on the real key grid: a swipe types one word and no stray letters, while taps, two
 * thumbs, held symbols, the space-bar cursor and a held backspace behave exactly as with glide off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GlideTypingViewTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Suppress("UNCHECKED_CAST")
    private val preferences = VoicePreferences::class.java.getDeclaredField("mutable").apply { isAccessible = true }
        .get(null) as MutableStateFlow<VoiceSettings>
    private lateinit var saved: VoiceSettings

    @Before fun loadDictionary() {
        saved = preferences.value
        preferences.value = saved.copy(hinglishOutput = false, vocabularyHints = emptyList(), keys = saved.keys.copy(glideTypingEnabled = true))
        GlideDecoder.load(context)
        forgetSavedWords()
    }

    @After fun restoreSettings() {
        preferences.value = saved
        forgetSavedWords()
    }

    private fun forgetSavedWords() {
        PersonalDictionary.resetForTest()
        File(context.noBackupFilesDir, "dictionary").deleteRecursively()
    }

    // ---- touch helpers shared by the view and the controller tests ----

    private class Touch(val keyboard: OdictoKeyboardView) {
        private var downTime = 0L

        fun cap(name: String): View {
            var loose: View? = null
            val labels = mutableListOf<String>()
            for (row in 0 until keyboard.childCount) {
                val line = keyboard.getChildAt(row) as? LinearLayout ?: continue
                for (column in 0 until line.childCount) {
                    val key = line.getChildAt(column)
                    val label = key.contentDescription?.toString() ?: continue
                    labels += label
                    if (label == name) return key
                    if (label.equals(name, ignoreCase = true)) loose = key
                }
            }
            return loose ?: throw AssertionError("no key described as $name among $labels")
        }

        fun center(name: String): Pair<Float, Float> {
            val key = cap(name)
            val row = key.parent as View
            return (row.left + key.left + key.width / 2f) to (row.top + key.top + key.height / 2f)
        }

        fun send(action: Int, vararg pointers: Pair<Int, Pair<Float, Float>>) {
            if (action == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
            val properties = pointers.map { (id, _) -> MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
            val coords = pointers.map { (_, point) -> MotionEvent.PointerCoords().apply { x = point.first; y = point.second; pressure = 1f; size = 1f } }.toTypedArray()
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, pointers.size, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { keyboard.dispatchTouchEvent(event) } finally { event.recycle() }
        }

        fun down(name: String) = send(MotionEvent.ACTION_DOWN, 1 to center(name))
        fun up(name: String) = send(MotionEvent.ACTION_UP, 1 to center(name))
        /** One position for both events: a mode key rebuilds the grid on touch-down. */
        fun tap(name: String) {
            val point = center(name)
            send(MotionEvent.ACTION_DOWN, 1 to point)
            send(MotionEvent.ACTION_UP, 1 to point)
        }

        /** Lands on the first letter and slides through every key of [word] in a straight line per step. */
        fun slide(word: String, finish: Boolean = true) {
            val keys = word.map { center(it.toString()) }.fold(mutableListOf<Pair<Float, Float>>()) { all, key ->
                if (all.lastOrNull() != key) all += key
                all
            }
            send(MotionEvent.ACTION_DOWN, 1 to keys.first())
            for (i in 1 until keys.size) for (step in 1..SLIDE_STEPS) {
                idle(4)
                val t = step / SLIDE_STEPS.toFloat()
                val (ax, ay) = keys[i - 1]
                val (bx, by) = keys[i]
                send(MotionEvent.ACTION_MOVE, 1 to ((ax + (bx - ax) * t) to (ay + (by - ay) * t)))
            }
            if (finish) send(MotionEvent.ACTION_UP, 1 to keys.last())
        }

        fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun laidOut(view: OdictoKeyboardView): OdictoKeyboardView {
        view.measure(View.MeasureSpec.makeMeasureSpec((360 * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    /**
     * [absolute] editors report where the cursor is in the whole field (as most do); the others give
     * only the text around it, and the keyboard must cope with both.
     */
    private inner class Fixture(
        initial: String,
        type: Int = InputType.TYPE_CLASS_TEXT,
        options: Int = 0,
        absolute: Boolean = true,
    ) : AutoCloseable {
        private val owner = Robolectric.buildService(OdictoImeService::class.java).create()
        val service: OdictoImeService = owner.get()
        val root: View = LayoutInflater.from(service).inflate(R.layout.ime_keyboard, null, false)
        val keyboard: OdictoKeyboardView = root.findViewById(R.id.ime_keyboard)
        val connection: BaseInputConnection = if (!absolute) BaseInputConnection(View(service), true) else object : BaseInputConnection(View(service), true) {
            override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int) = SurroundingText(editable.toString(),
                Selection.getSelectionStart(editable), Selection.getSelectionEnd(editable), 0)
        }
        val controller = KeyboardController(service, root) { connection }
        val touch = Touch(keyboard)

        init {
            connection.commitText(initial, 1)
            start(type, options)
        }

        fun start(type: Int = InputType.TYPE_CLASS_TEXT, options: Int = 0) {
            controller.onStartInput(EditorInfo().apply {
                inputType = type
                imeOptions = options
                initialSelStart = text.length
                initialSelEnd = text.length
            })
            controller.onKeyboardPresentationChanged(true)
            laidOut(keyboard)
        }

        val text: String get() = connection.editable.toString()

        /** The visible strip slot read aloud as [description], or null. */
        fun offer(description: String): View? {
            val strip = root.findViewById<LinearLayout>(R.id.ime_suggestions)
            if (strip.visibility != View.VISIBLE) return null
            return (0 until strip.childCount).map { strip.getChildAt(it) }
                .firstOrNull { it.visibility == View.VISIBLE && it.contentDescription == description }
        }

        /** Waits for the background spelling lookup to show [description]. */
        fun waitForOffer(description: String): View {
            repeat(200) {
                offer(description)?.let { return it }
                Thread.sleep(10)
                touch.idle(20)
            }
            throw AssertionError("the strip never offered \"$description\"")
        }

        /** Lets any background spelling lookup finish. */
        fun settle() = repeat(60) { Thread.sleep(10); touch.idle(20) }

        override fun close() { controller.dispose(); owner.destroy() }
    }

    // ---- the view on its own ----

    @Test fun aSwipeHandsOverOnePathAndTypesOnlyTheLetterUnderTheTouchDown() {
        val view = laidOut(OdictoKeyboardView(context))
        val typed = mutableListOf<String>()
        val glides = mutableListOf<OdictoKeyboardView.GlideGesture>()
        view.setOnKeyListener { typed += it.output }
        view.setGlideListener { glides += it }
        view.setGlideEnabled(true)
        val touch = Touch(view)
        touch.slide("hello", finish = false)
        assertTrue(view.gliding())
        assertNull("the key preview leaves when the glide starts", view.visiblePreview())
        touch.idle(400)
        assertNull("a glide never opens the hold strip", view.visibleHold())
        touch.send(MotionEvent.ACTION_UP, 1 to touch.center("o"))
        assertFalse(view.gliding())
        assertEquals("only the touch-down letter, as for a tap", listOf("h"), typed)
        assertEquals(1, glides.size)
        val glide = glides.single()
        assertTrue(glide.anchorTyped)
        assertEquals("h", glide.anchor?.output)
        assertTrue("the path has many points", glide.points.size > 20)
        assertEquals("hello", GlideDecoder.loaded()!!.decode(glide.points, layout = glide.layout).first())
    }

    @Test fun glideIsOffUntilTheOwnerTurnsItOn() {
        val view = laidOut(OdictoKeyboardView(context))
        val glides = mutableListOf<OdictoKeyboardView.GlideGesture>()
        view.setGlideListener { glides += it }
        assertFalse(view.glideEnabled())
        Touch(view).slide("hello")
        assertTrue(glides.isEmpty())
    }

    @Test fun aQuickTapAndASmallWobbleStayTaps() {
        val view = laidOut(OdictoKeyboardView(context))
        val typed = mutableListOf<String>()
        val glides = mutableListOf<OdictoKeyboardView.GlideGesture>()
        view.setOnKeyListener { typed += it.output }
        view.setGlideListener { glides += it }
        view.setGlideEnabled(true)
        val touch = Touch(view)
        for (letter in listOf("q", "w", "e")) {
            val (x, y) = touch.center(letter)
            touch.send(MotionEvent.ACTION_DOWN, 1 to (x to y))
            touch.send(MotionEvent.ACTION_MOVE, 1 to (x + 4f to y + 3f))
            touch.send(MotionEvent.ACTION_UP, 1 to (x + 4f to y + 3f))
        }
        assertEquals(listOf("q", "w", "e"), typed)
        assertTrue(glides.isEmpty())
    }

    @Test fun twoOverlappingThumbsTypeBothLettersInOrder() {
        val view = laidOut(OdictoKeyboardView(context))
        val typed = mutableListOf<String>()
        val glides = mutableListOf<OdictoKeyboardView.GlideGesture>()
        view.setOnKeyListener { typed += it.output }
        view.setGlideListener { glides += it }
        view.setGlideEnabled(true)
        val touch = Touch(view)
        val a = touch.center("a")
        val l = touch.center("l")
        touch.send(MotionEvent.ACTION_DOWN, 7 to a)
        touch.send(MotionEvent.ACTION_MOVE, 7 to (a.first + 3f to a.second))
        touch.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 7 to a, 12 to l)
        // The first thumb rolls off far enough that, alone, it would have become a glide.
        touch.send(MotionEvent.ACTION_MOVE, 7 to (a.first + 80f to a.second), 12 to l)
        touch.send(MotionEvent.ACTION_POINTER_UP, 7 to (a.first + 80f to a.second), 12 to l)
        touch.send(MotionEvent.ACTION_UP, 12 to l)
        assertEquals(listOf("a", "l"), typed)
        assertTrue(glides.isEmpty())
    }

    @Test fun aSecondThumbDuringAGlideEndsItFirstSoTheWordLandsBeforeTheKey() {
        val view = laidOut(OdictoKeyboardView(context))
        val order = mutableListOf<String>()
        view.setOnKeyListener { order += "key:${it.output}" }
        view.setGlideListener { order += "glide" }
        view.setGlideEnabled(true)
        val touch = Touch(view)
        touch.slide("the", finish = false)
        val e = touch.center("e")
        val space = touch.center("Space")
        touch.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 1 to e, 2 to space)
        touch.send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 1 to e, 2 to space)
        touch.send(MotionEvent.ACTION_UP, 1 to e)
        assertEquals(listOf("key:t", "glide", "key: "), order)
    }

    @Test fun aStationaryHoldStillOpensTheSymbols() {
        val view = laidOut(OdictoKeyboardView(context))
        view.setGlideEnabled(true)
        view.setHoldChoiceListener { { true } }
        val touch = Touch(view)
        touch.down("q")
        touch.idle(301)
        assertNotNull("holding a letter still offers its symbol", view.visibleHold())
        val (x, y) = touch.center("q")
        // Sliding along the open strip chooses; it is never a glide.
        touch.send(MotionEvent.ACTION_MOVE, 1 to (x + 34f * context.resources.displayMetrics.density to y))
        assertFalse(view.gliding())
        touch.up("q")
    }

    @Test fun aCancelAPageChangeOrTurningGlideOffDropsTheGlide() {
        val view = laidOut(OdictoKeyboardView(context))
        val glides = mutableListOf<OdictoKeyboardView.GlideGesture>()
        view.setGlideListener { glides += it }
        view.setGlideEnabled(true)
        val touch = Touch(view)

        touch.slide("hello", finish = false)
        touch.send(MotionEvent.ACTION_CANCEL, 1 to touch.center("o"))
        assertFalse(view.gliding())

        touch.slide("hello", finish = false)
        view.showPage(OdictoKeyboardView.Page.NUMBERS)
        assertFalse(view.gliding())
        view.showPage(OdictoKeyboardView.Page.LETTERS)
        laidOut(view)

        touch.slide("hello", finish = false)
        view.setGlideEnabled(false)
        assertFalse(view.gliding())
        touch.send(MotionEvent.ACTION_UP, 1 to touch.center("o"))
        assertTrue(glides.isEmpty())
    }

    @Test fun theNumberPagesNeverGlide() {
        val view = laidOut(OdictoKeyboardView(context))
        val glides = mutableListOf<OdictoKeyboardView.GlideGesture>()
        view.setGlideListener { glides += it }
        view.setGlideEnabled(true)
        view.showPage(OdictoKeyboardView.Page.NUMBERS)
        laidOut(view)
        val touch = Touch(view)
        val (x, y) = touch.center("1")
        touch.send(MotionEvent.ACTION_DOWN, 1 to (x to y))
        touch.send(MotionEvent.ACTION_MOVE, 1 to (x + 200f to y))
        touch.send(MotionEvent.ACTION_UP, 1 to (x + 200f to y))
        assertTrue(glides.isEmpty())
    }

    @Test fun theTrailDrawsWhileGliding() {
        val view = laidOut(OdictoKeyboardView(context))
        view.setGlideEnabled(true)
        val touch = Touch(view)
        touch.slide("world", finish = false)
        assertTrue(view.gliding())
        view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
        touch.send(MotionEvent.ACTION_UP, 1 to touch.center("d"))
    }

    @Test fun theSpaceBarCursorAndAHeldBackspaceStillWorkWithGlideOn() {
        val view = laidOut(OdictoKeyboardView(context))
        view.setGlideEnabled(true)
        val moves = mutableListOf<Int>()
        val deletes = mutableListOf<Int>()
        view.setDragListener({ x, _ -> moves += x }, { true })
        view.setOnKeyListener { if (it.key == OdictoKeyboardView.Key.BACKSPACE) deletes += it.repeatOrdinal }
        val touch = Touch(view)
        val (sx, sy) = touch.center("Space")
        touch.send(MotionEvent.ACTION_DOWN, 1 to (sx to sy))
        touch.idle(250)
        touch.send(MotionEvent.ACTION_MOVE, 1 to (sx + 4 * context.resources.displayMetrics.density to sy))
        touch.send(MotionEvent.ACTION_UP, 1 to (sx + 4 * context.resources.displayMetrics.density to sy))
        assertEquals(listOf(1), moves)

        touch.down("Backspace")
        touch.idle(BackspacePace.HOLD_MS + BackspacePace.LETTER_INTERVAL_MS * 3 + 20)
        touch.up("Backspace")
        assertEquals((0..4).toList(), deletes)
    }

    // ---- the whole keyboard writing into a field ----

    @Test fun aSwipeWritesTheWordAndASecondSwipeGetsASpace() {
        for (absolute in listOf(true, false)) Fixture("hi ", absolute = absolute).use { f ->
            assertTrue(f.keyboard.glideEnabled())
            f.touch.slide("there")
            assertEquals("hi there", f.text)
            f.touch.slide("world")
            assertEquals("the second word is spaced automatically", "hi there world", f.text)
            f.touch.tap(",")
            assertEquals("punctuation sticks to the word", "hi there world,", f.text)
        }
    }

    @Test fun aSwipeAtASentenceStartIsCapitalised() {
        Fixture("Done. ").use { f ->
            f.touch.slide("hello")
            assertEquals("Done. Hello", f.text)
            f.touch.slide("world")
            assertEquals("Done. Hello world", f.text)
        }
    }

    @Test fun shiftCapitalisesOneGlidedWordAndCapsLockAllOfIt() {
        Fixture("ok ").use { f ->
            f.touch.tap("Shift")
            f.touch.slide("thanks")
            assertEquals("ok Thanks", f.text)
            f.touch.slide("good")
            assertEquals("the shift was spent on the first word", "ok Thanks good", f.text)
        }
    }

    @Test fun aQuickTapStillTypesALetterWithGlideOn() {
        Fixture("hi ").use { f ->
            f.touch.down("q")
            assertEquals("the letter lands at touch-down, as before", "hi q", f.text)
            f.touch.up("q")
            f.touch.tap("w")
            assertEquals("hi qw", f.text)
        }
    }

    @Test fun twoThumbsTypeBothLettersInOrderThroughTheController() {
        Fixture("hi ").use { f ->
            val a = f.touch.center("a")
            val s = f.touch.center("s")
            f.touch.send(MotionEvent.ACTION_DOWN, 7 to a)
            f.touch.send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 7 to a, 12 to s)
            f.touch.send(MotionEvent.ACTION_POINTER_UP, 7 to a, 12 to s)
            f.touch.send(MotionEvent.ACTION_UP, 12 to s)
            assertEquals("hi as", f.text)
        }
    }

    @Test fun holdingALetterStillTypesItsSymbol() {
        Fixture("hi ").use { f ->
            f.touch.down("q")
            f.touch.idle(301)
            f.touch.up("q")
            assertEquals("hi %", f.text)
        }
    }

    @Test fun anotherChoiceReplacesTheGlidedWordKeepingItsSpaceAndCapital() {
        Fixture("Done. ").use { f ->
            f.touch.slide("hello")
            f.touch.slide("would")
            assertEquals("Done. Hello would", f.text)
            val choices = f.controller.glideChoices()
            assertEquals(3, choices.size)
            assertEquals("would", choices.first())
            val other = choices[1]
            assertTrue(f.controller.chooseGlide(other))
            assertEquals("Done. Hello $other", f.text)
            assertTrue("the first word can be chosen back", f.controller.chooseGlide("would"))
            assertEquals("Done. Hello would", f.text)
            assertFalse("only the glide's own words", f.controller.chooseGlide("banana"))
        }
    }

    @Test fun theStripShowsTheGlidesWordsAndATapSwapsTheGlidedWordWithAutocorrectOff() {
        preferences.value = preferences.value.copy(keys = preferences.value.keys.copy(autocorrectEnabled = false))
        Fixture("Done. ").use { f ->
            val strip = f.root.findViewById<LinearLayout>(R.id.ime_suggestions)
            fun shown() = (0 until strip.childCount).map { strip.getChildAt(it) }
                .filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }
            f.touch.slide("hello")
            f.touch.slide("would")
            assertEquals("Done. Hello would", f.text)
            val choices = f.controller.glideChoices()
            assertEquals(3, choices.size)
            assertEquals("the strip shows even with autocorrect off", View.VISIBLE, strip.visibility)
            assertEquals(choices, shown().map { it.text.toString() })
            assertEquals("the committed word is marked", "Swiped would", shown().first().contentDescription)

            val other = choices[1]
            assertTrue(shown().single { it.contentDescription == "Swipe choice $other" }.performClick())
            assertEquals("Done. Hello $other", f.text)
            assertEquals("the strip marks the new word", 1, shown().count { it.contentDescription == "Swiped $other" })
            assertEquals("the word order stays put", choices, shown().map { it.text.toString() })

            assertTrue("tapping the committed word changes nothing", shown().single { it.contentDescription == "Swiped $other" }.performClick())
            assertEquals("Done. Hello $other", f.text)

            f.touch.tap("s")
            assertTrue(f.controller.glideChoices().isEmpty())
            assertEquals("a key retires the choices", View.GONE, strip.visibility)
        }
    }

    @Test fun oneBackspaceRightAfterAGlideDeletesTheWholeWordThenLettersAgain() {
        for (absolute in listOf(true, false)) Fixture("hi ", absolute = absolute).use { f ->
            f.touch.slide("there")
            f.touch.slide("world")
            assertEquals("hi there world", f.text)
            f.touch.tap("Backspace")
            assertEquals("the word and its automatic space go together", "hi there", f.text)
            f.touch.tap("Backspace")
            assertEquals("then Backspace deletes one letter", "hi ther", f.text)
            assertTrue(f.controller.glideChoices().isEmpty())
        }
    }

    @Test fun anyOtherKeyEndsTheWholeWordBackspace() {
        Fixture("hi ").use { f ->
            f.touch.slide("there")
            f.touch.tap("s")
            assertTrue(f.controller.glideChoices().isEmpty())
            f.touch.tap("Backspace")
            assertEquals("hi there", f.text)
        }
    }

    @Test fun glideIsOffInProtectedAndIdentifierFieldsAndWhenSwitchedOff() {
        val refused = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
        )
        for (type in refused) {
            assertFalse("type $type", EditorPolicy.glidePermits(EditorInfo().apply { inputType = type }))
            Fixture("", type).use { f -> assertFalse("type $type", f.keyboard.glideEnabled()) }
        }
        val noLearning = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        assertFalse(EditorPolicy.glidePermits(noLearning))
        Fixture("", options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING).use { f -> assertFalse(f.keyboard.glideEnabled()) }
        assertTrue("a search box asks for no suggestions but still glides", EditorPolicy.glidePermits(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }))

        Fixture("hi ").use { f ->
            preferences.value = preferences.value.copy(keys = preferences.value.keys.copy(glideTypingEnabled = false))
            f.controller.refreshAppearance()
            assertFalse(f.keyboard.glideEnabled())
            f.touch.slide("hello")
            assertEquals("with glide off a slide is a tap on its first key", "hi h", f.text)
            preferences.value = preferences.value.copy(keys = preferences.value.keys.copy(glideTypingEnabled = true))
            f.controller.refreshAppearance()
            assertTrue(f.keyboard.glideEnabled())
        }
    }

    @Test fun aTypedUnknownNameIsOfferedForSavingWithAutocorrectOffAndThenGlidesInItsCasing() {
        preferences.value = preferences.value.copy(keys = preferences.value.keys.copy(autocorrectEnabled = false))
        Fixture("hi ").use { f ->
            f.touch.tap("Shift")
            for (letter in "gargeya") f.touch.tap(letter.toString())
            assertEquals("hi Gargeya", f.text)
            val save = f.waitForOffer("Save Gargeya to personal dictionary")
            assertEquals("+ Gargeya", (save as TextView).text.toString())
            assertTrue(save.performClick())
            assertEquals("saving ends the word with a space, as a picked suggestion does", "hi Gargeya ", f.text)
            assertEquals(listOf("Gargeya"), PersonalDictionary.words.value)
            f.settle()
            assertNull("a saved word is not offered again", f.offer("Save Gargeya to personal dictionary"))

            // The next glide over the same keys writes the saved word in its saved casing.
            f.touch.slide("gargeya")
            assertEquals("hi Gargeya Gargeya", f.text)
            PersonalDictionary.awaitIdle()
            assertTrue(File(context.noBackupFilesDir, "dictionary/words-v1.json").readText().contains("Gargeya"))
        }
    }

    @Test fun knownWordsAndWordsBeingTypedAreNotOffered() {
        preferences.value = preferences.value.copy(keys = preferences.value.keys.copy(autocorrectEnabled = false))
        Fixture("hi ").use { f ->
            for (letter in "hello") f.touch.tap(letter.toString())
            f.settle()
            assertNull(f.offer("Save hello to personal dictionary"))
            f.touch.tap("Space")
            for (letter in "garg") f.touch.tap(letter.toString())
            f.settle()
            assertNull("garg starts longer words: the user may still be typing", f.offer("Save garg to personal dictionary"))
            assertTrue(PersonalDictionary.words.value.isEmpty())
        }
    }

    @Test fun noWordIsOfferedOrSavedInProtectedFields() {
        val refused = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS to 0,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS to 0,
            InputType.TYPE_CLASS_TEXT to EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
        )
        for ((type, options) in refused) Fixture("", type, options).use { f ->
            for (letter in "zomatoq") f.touch.tap(letter.toString())
            f.settle()
            assertNull("type $type options $options", f.offer("Save zomatoq to personal dictionary"))
        }
        assertTrue("nothing reached the dictionary", PersonalDictionary.words.value.isEmpty())
        assertTrue(!File(context.noBackupFilesDir, "dictionary/words-v1.json").exists())
    }

    @Test fun aGlidedUnknownWordIsReadFromItsCornersAndCanBeSaved() {
        Fixture("hi ").use { f ->
            f.touch.slide("gargeya")
            assertEquals("the corners spell the name; no short word takes its place", "hi gargeya", f.text)
            assertEquals("gargeya", f.controller.glideChoices().first())
            val save = f.offer("Save gargeya to personal dictionary")
            assertNotNull("the committed unknown word offers saving", save)
            assertEquals("+ gargeya", (save as TextView).text.toString())
            assertTrue(save.performClick())
            assertEquals("saving a glided word types nothing", "hi gargeya", f.text)
            assertEquals(listOf("gargeya"), PersonalDictionary.words.value)
            assertNull("the offer leaves once saved", f.offer("Save gargeya to personal dictionary"))
            assertNotNull("the word stays marked as the swiped one", f.offer("Swiped gargeya"))
        }
    }

    @Test fun theNumberPageTurnsGlideOff() {
        Fixture("hi ").use { f ->
            f.touch.tap("123")
            laidOut(f.keyboard)
            assertFalse(f.keyboard.glideEnabled())
            f.touch.tap("ABC")
            laidOut(f.keyboard)
            assertTrue(f.keyboard.glideEnabled())
        }
    }

    private companion object {
        const val SLIDE_STEPS = 6
    }
}
