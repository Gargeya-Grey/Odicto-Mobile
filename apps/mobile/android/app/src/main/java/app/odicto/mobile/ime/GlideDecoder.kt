package app.odicto.mobile.ime

import android.content.Context
import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-device glide (swipe) typing: turns one finger path over the letter keys into the words it most
 * likely spells. Pure, in memory and read-only. Nothing is sent anywhere, written to disk or logged;
 * the path and the decoded words live only for the call.
 *
 * The vocabulary is the bundled frequency list that spelling uses (most frequent first), a few
 * chat words that list lacks, a list of common romanized Hindi (Hinglish) words, and the caller's
 * own words (the personal dictionary and the vocabulary hints), which keep their saved casing.
 *
 * Scoring follows the SHARK² idea: compare the path with each candidate word's ideal path through
 * its key centres, both where it is (location) and what it looks like (shape), then let word
 * frequency break near ties. Candidates come only from the words whose first and last letters are
 * near the path's ends, so a decode looks at a few hundred words, not forty thousand.
 *
 * Corners. A sharp turn or a reversal of the finger is deliberate: the user aimed at a key there.
 * The decoder finds those corners on the path, charges every candidate for each corner none of its
 * keys reaches, and reads the corners as a word of their own (the literal word). When no known word
 * reaches the corners, the literal word is offered, first when the best known word misses two or
 * more corners. So a name the vocabulary lacks (g-a-r-g-e-y-a) is not turned into a short word
 * that skips most of it (gaya).
 *
 * Units are key pitches: one unit is the distance between two neighbouring letter keys. The view
 * passes the measured key centres in the same units ([Layout]), so the same templates work on any
 * width, key size, orientation and the split tablet layout. Each word's template is built at decode
 * time from that layout; only the letter sequence is precomputed.
 *
 * A word's template visits each run of a repeated letter once ("hello" is h-e-l-o), but the word
 * keeps its spelling.
 */
internal class GlideDecoder(englishWords: List<String>, hinglishWords: List<String> = HINGLISH) {

    /**
     * Centres of the 26 letter keys, a to z, in key-pitch units. Only the differences matter, so the
     * origin is free.
     */
    class Layout(internal val xs: FloatArray, internal val ys: FloatArray) {
        init { require(xs.size == 26 && ys.size == 26) }

        companion object {
            /** The textbook QWERTY grid: one unit per key, one unit per row, rows offset by a quarter and three quarters. */
            val QWERTY: Layout = run {
                val xs = FloatArray(26)
                val ys = FloatArray(26)
                listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.25f, "zxcvbnm" to 0.75f).forEachIndexed { row, (letters, offset) ->
                    letters.forEachIndexed { column, letter ->
                        xs[letter - 'a'] = column + offset
                        ys[letter - 'a'] = row.toFloat()
                    }
                }
                Layout(xs, ys)
            }

