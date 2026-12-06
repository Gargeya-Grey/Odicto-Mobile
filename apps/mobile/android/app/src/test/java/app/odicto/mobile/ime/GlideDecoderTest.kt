package app.odicto.mobile.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * The glide decoder against synthetic swipes: a smooth curve through the word's key centres, with a
 * random miss at every key, a looser start and end, and a little hand tremor along the way. Seeded,
 * so every run draws the same paths.
 */
class GlideDecoderTest {
    private val decoder: GlideDecoder by lazy {
        GlideDecoder(File("src/main/assets/spelling/english-40000.txt").readLines(Charsets.UTF_8))
    }

    /** Odicto's own proportions: rows about 1.45 key pitches apart, the home row half a key in, Z one and a half. */
    private fun measured(split: Boolean): GlideDecoder.Layout {
        val xs = FloatArray(26)
        val ys = FloatArray(26)
        listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f).forEachIndexed { row, (letters, offset) ->
            letters.forEachIndexed { column, letter ->
                var x = column + offset
                // The split tablet layout: the right half sits four key pitches further right.
                if (split && x >= 4.75f) x += 4f
                xs[letter - 'a'] = x
                ys[letter - 'a'] = row * 1.45f
            }
        }
        return GlideDecoder.Layout(xs, ys)
    }

    private fun swipe(
        word: String,
        layout: GlideDecoder.Layout = GlideDecoder.Layout.QWERTY,
        seed: Int = word.hashCode(),
        miss: Float = 0.12f,
        ends: Float = 0.2f,
    ): FloatArray {
        val random = Random(seed)
        fun wobble(amount: Float) = (random.nextFloat() * 2f - 1f) * amount
        val keys = ArrayList<Pair<Float, Float>>()
        for (letter in word) {
            val key = layout.xs[letter - 'a'] to layout.ys[letter - 'a']
            if (keys.lastOrNull() != key) keys += key
        }
        val controls = keys.mapIndexed { index, (x, y) ->
            val amount = if (index == 0 || index == keys.size - 1) ends else miss * 1.6f
            (x + wobble(amount)) to (y + wobble(amount))
        }
        val out = ArrayList<Float>()
        for (i in 0 until controls.size - 1) {
            val p0 = controls[maxOf(i - 1, 0)]
            val p1 = controls[i]
            val p2 = controls[i + 1]
            val p3 = controls[minOf(i + 2, controls.size - 1)]
            for (step in 0 until STEPS) {
                val t = step / STEPS.toFloat()
                fun curve(a: Float, b: Float, c: Float, d: Float) = 0.5f * (2 * b + (c - a) * t +
                    (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t * t * t)
                out += curve(p0.first, p1.first, p2.first, p3.first) + wobble(miss * 0.3f)
                out += curve(p0.second, p1.second, p2.second, p3.second) + wobble(miss * 0.3f)
            }
        }
        out += controls.last().first
        out += controls.last().second
        return out.toFloatArray()
    }

    @Test fun commonEnglishWordsAreTheFirstChoice() {
        for (word in ENGLISH) for (trial in 0 until 3) {
            val result = decoder.decode(swipe(word, seed = word.hashCode() * 31 + trial))
            assertEquals("$word (trial $trial) gave $result", word, result.firstOrNull())
        }
    }

    @Test fun aSloppierSwipeStillKeepsTheWordAmongTheThreeChoices() {
        for (word in ENGLISH) for (trial in 0 until 3) {
            val result = decoder.decode(swipe(word, seed = word.hashCode() * 17 + trial, miss = 0.22f, ends = 0.35f))
            assertTrue("$word (trial $trial) gave $result", word in result)
        }
    }

    @Test fun commonHinglishWordsAreAmongTheChoices() {
        for (word in HINGLISH) for (trial in 0 until 3) {
            val result = decoder.decode(swipe(word, seed = word.hashCode() * 31 + trial))
            assertTrue("$word (trial $trial) gave $result", word in result)
        }
        // Clear shapes need no help at all.
        for (word in listOf("nahi", "bhai", "theek", "bahut", "matlab", "chalo", "abhi")) {
            assertEquals(word, decoder.decode(swipe(word)).firstOrNull())
        }
    }

    @Test fun hinglishOutputFavoursHinglishButNeverOverTheCommonestEnglishWords() {
        // "yaar" and "year" draw almost the same line; English wins unless the user writes Hinglish.
        val plain = decoder.decode(swipe("yaar", miss = 0.05f, ends = 0.05f))
        assertTrue("$plain", "yaar" in plain)
        for (word in listOf("the", "and", "for", "you", "that", "with", "this", "have", "from")) {
            for (trial in 0 until 3) {
                val result = decoder.decode(swipe(word, seed = trial), hinglishBoost = true)
                assertEquals("$word with Hinglish on gave $result", word, result.firstOrNull())
            }
        }
        for (word in HINGLISH) {
            val boosted = decoder.decode(swipe(word), hinglishBoost = true)
            assertTrue("$word boosted gave $boosted", word in boosted)
        }
    }

    @Test fun twoLetterWordsDecode() {
        for (word in listOf("to", "in", "is", "it", "of", "on", "at", "my", "we", "he", "me", "no", "so", "go", "do", "hi", "ok")) {
            val result = decoder.decode(swipe(word, miss = 0.08f, ends = 0.12f))
            assertEquals("$word gave $result", word, result.firstOrNull())
        }
    }

    @Test fun repeatedLettersKeepTheirSpelling() {
        // The template visits a doubled letter once; the word keeps both.
        for (word in listOf("hello", "good", "meeting", "tomorrow", "will", "letter", "really", "book")) {
            assertEquals(word, decoder.decode(swipe(word, miss = 0.08f)).firstOrNull())
        }
        assertTrue(decoder.decode(swipe("hello")).all { word -> word == word.lowercase() })
    }

    @Test fun threeDistinctChoicesBestFirst() {
        val result = decoder.decode(swipe("would"))
        assertEquals(3, result.size)
        assertEquals(3, result.toSet().size)
        assertEquals("would", result.first())
        assertEquals(1, decoder.decode(swipe("would"), limit = 1).size)
    }

    @Test fun aTapOrATinyWobbleIsNotAGlide() {
        assertTrue(decoder.decode(floatArrayOf(4f, 0f)).isEmpty())
        assertTrue(decoder.decode(floatArrayOf(4f, 0f, 4.1f, 0.05f, 4.2f, 0f)).isEmpty())
        assertTrue(decoder.decode(floatArrayOf()).isEmpty())
        assertTrue(decoder.decode(swipe("the"), count = 1).isEmpty())
    }

    @Test fun measuredAndSplitLayoutsDecodeTheSameWords() {
        for (split in listOf(false, true)) {
            val layout = measured(split)
            for (word in ENGLISH) {
                val result = decoder.decode(swipe(word, layout = layout), layout = layout)
                assertEquals("$word (split $split) gave $result", word, result.firstOrNull())
            }
        }
    }

    @Test fun aLayoutNeedsAllTwentySixLetters() {
        val centers = ('a'..'z').associateWith { (it - 'a').toFloat() * 10f to 0f }
        assertTrue(GlideDecoder.Layout.fromPixels(centers, 10f) != null)
        assertTrue(GlideDecoder.Layout.fromPixels(centers - 'q', 10f) == null)
        assertTrue(GlideDecoder.Layout.fromPixels(centers, 0f) == null)
    }

    @Test fun decodingIsFastEnoughForATouchRelease() {
        val paths = ENGLISH.map { swipe(it) }
        repeat(3) { paths.forEach { decoder.decode(it) } } // warm the JIT
        val started = System.nanoTime()
        paths.forEach { decoder.decode(it) }
        val average = (System.nanoTime() - started) / paths.size / 1_000_000.0
        assertTrue("average decode took $average ms", average < 15.0)
    }

    /** Straight lines between key centres: the sharpest corners a finger can make. */
    private fun straight(word: String, layout: GlideDecoder.Layout = GlideDecoder.Layout.QWERTY): FloatArray {
        val keys = word.map { layout.xs[it - 'a'] to layout.ys[it - 'a'] }
            .fold(mutableListOf<Pair<Float, Float>>()) { all, key -> if (all.lastOrNull() != key) all += key; all }
        val out = mutableListOf(keys[0].first, keys[0].second)
        for (i in 1 until keys.size) for (step in 1..6) {
            val t = step / 6f
            out += keys[i - 1].first + (keys[i].first - keys[i - 1].first) * t
            out += keys[i - 1].second + (keys[i].second - keys[i - 1].second) * t
        }
        return out.toFloatArray()
    }

    @Test fun aNameTheVocabularyLacksIsReadFromItsCornersNotTurnedIntoAShortWord() {
        // The reported case: g-a-r-g-e-y-a gave "gaya", which skips the r, g and e corners.
        for (trial in 0 until 20) {
            val path = swipe("gargeya", seed = 500 + trial)
            assertEquals("trial $trial", "gargeya", decoder.cornerWord(path))
            val decoded = decoder.decodeDetailed(path)
            assertEquals("trial $trial gave $decoded", "gargeya", decoded.words.firstOrNull())
            assertEquals("the corner word is marked unknown", "gargeya", decoded.literal)
            assertEquals("two known words follow it", 3, decoded.words.size)
            assertTrue("gaya stays a choice, not the word", "gaya" != decoded.words.first())
        }
        val measured = measured(split = false)
        for (trial in 0 until 10) {
            assertEquals("measured $trial", "gargeya", decoder.decode(swipe("gargeya", layout = measured, seed = trial), layout = measured).first())
        }
        assertEquals("gargeya", decoder.decode(straight("gargeya")).first())
        assertEquals(listOf("gargeya"), decoder.decode(straight("gargeya"), limit = 1))
    }

    @Test fun aSavedWordWinsInItsSavedCasingEvenWhenSloppy() {
        val custom = listOf("Odicto", "Gargeya")
        for (trial in 0 until 20) {
            val clean = decoder.decodeDetailed(swipe("gargeya", seed = 700 + trial), customWords = custom)
            assertEquals("trial $trial gave $clean", "Gargeya", clean.words.first())
            assertEquals("a saved word is not unknown", null, clean.literal)
            assertEquals(1, clean.words.count { it.equals("gargeya", ignoreCase = true) })
            val sloppy = decoder.decode(swipe("gargeya", seed = 900 + trial, miss = 0.22f, ends = 0.35f), customWords = custom)
            assertEquals("sloppy $trial gave $sloppy", "Gargeya", sloppy.first())
        }
        assertEquals("Odicto", decoder.decode(swipe("odicto"), customWords = custom).first())
        assertEquals("Gargeya", decoder.decode(straight("gargeya"), customWords = custom).first())
        // A saved casing of a dictionary word replaces it rather than adding a second entry.
        val hello = decoder.decode(swipe("hello"), customWords = listOf("Hello"))
        assertEquals("Hello", hello.first())
        assertTrue(hello.none { it == "hello" })
        assertTrue(decoder.knows("GARGEYA", custom))
        assertTrue(!decoder.knows("gargeya") && !decoder.contains("gargeya"))
    }

    @Test fun commonWordsStayFirstAndRarelyShowACornerWord() {
        val words = File("src/main/assets/spelling/english-40000.txt").readLines(Charsets.UTF_8)
            .take(1500).filter { it.length >= 2 && it.all { char -> char in 'a'..'z' } }
        var first = 0
        var three = 0
        var literals = 0
        for (word in words) {
            val decoded = decoder.decodeDetailed(swipe(word, seed = word.hashCode() * 7))
            if (decoded.words.firstOrNull() == word) first++
            if (word in decoded.words) three++
            if (decoded.literal != null) literals++
        }
        assertTrue("top-1 ${first * 100.0 / words.size}%", first >= words.size * 0.97)
        assertTrue("top-3 ${three * 100.0 / words.size}%", three >= words.size * 0.995)
        assertTrue("corner words shown $literals times", literals <= words.size / 50)
    }

    @Test fun theVocabularyAddsHinglishAndChatWordsWithoutDuplicates() {
        assertTrue(decoder.contains("kya"))
        assertTrue(decoder.contains("ok"))
        assertTrue(decoder.contains("main"))
        for (word in listOf("batao", "bhejo", "samjha", "karunga", "rahega", "zaroori", "kyunki", "shukriya", "dopahar", "kitni")) {
            assertTrue(word, decoder.contains(word))
        }
        assertTrue("the Hinglish list is broad", GlideDecoder.HINGLISH.size >= 800)
        assertEquals("and has no repeats", GlideDecoder.HINGLISH.size, GlideDecoder.HINGLISH.toSet().size)
        val small = GlideDecoder(listOf("the", "main", "hello", "hello", "x", "Don't", "a1"), listOf("main", "kya", "kya"))
        assertTrue(small.contains("main"))
        assertTrue(small.contains("kya"))
        assertTrue("no one-letter words, no marks or digits", !small.contains("x") && !small.contains("don't") && !small.contains("a1"))
    }

    private companion object {
        const val STEPS = 12
        val ENGLISH = listOf(
            "the", "hello", "world", "typing", "keyboard", "android", "would", "please", "thanks", "meeting", "quick",
            "message", "tomorrow", "beautiful", "friends", "good", "morning", "night", "swipe", "great", "people",
            "because", "really", "today",
        )
        val HINGLISH = listOf("kya", "hai", "nahi", "bhai", "yaar", "theek", "acha", "kal", "abhi", "bahut", "matlab", "chalo")
    }
}
