package app.odicto.mobile.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.ime.EnglishSpelling
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The device-only personal dictionary: what it accepts, how it merges casing, its cap, and its file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersonalDictionaryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file get() = File(context.noBackupFilesDir, "dictionary/words-v1.json")

    @Before fun start() {
        PersonalDictionary.resetForTest()
        File(context.noBackupFilesDir, "dictionary").deleteRecursively()
        PersonalDictionary.initialize(context)
        PersonalDictionary.awaitIdle()
    }

    @After fun finish() {
        PersonalDictionary.resetForTest()
        File(context.noBackupFilesDir, "dictionary").deleteRecursively()
    }

    private fun saved(): List<String> {
        PersonalDictionary.awaitIdle()
        val json = JSONObject(file.readText())
        assertEquals(1, json.getInt("version"))
        val words = json.getJSONArray("words")
        return (0 until words.length()).map { words.getString(it) }
    }

    @Test fun addsAWordAtOnceAndWritesItToTheNoBackupFolder() {
        assertTrue(PersonalDictionary.add(context, "  Gargeya "))
        assertEquals("the in-memory list changes before the write", listOf("Gargeya"), PersonalDictionary.words.value)
        assertTrue(PersonalDictionary.contains("gargeya"))
        assertEquals(listOf("Gargeya"), saved())
        assertTrue("the file lives where Android backup never looks", file.path.startsWith(context.noBackupFilesDir.path))
        assertFalse("no temporary file is left behind", File(file.parentFile, file.name + ".tmp").exists())
    }

    @Test fun aWordInAnotherCaseIsReplacedByTheNewerCasing() {
        PersonalDictionary.add(context, "gargeya")
        PersonalDictionary.add(context, "Odicto")
        PersonalDictionary.add(context, "Gargeya")
        assertEquals("newer casing wins and moves to the newest place", listOf("Odicto", "Gargeya"), PersonalDictionary.words.value)
        assertEquals(listOf("Odicto", "Gargeya"), saved())
    }

    @Test fun removeAndClear() {
        PersonalDictionary.add(context, "Gargeya")
        PersonalDictionary.add(context, "Odicto")
        assertTrue(PersonalDictionary.remove(context, "GARGEYA"))
        assertFalse("removing a missing word changes nothing", PersonalDictionary.remove(context, "Gargeya"))
        assertEquals(listOf("Odicto"), PersonalDictionary.words.value)
        assertEquals(listOf("Odicto"), saved())
        PersonalDictionary.clear(context)
        assertTrue(PersonalDictionary.words.value.isEmpty())
        assertTrue(saved().isEmpty())
    }

    @Test fun keepsTheNewestFiveHundredWords() {
        val words = (0 until PersonalDictionary.MAX_WORDS + 5).map { index ->
            "w" + index.toString().map { 'a' + (it - '0') }.joinToString("")
        }
        words.forEach { PersonalDictionary.add(context, it) }
        assertEquals(PersonalDictionary.MAX_WORDS, PersonalDictionary.words.value.size)
        assertEquals("the oldest words go first", words.drop(5), PersonalDictionary.words.value)
        assertEquals(words.drop(5), saved())
    }

    @Test fun refusesWhatIsNotAWord() {
        for (bad in listOf("", " ", "a", "x".repeat(33), "hello world", "abc123", "e-mail", "naïve", "it''s", "'tis", "tis'", "user@mail")) {
            assertFalse("'$bad'", PersonalDictionary.add(context, bad))
        }
        assertTrue(PersonalDictionary.words.value.isEmpty())
        assertFalse("nothing was written", file.exists())
        assertTrue("one inner apostrophe is fine", PersonalDictionary.add(context, "O'Brien"))
        assertEquals("a typographic apostrophe is stored plainly", "D'Souza", PersonalDictionary.normalize("D’Souza"))
        assertEquals("x".repeat(32), PersonalDictionary.normalize("x".repeat(32)))
        assertEquals("ok", PersonalDictionary.normalize("ok"))
    }

    @Test fun theListSurvivesARestartAndBadFilesAreIgnored() {
        PersonalDictionary.add(context, "Gargeya")
        PersonalDictionary.add(context, "Odicto")
        PersonalDictionary.awaitIdle()
        PersonalDictionary.resetForTest()
        assertTrue(PersonalDictionary.words.value.isEmpty())
        PersonalDictionary.initialize(context)
        PersonalDictionary.awaitIdle()
        assertEquals(listOf("Gargeya", "Odicto"), PersonalDictionary.words.value)

        // A word added before the file finished loading is kept along with what the file held.
        PersonalDictionary.resetForTest()
        PersonalDictionary.add(context, "Zomato")
        PersonalDictionary.awaitIdle()
        assertEquals(listOf("Gargeya", "Odicto", "Zomato"), PersonalDictionary.words.value)
        assertEquals(listOf("Gargeya", "Odicto", "Zomato"), saved())

        PersonalDictionary.resetForTest()
        file.writeText("{not json")
        PersonalDictionary.initialize(context)
        PersonalDictionary.awaitIdle()
        assertTrue("a damaged file reads as empty", PersonalDictionary.words.value.isEmpty())

        PersonalDictionary.resetForTest()
        file.writeText("""{"version":1,"words":["Good","good","bad word",7,"Fine"]}""")
        PersonalDictionary.initialize(context)
        PersonalDictionary.awaitIdle()
        assertEquals("invalid and duplicate entries are dropped", listOf("Good", "Fine"), PersonalDictionary.words.value)
    }

    @Test fun mergesWithSingleWordVocabularyHintsKeepingTheFirstCasing() {
        val merged = PersonalDictionary.combinedWords(listOf("Gargeya", "zomato"), listOf("Odicto", "gargeya", "Claude Code", "GPT-5", "Zomato", " OpenAI "))
        assertEquals(listOf("Gargeya", "zomato", "Odicto", "OpenAI"), merged)

        PersonalDictionary.add(context, "Gargeya")
        val hints = listOf("Odicto")
        val combined = PersonalDictionary.combinedWith(hints)
        assertEquals(listOf("Gargeya", "Odicto"), combined.words)
        assertEquals(setOf("gargeya", "odicto"), combined.lowercase)
        assertSame("cached while neither list changes", combined, PersonalDictionary.combinedWith(hints))
        PersonalDictionary.add(context, "Ananya")
        assertEquals(listOf("Gargeya", "Ananya", "Odicto"), PersonalDictionary.combinedWith(hints).words)
    }

    @Test fun autocorrectNeverChangesASavedWord() {
        val engine = EnglishSpelling(listOf("the", "and", "garage", "gargle", "odd", "act", "ditto"))
        // A typo autocorrect would fix on its own...
        assertEquals("garage", engine.autocorrect("garagw", sentenceStart = false))
        // ...is left alone once the user saved it, in any case.
        val custom = PersonalDictionary.combinedWords(listOf("Garagw"), emptyList()).map { it.lowercase() }.toSet()
        assertNull(engine.autocorrect("garagw", sentenceStart = false, custom = custom))
        assertNull(engine.autocorrect("Garagw", sentenceStart = true, custom = custom))
        assertNull(EnglishSpelling.builtinCorrection("teh", sentenceStart = false, custom = setOf("teh")))
        assertEquals("the", EnglishSpelling.builtinCorrection("teh", sentenceStart = false))
    }

    @Test fun onlyUnfamiliarFinishedWordsAreOfferedForSaving() {
        val engine = EnglishSpelling(listOf("the", "hello", "gargle", "garage", "world"))
        assertTrue(engine.isUnfamiliar("Gargeya"))
        assertTrue(engine.isUnfamiliar("zomato"))
        assertFalse("a dictionary word", engine.isUnfamiliar("Hello"))
        assertFalse("the start of a longer word: still typing", engine.isUnfamiliar("garg"))
        assertFalse("too short", engine.isUnfamiliar("ab"))
        assertFalse("slang the keyboard already accepts", engine.isUnfamiliar("lol"))
        assertFalse("a listed typo", engine.isUnfamiliar("teh"))
        assertFalse("a contraction typed without its apostrophe", engine.isUnfamiliar("dont"))
        assertFalse("a typo autocorrect fixes", engine.isUnfamiliar("hellp"))
        assertFalse("already saved or a Hinglish word", engine.isUnfamiliar("gargeya", listOf("gargeya")))
        assertFalse("the start of a saved word", engine.isUnfamiliar("Garge", listOf("gargeya")))
        assertFalse("not letters only", engine.isUnfamiliar("abc1"))
    }
}