            /**
             * A layout from measured centres in pixels. [unit] is the key pitch in pixels. Null unless
             * every letter a to z has a centre and the unit is positive.
             */
            fun fromPixels(centers: Map<Char, Pair<Float, Float>>, unit: Float): Layout? {
                if (unit <= 0f) return null
                val xs = FloatArray(26)
                val ys = FloatArray(26)
                for (letter in 'a'..'z') {
                    val (x, y) = centers[letter] ?: return null
                    xs[letter - 'a'] = x / unit
                    ys[letter - 'a'] = y / unit
                }
                return Layout(xs, ys)
            }
        }
    }

    /**
     * The words of one decode, best first. [literal] is set when the corner-read word is among
     * [words] although no vocabulary list and no caller word holds it: a word the user may want to save.
     */
    data class Decoded(val words: List<String>, val literal: String?)

    private val spellings: Array<String>
    /** Lowercase spelling to word index. */
    private val index: HashMap<String, Int>
    /** Index in the English list (0 is the most frequent), or [NOT_ENGLISH]. */
    private val englishRanks: IntArray
    private val hinglish: BooleanArray
    /** Each word's key sequence with repeated runs collapsed, as letter indices 0..25. */
    private val keyPaths: Array<ByteArray>
    /** Word indices by (first letter * 26 + last letter). */
    private val buckets: Array<IntArray>

    init {
        val index = HashMap<String, Int>(englishWords.size + hinglishWords.size + EXTRA_ENGLISH.size)
        val words = ArrayList<String>(englishWords.size + hinglishWords.size)
        val ranks = ArrayList<Int>(englishWords.size + hinglishWords.size)
        val roman = ArrayList<Boolean>(englishWords.size + hinglishWords.size)
        fun add(raw: String, rank: Int, isHinglish: Boolean) {
            val word = raw.trim().lowercase(Locale.ROOT)
            if (word.length !in 2..MAX_WORD_LENGTH || !word.all { it in 'a'..'z' }) return
            val existing = index[word]
            if (existing != null) {
                if (isHinglish) roman[existing] = true
                if (rank < ranks[existing]) ranks[existing] = rank
                return
            }
            index[word] = words.size
            words += word
            ranks += rank
            roman += isHinglish
        }
        englishWords.forEachIndexed { rank, word -> add(word, rank, false) }
        EXTRA_ENGLISH.forEach { add(it, EXTRA_RANK, false) }
        hinglishWords.forEach { add(it, NOT_ENGLISH, true) }

        this.index = index
        spellings = words.toTypedArray()
        englishRanks = ranks.toIntArray()
        hinglish = roman.toBooleanArray()
        keyPaths = Array(spellings.size) { collapse(spellings[it]) }
        val counts = IntArray(26 * 26)
        val usable = BooleanArray(spellings.size) { keyPaths[it].size >= 2 }
        for (word in spellings.indices) if (usable[word]) counts[bucketOf(keyPaths[word])]++
        val filled = IntArray(26 * 26)
        buckets = Array(26 * 26) { IntArray(counts[it]) }
        for (word in spellings.indices) if (usable[word]) {
            val bucket = bucketOf(keyPaths[word])
            buckets[bucket][filled[bucket]++] = word
        }
    }

    /** The number of words a glide can produce. */
    val size: Int get() = buckets.sumOf { it.size }

    /** Whether a glide can produce [word] from the built-in vocabulary (any case). */
    fun contains(word: String): Boolean {
        val found = index[word.lowercase(Locale.ROOT)] ?: return false
        return keyPaths[found].size >= 2
    }

    /** Whether [word] is in the built-in vocabulary or among [customWords] (any case). */
    fun knows(word: String, customWords: List<String> = emptyList()): Boolean =
        index.containsKey(word.lowercase(Locale.ROOT)) || customWords.any { it.equals(word, ignoreCase = true) }

    /**
     * The caller's words, prepared once per list: lowercase key paths, saved spellings, and the
     * built-in words they replace. Rebuilt only when the list (by reference, then by content) changes.
     */
    private class Custom(val source: List<String>, val hash: Int, val spellings: Array<String>, val keyPaths: Array<ByteArray>,
                         val lower: HashMap<String, Int>, val overridden: BooleanArray?)

    @Volatile private var custom: Custom? = null

    private fun customFor(words: List<String>): Custom? {
        if (words.isEmpty()) return null
        val cached = custom
        if (cached != null && (cached.source === words || (cached.hash == words.hashCode() && cached.source == words))) return cached
        val spellingsOut = ArrayList<String>(words.size)
        val paths = ArrayList<ByteArray>(words.size)
        val lower = HashMap<String, Int>(words.size * 2)
        var overridden: BooleanArray? = null
        for (raw in words) {
            val spelling = raw.trim()
            val letters = spelling.filter { it != '\'' && it != '’' }.lowercase(Locale.ROOT)
            if (letters.length !in 2..MAX_WORD_LENGTH || !letters.all { it in 'a'..'z' }) continue
            val key = spelling.lowercase(Locale.ROOT)
            if (lower.containsKey(key)) continue
            val path = collapse(letters)
            if (path.size < 2) continue
            lower[key] = spellingsOut.size
            spellingsOut += spelling
            paths += path
            val builtin = index[key]
            if (builtin != null) {
                if (overridden == null) overridden = BooleanArray(spellings.size)
                overridden[builtin] = true
            }
        }
        return Custom(words, words.hashCode(), spellingsOut.toTypedArray(), paths.toTypedArray(), lower, overridden).also { custom = it }
    }

    // Work buffers, reused by every decode. A decode runs on one thread at a time (see [decode]).
    private val userLoc = FloatArray(SAMPLES * 2)
    private val userShape = FloatArray(SAMPLES * 2)
    private val userDense = FloatArray(DENSE * 2)
    private val wordLoc = FloatArray(SAMPLES * 2)
    private val wordShape = FloatArray(SAMPLES * 2)
    private val keyXs = FloatArray(MAX_WORD_LENGTH)
    private val keyYs = FloatArray(MAX_WORD_LENGTH)
    private val alignPrev = FloatArray(DENSE)
    private val alignNext = FloatArray(DENSE)
    private val walk = FloatArray(MAX_WALK * 2)
    private val turns = FloatArray(MAX_WALK)
    private val cornerXs = FloatArray(MAX_CORNERS)
    private val cornerYs = FloatArray(MAX_CORNERS)
    private val cornerAt = IntArray(MAX_CORNERS)
    private val cornerTurn = FloatArray(MAX_CORNERS)
    private var cornerCount = 0
    private var missedNow = 0
    private val matchedRow = IntArray(MAX_WORD_LENGTH)
    private val candidateAt = IntArray(MAX_CANDIDATES)
    private val candidateStrength = FloatArray(MAX_CANDIDATES)
    private val lock = Any()

    /**
     * Up to [limit] distinct words for the path, best first. [points] holds x, y pairs in the units of
     * [layout]; [count] is the number of pairs to read. [hinglishBoost] ranks the Hinglish words as
     * common words (the user asked for Hinglish output), still behind the most frequent English words.
     * [customWords] are the user's own words, ranked as common words and returned in their saved
     * casing; every other word is lowercase. An empty list means the path is too short or matches nothing.
     */
    fun decode(
        points: FloatArray,
        count: Int = points.size / 2,
        layout: Layout = Layout.QWERTY,
        limit: Int = 3,
        hinglishBoost: Boolean = false,
        customWords: List<String> = emptyList(),
    ): List<String> = decodeDetailed(points, count, layout, limit, hinglishBoost, customWords).words

    /** [decode], and which word (if any) is an unknown corner-read word. */
    fun decodeDetailed(
        points: FloatArray,
        count: Int = points.size / 2,
        layout: Layout = Layout.QWERTY,
        limit: Int = 3,
        hinglishBoost: Boolean = false,
        customWords: List<String> = emptyList(),
    ): Decoded = synchronized(lock) {
        val none = Decoded(emptyList(), null)
        val n = minOf(count, points.size / 2)
        if (n < 2 || limit <= 0) return none
        val userLength = pathLength(points, n)
        if (userLength < MIN_PATH_UNITS) return none
        resample(points, n, userLoc, SAMPLES)
        resample(points, n, userDense, DENSE)
        normalizeShape(userLoc, userShape)
        findCorners(points, n, userLength, layout)

        val startX = points[0]; val startY = points[1]
        val endX = points[n * 2 - 2]; val endY = points[n * 2 - 1]
        val starts = nearKeys(layout, startX, startY)
        val ends = nearKeys(layout, endX, endY)
        val mine = customFor(customWords)
        val dictionarySize = spellings.size

        val bestWords = IntArray(limit) { -1 }
        val bestCosts = FloatArray(limit) { Float.MAX_VALUE }
        val bestMissed = IntArray(limit)
        /** The word's cost, or [Float.MAX_VALUE] once over [budget]; [missedNow] holds its missed corners. */
        fun cost(keys: ByteArray, rank: Float, budget: Float): Float {
            val endpoints = distance(startX, startY, layout.xs[keys[0].toInt()], layout.ys[keys[0].toInt()]) +
                distance(endX, endY, layout.xs[keys[keys.size - 1].toInt()], layout.ys[keys[keys.size - 1].toInt()])
            var floor = W_END * endpoints + W_FREQ * ln(rank + 2f)
            if (floor >= budget) return Float.MAX_VALUE
            for (i in keys.indices) {
                keyXs[i] = layout.xs[keys[i].toInt()]
                keyYs[i] = layout.ys[keys[i].toInt()]
            }
            missedNow = missedCorners(keys.size)
            floor += W_CORNER * missedNow
            if (floor >= budget) return Float.MAX_VALUE
            val geometry = geometry(keys.size, userLength, budget - floor)
            return if (geometry == Float.MAX_VALUE) Float.MAX_VALUE else floor + geometry
        }
        fun consider(id: Int, keys: ByteArray, rank: Float) {
            val cost = cost(keys, rank, bestCosts[limit - 1])
            if (cost < bestCosts[limit - 1]) insert(bestWords, bestCosts, bestMissed, id, cost, missedNow)
        }
        for (first in starts) {
            if (first < 0) continue
            for (last in ends) {
                if (last < 0) continue
                for (word in buckets[first * 26 + last]) {
                    if (mine?.overridden?.get(word) == true) continue
                    consider(word, keyPaths[word], rankOf(word, hinglishBoost))
                }
            }
        }
        if (mine != null) for (j in mine.keyPaths.indices) {
            val keys = mine.keyPaths[j]
            if (keys[0].toInt() !in starts || keys[keys.size - 1].toInt() !in ends) continue
            consider(dictionarySize + j, keys, CUSTOM_RANK)
        }

        val words = ArrayList<String>(limit)
        for (id in bestWords) if (id >= 0) words += if (id < dictionarySize) spellings[id] else mine!!.spellings[id - dictionarySize]
        val literal = literalWord(layout, startX, startY, endX, endY) ?: return Decoded(words, null)
        if (words.any { it.equals(literal, ignoreCase = true) }) return Decoded(words, null)
        val known = mine?.lower?.get(literal)?.let { mine.spellings[it] }
            ?: index[literal]?.takeIf { mine?.overridden?.get(it) != true }?.let { spellings[it] }
        val offered = known ?: literal
        // The corner-read word competes as a rare word. It leads when it fits the path better than every
        // known word or when the best known word skips two or more corners; it takes the last place when
        // the best known word skips one corner or it comes close.
        val missed = if (bestWords[0] >= 0) bestMissed[0] else Int.MAX_VALUE
        val literalCost = cost(collapse(literal), LITERAL_RANK, Float.MAX_VALUE) + W_LITERAL
        val best = bestCosts[0]
        val lead = best - literalCost
        when {
            words.isEmpty() || lead > LITERAL_LEAD || (missed >= LITERAL_FIRST_MISSES && lead > 0f) -> {
                words.add(0, offered)
                while (words.size > limit) words.removeAt(words.size - 1)
            }
            limit >= 2 && (lead > 0f || (missed >= 1 && lead > -LITERAL_MARGIN)) -> {
                while (words.size >= limit) words.removeAt(words.size - 1)
                words += offered
            }
            else -> return Decoded(words, null)
        }
        return Decoded(words, if (known == null) literal else null)
    }

    /** The word the path's corners spell, or null when it has too few. For tests and diagnostics. */
    internal fun cornerWord(points: FloatArray, count: Int = points.size / 2, layout: Layout = Layout.QWERTY): String? = synchronized(lock) {
        val n = minOf(count, points.size / 2)
        if (n < 2) return null
        val userLength = pathLength(points, n)
        if (userLength < MIN_PATH_UNITS) return null
        findCorners(points, n, userLength, layout)
        literalWord(layout, points[0], points[1], points[n * 2 - 2], points[n * 2 - 1])
    }

    private fun rankOf(word: Int, hinglishBoost: Boolean): Float {
        val english = englishRanks[word]
        if (!hinglish[word]) return english.toFloat()
        val roman = if (hinglishBoost) HINGLISH_BOOSTED_RANK else HINGLISH_RANK
        return minOf(english, roman).toFloat()
    }

    /**
     * The corners of the path, in order. Two kinds count: a turn of at least [CORNER_TURN] radians,
     * measured across [CORNER_ARM] units on each side so tremor does not count, and a turn back
     * between key rows (the path rises to a row and falls again, or the reverse, by at least
     * [ROW_SWING] of a row pitch), which catches a corner the finger rounded. Each needs [MIN_LEG]
     * units of path before and after; of two closer than that, the sharper stays. Fills [cornerXs],
     * [cornerYs] and [cornerCount].
     */
    private fun findCorners(points: FloatArray, n: Int, userLength: Float, layout: Layout) {
        cornerCount = 0
        val step = max(WALK_STEP, userLength / (MAX_WALK - 1))
        val m = minOf(MAX_WALK, (userLength / step).toInt() + 1)
        if (m < 3) return
        resample(points, n, walk, m)
        val actual = userLength / (m - 1)
        val arm = max(1, (CORNER_ARM / actual).roundToInt())
        for (i in 0 until m) turns[i] = 0f
        for (i in arm until m - arm) {
            val ax = walk[i * 2] - walk[(i - arm) * 2]; val ay = walk[i * 2 + 1] - walk[(i - arm) * 2 + 1]
            val bx = walk[(i + arm) * 2] - walk[i * 2]; val by = walk[(i + arm) * 2 + 1] - walk[i * 2 + 1]
            val la = sqrt(ax * ax + ay * ay); val lb = sqrt(bx * bx + by * by)
            if (la < 1e-4f || lb < 1e-4f) continue
            turns[i] = acos(((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f))
        }
        var found = 0
        fun candidate(at: Int, strength: Float) {
            if (found < MAX_CANDIDATES) { candidateAt[found] = at; candidateStrength[found] = strength; found++ }
        }
        // Sharp turns: the peak of each run over the threshold.
        var i = 0
        while (i < m) {
            if (turns[i] < CORNER_TURN) { i++; continue }
            var peak = i
            while (i < m && turns[i] >= CORNER_TURN) { if (turns[i] > turns[peak]) peak = i; i++ }
            candidate(peak, turns[peak])
        }
        val sharp = found
        // Row swings: a zigzag on y with a hysteresis of part of a row pitch. A swing that ran along a
        // row (its extreme is a flat stretch) holding a sharp turn is that turn; otherwise its corner
        // is the middle of the flat stretch.
        val pitch = abs(layout.ys['a' - 'a'] - layout.ys['q' - 'a']).takeIf { it > 0.3f } ?: 1f
        val swing = ROW_SWING * pitch
        val flat = ROW_FLAT * pitch
        fun y(index: Int) = walk[index * 2 + 1]
        fun pivot(at: Int) {
            val level = y(at)
            var left = at
            while (left > 0 && abs(y(left - 1) - level) <= flat) left--
            var right = at
            while (right < m - 1 && abs(y(right + 1) - level) <= flat) right++
            for (c in 0 until sharp) if (candidateAt[c] in left..right) return
            // A swing whose extreme lies on a straight stretch is tremor along a row, not a corner.
            val wide = max(1, (WIDE_ARM / actual).roundToInt())
            val before = maxOf(0, at - wide); val after = minOf(m - 1, at + wide)
            val ax = walk[at * 2] - walk[before * 2]; val ay = walk[at * 2 + 1] - walk[before * 2 + 1]
            val bx = walk[after * 2] - walk[at * 2]; val by = walk[after * 2 + 1] - walk[at * 2 + 1]
            val la = sqrt(ax * ax + ay * ay); val lb = sqrt(bx * bx + by * by)
            if (la < 1e-4f || lb < 1e-4f || acos(((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)) < WIDE_TURN) return
            candidate(at, CORNER_TURN)
        }
        var trend = 0
        var extreme = 0
        var low = 0
        var high = 0
        for (j in 1 until m) {
            val yj = y(j)
            when (trend) {
                0 -> {
                    if (yj < y(low)) low = j
                    if (yj > y(high)) high = j
                    if (y(high) - y(low) >= swing) {
                        trend = if (high > low) 1 else -1
                        val earlier = if (trend == 1) low else high
                        if (earlier > 0 && abs(y(earlier) - y(0)) >= swing) pivot(earlier)
                        extreme = if (trend == 1) high else low
                    }
                }
                1 -> if (yj > y(extreme)) extreme = j else if (y(extreme) - yj >= swing) {
                    pivot(extreme); trend = -1; extreme = j
                }
                else -> if (yj < y(extreme)) extreme = j else if (yj - y(extreme) >= swing) {
                    pivot(extreme); trend = 1; extreme = j
                }
            }
        }
        // Row swings arrive in order but after the sharp turns: sort the swing part by position.
        for (x in sharp + 1 until found) {
            val at = candidateAt[x]; val strength = candidateStrength[x]
            var y2 = x - 1
            while (y2 >= sharp && candidateAt[y2] > at) { candidateAt[y2 + 1] = candidateAt[y2]; candidateStrength[y2 + 1] = candidateStrength[y2]; y2-- }
            candidateAt[y2 + 1] = at; candidateStrength[y2 + 1] = strength
        }
        // Merge the two ordered lists, keeping legs of at least MIN_LEG and the sharper of two close corners.
        val minGap = max(1, (MIN_LEG / actual).roundToInt())
        var a = 0
        var b = sharp
        while (a < sharp || b < found) {
            val take = if (b >= found || (a < sharp && candidateAt[a] <= candidateAt[b])) a++ else b++
            val at = candidateAt[take]
            val strength = maxOf(candidateStrength[take], turns[at])
            if (at < minGap || m - 1 - at < minGap) continue
            if (cornerCount > 0 && at - cornerAt[cornerCount - 1] < minGap) {
                if (strength <= cornerTurn[cornerCount - 1]) continue
                cornerCount--
                if (cornerCount > 0 && at - cornerAt[cornerCount - 1] < minGap) continue
            }
            if (cornerCount == MAX_CORNERS) break
            cornerXs[cornerCount] = walk[at * 2]
            cornerYs[cornerCount] = walk[at * 2 + 1]
            cornerAt[cornerCount] = at
            cornerTurn[cornerCount] = strength
            cornerCount++
        }
    }

    /**
     * How many corners the word's keys ([keyXs], [keyYs], [k] of them) do not reach: the most corners
     * that can be matched, in order, each to a key within [CORNER_REACH] at or after the previous
     * corner's key, taken from the corner count. A longest-common-subsequence table, one row at a time.
     */
    private fun missedCorners(k: Int): Int {
        if (cornerCount == 0) return 0
        // matchedRow[j]: most corners matched so far with the last match at a key index <= j.
        for (j in 0 until k) matchedRow[j] = 0
        for (c in 0 until cornerCount) {
            var left = 0
            for (j in 0 until k) {
                val reach = distance(cornerXs[c], cornerYs[c], keyXs[j], keyYs[j]) <= CORNER_REACH
                val take = if (reach) matchedRow[j] + 1 else 0
                val next = maxOf(matchedRow[j], left, take)
                matchedRow[j] = next
                left = next
            }
        }
        return cornerCount - matchedRow[k - 1]
    }

    /** The word the corners spell: the key under the start, each corner and the end, repeats merged. Null when short. */
    private fun literalWord(layout: Layout, startX: Float, startY: Float, endX: Float, endY: Float): String? {
        if (cornerCount == 0) return null
        val out = StringBuilder(cornerCount + 2)
        fun put(x: Float, y: Float) {
            val letter = 'a' + nearestKey(layout, x, y)
            if (out.isEmpty() || out[out.length - 1] != letter) out.append(letter)
        }
        put(startX, startY)
        for (c in 0 until cornerCount) put(cornerXs[c], cornerYs[c])
        put(endX, endY)
        return out.toString().takeIf { it.length in MIN_LITERAL..MAX_WORD_LENGTH }
    }

    /** Location, shape, key coverage and length costs for the key centres in [keyXs] and [keyYs]; stops early once over [budget]. */
    private fun geometry(k: Int, userLength: Float, budget: Float): Float {
        var wordLength = 0f
        for (i in 1 until k) wordLength += distance(keyXs[i - 1], keyYs[i - 1], keyXs[i], keyYs[i])
        if (wordLength <= 0f) return Float.MAX_VALUE
        val lengthCost = W_LENGTH * abs(ln((userLength + 1f) / (wordLength + 1f)))
        if (lengthCost >= budget) return Float.MAX_VALUE

        resampleKeys(k, wordLength, wordLoc)
        var location = 0f
        for (i in 0 until SAMPLES) location += distance(userLoc[i * 2], userLoc[i * 2 + 1], wordLoc[i * 2], wordLoc[i * 2 + 1])
        location /= SAMPLES
        var cost = lengthCost + W_LOCATION * location
        if (cost >= budget) return Float.MAX_VALUE

        normalizeShape(wordLoc, wordShape)
        var shape = 0f
        for (i in 0 until SAMPLES) shape += distance(userShape[i * 2], userShape[i * 2 + 1], wordShape[i * 2], wordShape[i * 2 + 1])
        shape /= SAMPLES
        cost += W_SHAPE * shape
        if (cost >= budget) return Float.MAX_VALUE

        return cost + W_COVERAGE * coverage(k)
    }

    /**
     * Whether the path passes each key of the word, in order: the cheapest monotonic assignment of
     * the word's keys to points along the path, where a key costs nothing within [KEY_REACH] of its
     * point and grows with the square of the miss beyond it. A word that adds a key the finger never
     * went near pays here; a word that skips a corner the finger made pays in [missedCorners].
     */
    private fun coverage(k: Int): Float {
        for (i in 0 until DENSE) alignPrev[i] = miss(0, i)
        // Running minimum of the previous row, so each key can take any point at or after the previous key's.
        for (j in 1 until k) {
            var best = Float.MAX_VALUE
            for (i in 0 until DENSE) {
                if (alignPrev[i] < best) best = alignPrev[i]
                alignNext[i] = best + miss(j, i)
            }
            System.arraycopy(alignNext, 0, alignPrev, 0, DENSE)
        }
        var result = Float.MAX_VALUE
        for (i in 0 until DENSE) if (alignPrev[i] < result) result = alignPrev[i]
        return result
    }

    private fun miss(key: Int, point: Int): Float {
        val over = distance(keyXs[key], keyYs[key], userDense[point * 2], userDense[point * 2 + 1]) - KEY_REACH
        return if (over <= 0f) 0f else over * over
    }

    /** Equidistant samples along the word's key centres ([keyXs], [keyYs]). */
    private fun resampleKeys(k: Int, total: Float, out: FloatArray) {
        val step = total / (SAMPLES - 1)
        var segment = 0
        var segmentStart = 0f
        var segmentLength = distance(keyXs[0], keyYs[0], keyXs[1], keyYs[1])
        for (i in 0 until SAMPLES) {
            val target = if (i == SAMPLES - 1) total else step * i
            while (segment < k - 2 && segmentStart + segmentLength < target) {
                segmentStart += segmentLength
                segment++
                segmentLength = distance(keyXs[segment], keyYs[segment], keyXs[segment + 1], keyYs[segment + 1])
            }
            val t = if (segmentLength <= 0f) 0f else ((target - segmentStart) / segmentLength).coerceIn(0f, 1f)
            out[i * 2] = keyXs[segment] + (keyXs[segment + 1] - keyXs[segment]) * t
            out[i * 2 + 1] = keyYs[segment] + (keyYs[segment + 1] - keyYs[segment]) * t
        }
    }

    /** The nearest key and the others within [START_REACH] of the point, up to [MAX_END_KEYS]; -1 pads. */
    private fun nearKeys(layout: Layout, x: Float, y: Float): IntArray {
        val result = IntArray(MAX_END_KEYS) { -1 }
        val dists = FloatArray(MAX_END_KEYS) { Float.MAX_VALUE }
        for (letter in 0 until 26) {
            val d = distance(x, y, layout.xs[letter], layout.ys[letter])
            var slot = MAX_END_KEYS - 1
            if (d >= dists[slot]) continue
            while (slot > 0 && dists[slot - 1] > d) {
                dists[slot] = dists[slot - 1]; result[slot] = result[slot - 1]; slot--
            }
            dists[slot] = d; result[slot] = letter
        }
        for (slot in 1 until MAX_END_KEYS) if (dists[slot] > START_REACH) result[slot] = -1
        return result
    }

    private fun nearestKey(layout: Layout, x: Float, y: Float): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (letter in 0 until 26) {
            val d = distance(x, y, layout.xs[letter], layout.ys[letter])
            if (d < bestDistance) { bestDistance = d; best = letter }
        }
        return best
    }

    companion object {
        private const val ASSET = "spelling/english-40000.txt"
        private const val MAX_WORD_LENGTH = 24
        private const val NOT_ENGLISH = Int.MAX_VALUE
        private const val SAMPLES = 24
        private const val DENSE = 48
        private const val MIN_PATH_UNITS = 0.5f
        private const val MAX_END_KEYS = 4
        private const val START_REACH = 1.15f
        private const val KEY_REACH = 0.42f
        private const val SHAPE_MIN_SPAN = 0.75f
        /** Rank given to the chat words the frequency list lacks (ok, hi, okay...). */
        private const val EXTRA_RANK = 400
        private const val HINGLISH_RANK = 3000
        private const val HINGLISH_BOOSTED_RANK = 250
        /** Rank given to the caller's own words: as common as everyday English. */
        private const val CUSTOM_RANK = 150f

        // Corners, in key-pitch units and radians.
        private const val WALK_STEP = 0.1f
        private const val MAX_WALK = 400
        private const val CORNER_ARM = 0.5f
        private const val CORNER_TURN = 0.82f // about 47 degrees
        private const val MIN_LEG = 0.55f
        private const val CORNER_REACH = 0.85f
        private const val MAX_CORNERS = 22
        private const val MAX_CANDIDATES = 64
        /** A turn back between rows counts as a corner when the path swings this share of a row pitch each way. */
        private const val ROW_SWING = 0.45f
        /** Points within this share of a row pitch of a swing's extreme are its flat stretch. */
        private const val ROW_FLAT = 0.3f
        /** A row swing's corner must turn at least this much (radians, about 23 degrees) across this many units each side. */
        private const val WIDE_TURN = 0.4f
        private const val WIDE_ARM = 1.0f
        private const val MIN_LITERAL = 3
        private const val LITERAL_FIRST_MISSES = 2
        /** The corner-read word ranks as a word rarer than any in the list, and pays this on top. */
        private const val LITERAL_RANK = 60_000f
        private const val W_LITERAL = 0.3f
        /** The corner-read word leads when it beats the best known word by this much. */
        private const val LITERAL_LEAD = 1.0f
        /** Within this much of a best known word that skips a corner, the corner-read word is offered last. */
        private const val LITERAL_MARGIN = 0.25f

        // Cost weights, in key-pitch units. Tuned on synthetic noisy paths (see GlideDecoderTest).
        private const val W_END = 0.55f
        private const val W_LOCATION = 1.0f
        private const val W_SHAPE = 0.9f
        private const val W_COVERAGE = 2.5f
        private const val W_LENGTH = 0.6f
        private const val W_FREQ = 0.07f
        private const val W_CORNER = 0.6f

        @Volatile private var bundled: GlideDecoder? = null

        private fun collapse(word: String): ByteArray {
            val out = ByteArray(word.length)
            var size = 0
            for (char in word) {
                val key = (char - 'a').toByte()
                if (size == 0 || out[size - 1] != key) out[size++] = key
            }
            return out.copyOf(size)
        }

        private fun bucketOf(keys: ByteArray): Int = keys[0] * 26 + keys[keys.size - 1]

        private fun distance(ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = ax - bx
            val dy = ay - by
            return sqrt(dx * dx + dy * dy)
        }

        private fun pathLength(points: FloatArray, n: Int): Float {
            var total = 0f
            for (i in 1 until n) total += distance(points[i * 2 - 2], points[i * 2 - 1], points[i * 2], points[i * 2 + 1])
            return total
        }

        /** [samples] equidistant points along the first [n] points of [points], into [out]. */
        private fun resample(points: FloatArray, n: Int, out: FloatArray, samples: Int) {
            val total = pathLength(points, n)
            if (total <= 0f) {
                for (i in 0 until samples) { out[i * 2] = points[0]; out[i * 2 + 1] = points[1] }
                return
            }
            val step = total / (samples - 1)
            var segment = 0
            var segmentStart = 0f
            var segmentLength = distance(points[0], points[1], points[2], points[3])
            for (i in 0 until samples) {
                val target = if (i == samples - 1) total else step * i
                while (segment < n - 2 && segmentStart + segmentLength < target) {
                    segmentStart += segmentLength
                    segment++
                    segmentLength = distance(points[segment * 2], points[segment * 2 + 1], points[segment * 2 + 2], points[segment * 2 + 3])
                }
                val t = if (segmentLength <= 0f) 0f else ((target - segmentStart) / segmentLength).coerceIn(0f, 1f)
                out[i * 2] = points[segment * 2] + (points[segment * 2 + 2] - points[segment * 2]) * t
                out[i * 2 + 1] = points[segment * 2 + 1] + (points[segment * 2 + 3] - points[segment * 2 + 1]) * t
            }
        }

        /** Centres the samples on their mean and scales the larger side of their box to one unit. */
        private fun normalizeShape(source: FloatArray, out: FloatArray) {
            var meanX = 0f; var meanY = 0f
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in 0 until SAMPLES) {
                val x = source[i * 2]; val y = source[i * 2 + 1]
                meanX += x; meanY += y
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            meanX /= SAMPLES; meanY /= SAMPLES
            val scale = max(max(maxX - minX, maxY - minY), SHAPE_MIN_SPAN)
            for (i in 0 until SAMPLES) {
                out[i * 2] = (source[i * 2] - meanX) / scale
                out[i * 2 + 1] = (source[i * 2 + 1] - meanY) / scale
            }
        }

        private fun insert(words: IntArray, costs: FloatArray, missed: IntArray, word: Int, cost: Float, misses: Int) {
            var slot = words.size - 1
            while (slot > 0 && costs[slot - 1] > cost) {
                costs[slot] = costs[slot - 1]; words[slot] = words[slot - 1]; missed[slot] = missed[slot - 1]; slot--
            }
            costs[slot] = cost; words[slot] = word; missed[slot] = misses
        }

        /** Short chat words people swipe that the bundled frequency list does not contain. */
        private val EXTRA_ENGLISH = listOf(
            "ok", "okay", "hi", "hey", "yeah", "yep", "nope", "lol", "haha", "gonna", "wanna", "gotta",
            "thanks", "thx", "pls", "plz", "btw", "omg", "idk", "bro", "sis", "dude", "awesome", "cool",
        )

        /**
         * Common conversational Hindi written in Latin letters: pronouns, everyday verbs and their
         * usual forms, time, family, food, polite forms and chat words. Words that are also English
         * (main, the, to, par, se...) keep their English frequency; the list only adds what English lacks.
         */
        val HINGLISH: List<String> = """
            kya hai hain nahi nahin main hoon hun tum hum aur bhi acha achha accha theek thik bhai yaar kal aaj abhi
            baat bahut kuch sab kar karna karo raha rahi rahe hoga hogi gaya gayi gaye lekin kyunki kyonki matlab samajh
            samjha samjhi pata chalo chal dekho dekh suno sun bolo bol milte milo ghar kaam waqt dost pyaar pyar khush
            zaroor jarur shayad bilkul sahi galat jaldi thoda thodi zyada jyada kaisa kaisi kaise kahan kab kaun kitna
            kitne kitni mujhe tujhe usko unko isko inko apna apni apne mera meri mere tera teri tere humara hamara
            hamari tumhara tumhari wala wali wale aaya aayi aaye jana aana khana peena sona dena lena sakta sakti sakte
            chahiye padega padegi phir fir sirf magar yahan wahan log din raat samay paise paisa namaste namaskar
            dhanyavaad dhanyawad shukriya kripya maafi maaf chinta tension badiya badhiya mast zabardast ekdam pakka
            sunna bolna dekhna likhna padhna chalna baithna uthna rakhna lagna banna hona karke kiya kiye kiyi hota hoti
            hote tha thi the toh to par se ko mein ke ka ki ne ye yeh woh wo jo jab tab agar warna isliye aise waise
            jaise kisko kisne kisi koi sabhi dono teeno pehle baad andar bahar upar neeche niche paas door saath sath
            bina taraf beech shuru khatam poora pura adha aadha naya nayi naye purana bada badi bade chota choti chote
            lamba seedha sidha ulta aage peeche piche idhar udhar hamesha kabhi aksar roz rozana subah shaam dopahar
            hafte hafta mahine mahina saal ghante ghanta haan han na nai ji arre arey haina kyu kyun kaha bata batao
            bataya batana pucho poocha jao aao ruko baitho khao piyo socho samjho lagta lagti lagte laga lagi milega
            milegi mila mili chahta chahti chahte karta karti karte karenge karegi karega jaunga jaungi aaunga aaungi
            dekhte dekhenge milenge baje mummy papa maa beta beti bacha bache bhaiya didi dadi nani chacha khushi dukh
            mushkil aasan asan zindagi duniya dil mann man sapna sapne ghoomna ghumna safar khabar sach jhooth jhoot
            pagal bewakoof samajhdar mazaa maza mazedaar tasveer gaana gana filmein yaad bhool bhoolna intezaar intzaar
            milna chhodo chodo chhod rehne rehna raho rahenge bhejo bhej bheja likho likha padho padha chai paani pani
            roti sabzi daal chawal doodh mithai nashta batayi bataye bataunga bataenge batata batati batate batayenge
            bhejna bheji bheje bhejunga bhejenge bhejta bhejti bhejte bhejdo samjhe samajhna samajhta samajhti samjhaya
            samjhana samjhao samjhata samjhti dekha dekhi dekhe dekhta dekhti dekhunga dekhoge dikha dikhao dikhana
            dikhta dikhti dikhaya mile milta milti milkar milunga bola boli bole bolta bolti bolte bolenge bolunga
            bologe bolega suna suni sune sunta sunti sunte sunao sunaya sunoge padhi padhe padhai padhta padhti padhte
            likhi likhe likhta likhti likhte aaja aajao aata aati aate aaoge aaogi aayega aayegi aayenge karunga karungi
            karoge karogi karwa karwana karao karana kara rahunga rahungi rahega rahegi rahoge rehta rehti rehte reh
            jayega jayegi jayenge jaoge jaogi jata jati jate jaana jaao chala chali chale chalta chalti chalte chalenge
            chalega chalegi dega degi denge doge dunga dungi deta deti dete diya diye dijiye dedo lega legi lenge loge
            lunga lungi leta leti lete liya liye lijiye lelo honge hoge hua hui hue honi hone sakega sakegi sakoge paya
            payi paye pao chaha chahe chaho chahiya chahie khaya khayi khaye khata khati khate khaake khilao piya peeta
            peeti soya soyi soja sojao sote sota soti utha uthi utho uthao uthaya baitha baithi baithe rakho rakha rakhi
            rakhta rakhti rakhe lagao lagaya lagana lage banao banaya banana bana bani bane banta banti bhoola bhooli
            bhul bhula bhuli bhulna pucha puchi puchna poocho poochna socha sochi sochna sochta sochti jaanta jaanti
            jaante janta janti jante maloom malum kholo khola kholna bandh ruka ruki rukna roko roka bulao bulaya bulana
            bula chhoda chhodna choda pakdo pakda pakadna lao laya layi laana zaroori zaruri zarur ekdum bohot bohat
            bahot kaafi kafi bas dheere dhire turant wapas vapas alag barabar asli nakli sundar acchi achhi acche achhe
            bura buri bure ganda gandi saaf mehenga sasta garam thanda bhookh bhook pyaas neend thaka thaki bimar bimaar
            udaas naraz gussa pareshan pareshaan dukhi mazedar aap aapka aapki aapke aapko tumko humko mujhko usse unse
            isse inse mujhse tujhse humse tumse aapse uski unki iski inki uska unka iska inka uske unke iske inke humari
            humare tumhare khud voh kidhar jidhar jitna jaisa jaisi waisa waisi aisa aisi parso somvar mangalvar budhvar
            guruvar shukravar shanivar ravivar itwar behen behan doston haanji alvida daftar dukaan dukan bazaar bazar
            gaadi gadi sadak rasta shehar gaon desh aadmi aurat ladka ladki ladke bachcha bachche pati patni shaadi
            shadi parivar rishta dosti mohabbat ishq paratha samosa biryani khaana haath pair aankh aankhein naak kaan
            dawai dawa rupaye rupay kharcha kharch kamai naukri tankhwah baatein kahani sawaal sawal jawaab jawab mauka
            aasaan pareshani madad zaroorat zarurat jagah cheez cheezein samaan saman kapde kapda mazak mazaak varna
            tabhi jabki halanki waala waali waale jugaad jugad bindaas dhamaal timepass faltu bakwaas bakwas jhakaas
            paagal pehla pehli doosra doosri dusra dusri teesra teesri chaar paanch saat aath hazaar hazar acchha
            thodasa sabko sabka sabki sabse kisiko dekhlo dekhle karlo karle karlena bolde achchha achchhi achchhe
            theekhai thikhai kyabaat koibaat dhyan dhyaan khayal khyal fikar fikr pasand napasand bhagwan bhagwaan
            kismat naseeb bhabhi jiju chachi mama mami nana dada bua mausi sasural rishtedaar padosi khelna khela kheli
            khelo khelte ghuma ghumo ghoomo nahana nahaya nahao dhona dhoya pakana pakaya safai tujhko humein tumhe
            tumhein unhe unhein inhe inhein ise use unhone humne tumne maine usne isne lagega lagegi hainna
        """.trim().split(Regex("\\s+")).distinct()

        /** The shared decoder, reading the bundled list on the calling thread the first time. Off the UI thread. */
        fun load(context: Context): GlideDecoder = bundled ?: synchronized(this) {
            bundled ?: context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
                GlideDecoder(reader.readLines()).also { bundled = it }
            }
        }

        /** The shared decoder when [load] has finished; never loads and never blocks. */
        fun loaded(): GlideDecoder? = bundled

        @Volatile private var loading = false

        /** Starts loading on a low-priority background thread unless loaded or loading. Safe to call often. */
        fun preload(context: Context) {
            if (bundled != null || loading) return
            loading = true
            val app = context.applicationContext ?: context
            Thread({ try { runCatching { load(app) } } finally { loading = false } }, "odicto-glide-load").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }.start()
        }
    }
}
