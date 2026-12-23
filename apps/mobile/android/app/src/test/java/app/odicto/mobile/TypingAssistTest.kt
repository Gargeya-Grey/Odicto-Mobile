package app.odicto.mobile

import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.odicto.mobile.ime.BackspacePace
import app.odicto.mobile.ime.EditorTail
import app.odicto.mobile.ime.ImeActions
import app.odicto.mobile.ime.Punctuation
import app.odicto.mobile.ime.TypingAssist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingAssistTest {
    @Test fun aFreshFieldAndASentenceEndWantACapital() {
        assertTrue(TypingAssist.shouldAutoCap(""))
        assertTrue(TypingAssist.shouldAutoCap("Hello. "))
        assertTrue(TypingAssist.shouldAutoCap("Wait!\n"))
        assertFalse(TypingAssist.shouldAutoCap("Hello"))
        assertFalse(TypingAssist.shouldAutoCap("Hello "))
    }

    @Test fun aSecondSpaceAfterAWordBecomesAPeriod() {
        assertTrue(TypingAssist.periodForSecondSpace("Hi "))
        assertFalse(TypingAssist.periodForSecondSpace("Hi"))
        assertFalse(TypingAssist.periodForSecondSpace("Hi  "))
        assertFalse(TypingAssist.periodForSecondSpace("1 "))
    }

    @Test fun theFirstTenDeletesRemoveOneCharacterThenAWord() {
        assertEquals(1, BackspacePace.charCountToDelete("ab", 0))
        assertEquals(1, BackspacePace.charCountToDelete("ab", 9))
        assertEquals(2, BackspacePace.charCountToDelete("hi yo", 10))
        assertEquals(3, BackspacePace.charCountToDelete("hi yo ", 10))
        assertEquals(0, BackspacePace.charCountToDelete("", 10))
        assertFalse(BackspacePace.removesWord(9))
        assertTrue(BackspacePace.removesWord(10))
    }

    @Test fun aWordDeleteRemovesAWholeEmojiAndStopsAtTheSpace() {
        val thumbs = "x " + String(Character.toChars(0x1F44D))
        assertEquals(2, BackspacePace.charCountToDelete(thumbs, 10))
        assertEquals(2, BackspacePace.charCountToDelete(String(Character.toChars(0x1F44D)), 0))
    }

    @Test fun aLetterDeleteTakesAWholeEmojiButOnlyTheLastSignOfAWrittenLetter() {
        val england = (listOf(0x1F3F4) + "gbeng".map { 0xE0000 + it.code } + 0xE007F).joinToString("") { String(Character.toChars(it)) }
        for (emoji in listOf("👨‍👩‍👧‍👦", "👍🏽", "🇮🇳", "1️⃣", "❤️", "❤️‍🔥", "🏳️‍🌈", "👩🏽‍💻", "©️", england)) {
            assertEquals(emoji, emoji.length, BackspacePace.charCountToDelete("a$emoji", 0))
        }
        assertEquals("the second flag only", 4, BackspacePace.charCountToDelete("🇮🇳🇺🇸", 0))
        for (text in listOf("e\u0301", "क्षि", "क्\u200Dष", "நி")) assertEquals(text, 1, BackspacePace.charCountToDelete(text, 0))
    }

    @Test fun aShortHoldWaitsBeforeRepeatingAndWordsArriveSooner() {
        assertEquals(BackspacePace.HOLD_MS, BackspacePace.delayUntil(1))
        assertEquals(BackspacePace.LETTER_INTERVAL_MS, BackspacePace.delayUntil(2))
        assertEquals(BackspacePace.WORD_INTERVAL_MS, BackspacePace.delayUntil(10))
    }

    @Test fun aSearchFieldSubmitsAndAMultilineFieldKeepsTheNewline() {
        assertEquals(ImeActions.Kind.SEARCH, ImeActions.resolve(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH))
        assertEquals(ImeActions.Kind.GO, ImeActions.resolve(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_GO))
        assertEquals(ImeActions.Kind.SEND, ImeActions.resolve(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND))
        assertEquals(
            ImeActions.Kind.NEWLINE,
            ImeActions.resolve(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_UNSPECIFIED),
        )
        assertEquals(ImeActions.Kind.DONE, ImeActions.resolve(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_UNSPECIFIED))
        assertEquals(
            ImeActions.Kind.NEWLINE,
            ImeActions.resolve(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_ENTER_ACTION),
        )
        assertEquals(ImeActions.Kind.NEWLINE, ImeActions.resolve(null))
    }

    @Test fun rememberedTextAnswersTheNextKeyWithoutReadingAgain() {
        val tail = EditorTail()
        var reads = 0
        assertEquals("Hi", tail.textBefore(8) { reads += 1; "Hi" })
        assertEquals("Hi", tail.textBefore(8) { reads += 1; "NO" })
        assertEquals(1, reads)
        assertEquals(3, tail.afterInsert(2, "!"))
        assertEquals("Hi!", tail.knownSuffix())
        tail.clear()
        assertEquals(null, tail.knownSuffix())
        tail.seed("tail", 100)
        tail.afterDelete(100, 4)
        assertEquals(null, tail.knownSuffix())
        tail.seed("all", 3)
        tail.afterDelete(3, 3)
        assertEquals("", tail.knownSuffix())
        assertTrue(tail.complete)
    }

    @Test fun holdingCommaOffersOtherMarksWithTheFullStopFirstAndUnderTheFinger() {
        val options = Punctuation.options(",")
        assertEquals(listOf(".", "!", "?", ":", ";", "'"), options)
        assertFalse(options!!.contains(","))
        val strip = Punctuation.open(",", fingerX = 60f, viewWidth = 400f, cellPx = 34f, margin = 2f)!!
        assertEquals(options, strip.options)
        assertEquals(0, strip.home)
        assertEquals("the first mark is centred on the finger", 60f - 17f, strip.left, 0.01f)
        assertEquals(2, Punctuation.indexFromLeft(6, 12f, 12f + 34f * 2, 34f))
    }

    @Test fun aStripAtTheLeftEdgeStaysOnScreenAndStillStartsOnTheFirstMark() {
        val strip = Punctuation.open(",", fingerX = 6f, viewWidth = 400f, cellPx = 34f, margin = 2f)!!
        assertEquals(2f, strip.left, 0.01f)
        assertEquals(0, strip.index(6f, strip.home))
        assertEquals("one cell of travel is the next mark, whatever the strip's place", 1, strip.index(6f + 34f, 0))
    }

    @Test fun aStripNearTheRightEdgeIsMirroredSoTheFirstMarkIsStillUnderTheFinger() {
        val strip = Punctuation.open(".", fingerX = 360f, viewWidth = 400f, cellPx = 34f, margin = 2f)!!
        assertEquals(listOf("'", ";", ":", ",", "?", "!"), strip.options)
        assertEquals(5, strip.home)
        assertEquals("!", strip.options[strip.index(360f, strip.home)])
        assertEquals("the second mark is one cell to the left", "?", strip.options[strip.index(360f - 34f, strip.home)])
        assertTrue(strip.left >= 2f && strip.left + 34f * 6 <= 398f)
    }

    @Test fun theChoiceChangesOnlyPastTheMiddleBetweenTwoCellsPlusAMargin() {
        val strip = Punctuation.open(",", fingerX = 100f, viewWidth = 400f, cellPx = 40f, margin = 2f)!!
        assertEquals(0, strip.index(100f + 25f, 0))
        assertEquals(1, strip.index(100f + 27f, 0))
        assertEquals("back across the same middle is not enough", 1, strip.index(100f + 15f, 1))
        assertEquals(0, strip.index(100f + 13f, 1))
        assertEquals("a fast move lands on the cell under it", 3, strip.index(100f + 118f, 0))
        assertEquals(0, strip.index(-500f, 2))
        assertEquals(5, strip.index(5000f, 2))
    }

}
