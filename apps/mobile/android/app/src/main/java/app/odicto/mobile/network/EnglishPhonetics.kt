package app.odicto.mobile.network

/**
 * Finds the English word behind a Devanagari spelling by its sound, for words [EnglishLoanwords] does not list.
 *
 * A speech model spells a spoken English word the way Hindi writes English: "डिप्लॉयमेंट" for "deployment". The
 * spelling is regular enough to check against a pronunciation. `/hinglish/pronunciations.tsv.gz` holds the pronunciation
 * of common English words from the CMU Pronouncing Dictionary, grouped by their consonants (built by
 * `tools/hinglish/build_pronunciations.py`). [lookup] reads the consonants of the Devanagari word, takes the English
 * words with the same consonants, and accepts one only when every sound of its pronunciation is written the way Hindi
 * writes that sound ([Match]).
 *
 * Hindi words must not become English words, so the check is strict:
 *  - A word with a letter that English loanwords never use (ख घ छ झ ठ ढ ण त द ध भ ष ड़ ढ़ and others) is never looked up.
 *    English "t" and "d" are written ट and ड, so त and द alone rule out most Hindi words.
 *  - A word must look English before its sound is compared ([limit]): "रंग" sounds like "rung" and "बनकर" like
 *    "bunker", so a short word with no English mark is left to the curated list.
 *  - A short word needs an exact match; a longer one may differ in one or two unstressed vowels.
 *  - `/hinglish/hindi-words.txt` lists the Hindi words that still pass; they are never changed.
 * A word that does not pass keeps its Hinglish spelling from the sound rules.
 *
 * The rules were measured on a list of the 21,000 commonest words of Hindi film subtitles; `docs/architecture.md`
 * has the numbers.
 */
internal object EnglishPhonetics {
    private const val NO_MATCH = 99
    private val index: Map<String, String> by lazy { load() }
    private val hindi: Set<String> by lazy { loadHindi() }

    fun warm() { index.size; hindi.size }

    /** True for a word on the list of Hindi words that sound like an English one. */
    internal fun isHindi(key: String) = key in hindi

    /** A spelling Hindi words rarely have: ॉ, ै or ॅ, or two different consonants joined. */
    internal fun hasEnglishMark(key: String): Boolean {
        for (i in key.indices) {
            val c = key[i]
            if (c == 'ॉ' || c == 'ऑ' || c == 'ै' || c == 'ऐ' || c == 'ॅ' || c == 'ऍ') return true
            if (c == '\u094D' && i > 0 && i + 1 < key.length && key[i - 1] != key[i + 1]) return true
        }
        return false
    }

    /** [key] is one Devanagari word as [EnglishLoanwords.normalize] returns it. */
    fun lookup(key: String): String? = match(key, strict = true)

    /** [strict] false skips the "looks English" rules; only the list-building tool and the tests use it. */
    internal fun match(key: String, strict: Boolean): String? {
        val dev = encode(key) ?: return null
        val consonants = consonantKey(dev)
        if (consonants.length < 3) return null
        val limit = if (strict) limit(key, consonants.length) else if (consonants.length == 3) 0 else if (consonants.length == 4) 1 else 2
        if (limit < 0 || strict && key in hindi) return null
        val candidates = index[consonants] ?: return null
        var best: String? = null
        var bestCost = limit + 1
        var start = 0
        while (start < candidates.length) {
            val end = candidates.indexOf(' ', start).let { if (it < 0) candidates.length else it }
            val split = candidates.indexOf('=', start)
            if (split in (start + 1) until end) {
                val word = candidates.substring(start, split)
                // Candidates are stored commonest first, so a later one must be strictly better to win.
                val cost = Match(dev, candidates.substring(split + 1, end), word.startsWith("wh")).cost()
                if (cost < bestCost) { bestCost = cost; best = word }
            }
            start = end + 1
        }
        return best
    }

    /**
     * How far the spelling may be from the pronunciation, or -1 when the word does not look English enough to compare.
     *
     * Measured: with five or more consonants a match is an English word almost every time. With fewer, a Hindi word
     * often has the same sounds as an English one, unless the spelling has a mark of English: ॉ or ै, a consonant
     * cluster, or the endings of "-ing" and "-tion". ट or ड is a weaker mark and counts from four consonants. A
     * doubled consonant ("सम्मान", "टक्कर") is a mark of Hindi.
     */
    private fun limit(key: String, consonants: Int): Int {
        var cluster = false
        var doubled = false
        var vowelMark = false
        var retroflex = false
        for (i in key.indices) {
            val c = key[i]
            when {
                c == 'ॉ' || c == 'ऑ' || c == 'ै' || c == 'ऐ' || c == 'ॅ' || c == 'ऍ' -> vowelMark = true
                c == 'ट' || c == 'ड' -> retroflex = true
                c == '\u094D' && i > 0 && i + 1 < key.length -> if (key[i - 1] == key[i + 1]) doubled = true else cluster = true
            }
        }
        val ending = key.endsWith("शन") || consonants >= 4 && key.endsWith("िंग")
        val strong = cluster || vowelMark || ending
        val base = when {
            consonants >= 5 -> if (strong || retroflex) 2 else 1
            consonants == 4 -> if (strong || retroflex) 1 else -1
            else -> if (strong) 0 else -1
        }
        return if (doubled) base - 1 else base
    }

    /**
     * The word as one character per sound unit, or null when it has a letter English loanwords do not use.
     * k g c j t d T n p f b m y r l v S s h are consonants; A i I u U E Y(ऐ) O W(औ) Q(ऑ) are vowels (i and u short,
     * I and U long); '.' is the unwritten "a"; N is anusvara.
     */
    internal fun encode(key: String): String? {
        val out = StringBuilder(key.length + 4)
        var i = 0
        val n = key.length
        while (i < n) {
            val c = key[i]
            val consonant = CONSONANTS[c]
            if (consonant != null) {
                // ड़ and ढ़ are Hindi sounds.
                if (i + 1 < n && key[i + 1] == '\u093C') return null
                val next = if (i + 1 < n) key[i + 1] else ' '
                if (next == '\u094D') {
                    // A doubled consonant ("हैप्पी") is one sound.
                    if (!(i + 2 < n && key[i + 2] == c)) out.append(consonant)
                    i += 2
                    continue
                }
                out.append(consonant)
                val sign = SIGNS[next]
                if (sign != null) { out.append(sign); i += 2 } else { out.append('.'); i++ }
                continue
            }
            val vowel = VOWELS[c]
            when {
                vowel != null -> out.append(vowel)
                c == '\u0902' -> out.append('N')
                else -> return null
            }
            i++
        }
        return out.toString()
    }

    /** The same key the generator makes from a pronunciation: consonants only, nasals as one letter, no glides. */
    internal fun consonantKey(dev: String): String {
        val out = StringBuilder(dev.length)
        for (c in dev) when (c) {
            'm', 'N' -> out.append('n')
            else -> if (c in KEY_CONSONANTS) out.append(c)
        }
        return out.toString()
    }

    /**
     * Checks one Devanagari spelling ([dev], from [encode]) against one pronunciation ([ph], one character per phoneme
     * as the generator writes it). [cost] is 0 for the usual spelling, grows with each less usual choice, and is
     * [NO_MATCH] when some sound is not written at all the way Hindi writes it.
     */
    private class Match(private val dev: String, private val ph: String, private val wh: Boolean) {
        private val memo = IntArray((ph.length + 1) * (dev.length + 2)) { -1 }

        fun cost(): Int = at(0, 0)

        private fun isVowel(e: Int) = e in ph.indices && ph[e] in ENGLISH_VOWELS
        private fun devAt(d: Int) = if (d < dev.length) dev[d] else ' '

        private fun at(e: Int, d: Int): Int {
            if (d > dev.length) return NO_MATCH
            val slot = e * (dev.length + 2) + d
            if (memo[slot] >= 0) return memo[slot]
            val result = when {
                // Hindi does not say the unwritten "a" at the end of a word.
                e == ph.length -> if (d == dev.length || d == dev.length - 1 && dev[d] == '.') 0 else NO_MATCH
                ph[e] in ENGLISH_VOWELS -> vowel(e, d)
                else -> consonant(e, d)
            }
            memo[slot] = result
            return result
        }

        /** The Devanagari text [text] at [d], then the rest of the word. */
        private fun take(text: String, d: Int, e: Int, extra: Int): Int {
            if (!dev.startsWith(text, d)) return NO_MATCH
            return minOf(NO_MATCH, extra + at(e, d + text.length))
        }

        private fun consonant(e: Int, d: Int): Int {
            val p = ph[e]
            val next = if (e + 1 < ph.length) ph[e + 1] else ' '
            val last = e == ph.length - 1
            var best = NO_MATCH
            fun option(text: String, extra: Int = 0) {
                if (!dev.startsWith(text, d)) return
                val after = d + text.length
                // A consonant with no vowel after it in English, written without the joining sign ("इनपुट").
                val loose = if (!isVowel(e + 1) && devAt(after) == '.' && after != dev.length - 1) take(".", after, e + 1, extra + 1) else NO_MATCH
                best = minOf(best, extra + at(e + 1, after), loose)
            }
            when (p) {
                // Anusvara stands for m only before a lip sound, and for n only before another consonant. At the end
                // of a word it is the Hindi plural ("डॉक्टरों"), never an English n.
                'm' -> { option("m"); if (next in "pbf") option("N") }
                'n' -> { option("n"); if (!last && !isVowel(e + 1)) option("N") }
                // "ng": the nasal, and a written g unless a k or g follows anyway.
                'G' -> if (next == 'k' || next == 'g') { option("N"); option("n") } else { option("Ng"); option("ng") }
                'v' -> option("v")
                'w' -> { option("v"); if (e == 0 && wh) option("vh") }
                'y' -> {
                    option("y")
                    // After a consonant, "y" is written as a short i ("मिलियन"), or left to the u that follows ("रेगुलर").
                    if (e > 0 && !isVowel(e - 1)) { option("iy"); option("i"); option("Iy", 1); if (next in "U2x") option("") }
                    else option("", 1)
                }
                'j' -> { option("j"); if (next in "U2x") option("dy") }
                'z' -> { option("j"); option("s", if (last) 0 else 1) }
                'Z' -> { option("j"); option("S", 1) }
                'T' -> option("T")
                'S' -> option("S")
                'D' -> {}
                else -> option(p.toString())
            }
            return best
        }

        private fun vowel(e: Int, d: Int): Int {
            val p = ph[e]
            // Two vowels in a row are often written as one ("ड्राइंग"). An r sound is not a vowel here: "कर्ज" is not "courage".
            val afterVowel = isVowel(e - 1) && ph[e - 1] != 'R' && ph[e - 1] != 'q'
            val afterY = e > 0 && ph[e - 1] == 'y'
            var best = NO_MATCH
            fun option(text: String, extra: Int = 0) {
                if (!dev.startsWith(text, d)) return
                var after = d + text.length
                best = minOf(best, extra + at(e + 1, after))
                // After an i or e sound, Hindi writes a glide before the next vowel or r ("वीडियो", "क्लियर").
                val lastSign = if (text.isEmpty()) ' ' else text[text.length - 1]
                val next = if (e + 1 < ph.length) ph[e + 1] else ' '
                if (lastSign in "iIEY" && devAt(after) == 'y' && (isVowel(e + 1) || next == 'r')) {
                    after++
                    best = minOf(best, extra + at(e + 1, after))
                    if (next == 'r' && devAt(after) == '.') best = minOf(best, extra + at(e + 1, after + 1))
                }
            }
            when (p) {
                // "ऑ" for the vowel of "box", but "आ" before r: "कार्ड" is "card" and "कॉर्ड" is "cord".
                'a' -> { option("Q", if (e + 1 < ph.length && ph[e + 1] == 'r') 1 else 0); option("A"); option("W", 1) }
                // "ऑ" for the vowel of "boss"; "ओ" before r ("कोर्ट"). "फार्म" is "farm" before it is "form".
                'o' -> { option("Q"); option("O", if (e + 1 < ph.length && ph[e + 1] == 'r') 0 else 1); option("A", 1); option("W", 1) }
                'A' -> { option("Y"); option("A"); option("E", 1) }
                'u' -> { option("."); option("A", 1) }
                // The unstressed vowel is written as English spells it, so any vowel can stand for it.
                'x' -> {
                    option("."); option("A"); option("u", if (afterY) 0 else 1); if (afterY) option("U", 1)
                    option("i", 1); option("I", 1); option("E", 1); option("O", 1)
                    // "-ization" is said with "eye" in India.
                    if (e + 1 < ph.length && ph[e + 1] == 'z') { option("Ai", 1); option("AI", 1) }
                    option("", if (afterVowel) 0 else 2)
                }
                'R' -> { option(".r"); option("Ar", 1) }
                'q' -> { option(".r"); option("Ar"); option("Er", 1); option("ur", 1); option("Or", 1); option("r", 1) }
                'e' -> { option("E"); option("Y", 1) }
                'E' -> { option("E"); option("Y", 1) }
                // Devanagari keeps short and long i and u apart, and so does English.
                'i' -> { option("i"); option("I", 1); option("E", 1) }
                'I' -> { option("i"); option("E"); option("."); option("I", 1); option("A", 1); option("", if (afterVowel) 0 else 2) }
                '1' -> { option("I"); option("i", if (isVowel(e + 1)) 0 else 1) }
                'O' -> { option("O"); option("Q", 1) }
                'Q' -> { option("Qi"); option("QI"); option("Qy"); option("Oi"); option("OI"); option("Oy"); option("Qy."); option("Oy.") }
                'Y' -> { option("Ai"); option("AI"); option("Ay") }
                'W' -> { option("Au"); option("AU"); option("Av"); option("W"); option("AO", 1) }
                'U', '2' -> {
                    val long = p == '2'
                    option("U", if (long) 0 else 1); option("u", if (long) 1 else 0)
                    // British "new" and "tube": a y before the u, after t, d, n, s or l.
                    if (e > 0 && ph[e - 1] in "tdnsl") { option("yU", if (long) 0 else 1); option("yu", 1) }
                }
            }
            return best
        }
    }

    private fun load(): Map<String, String> {
        val map = HashMap<String, String>(40_000)
        val stream = EnglishPhonetics::class.java.getResourceAsStream("/hinglish/pronunciations.tsv.gz") ?: return map
        java.util.zip.GZIPInputStream(stream).bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isEmpty() || line[0] == '#') continue
                val tab = line.indexOf('\t')
                if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1)
            }
        }
        return map
    }

    private fun loadHindi(): Set<String> {
        val set = HashSet<String>(1024)
        val stream = EnglishPhonetics::class.java.getResourceAsStream("/hinglish/hindi-words.txt") ?: return set
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) if (line.isNotEmpty() && line[0] != '#') set.add(EnglishLoanwords.normalize(line.trim()))
        }
        return set
    }

    private const val ENGLISH_VOWELS = "aAuxoWYeRqEiI1OQU2"
    private const val KEY_CONSONANTS = "kgcjtdTnpfbrlSsh"

    /** The consonants English loanwords are written with. Every other consonant marks a Hindi word. */
    private val CONSONANTS: Map<Char, Char> = mapOf(
        'क' to 'k', 'ग' to 'g', 'च' to 'c', 'ज' to 'j', 'ट' to 't', 'ड' to 'd', 'थ' to 'T', 'न' to 'n', 'प' to 'p',
        'फ' to 'f', 'ब' to 'b', 'म' to 'm', 'य' to 'y', 'र' to 'r', 'ल' to 'l', 'व' to 'v', 'श' to 'S', 'स' to 's', 'ह' to 'h',
    )
    private val SIGNS: Map<Char, Char> = mapOf(
        'ा' to 'A', 'ि' to 'i', 'ी' to 'I', 'ु' to 'u', 'ू' to 'U', 'े' to 'E', 'ै' to 'Y', 'ॅ' to 'Y',
        'ो' to 'O', 'ौ' to 'W', 'ॉ' to 'Q',
    )
    private val VOWELS: Map<Char, Char> = mapOf(
        'अ' to '.', 'आ' to 'A', 'इ' to 'i', 'ई' to 'I', 'उ' to 'u', 'ऊ' to 'U', 'ए' to 'E', 'ऐ' to 'Y', 'ऍ' to 'Y',
        'ओ' to 'O', 'औ' to 'W', 'ऑ' to 'Q',
    )
}
