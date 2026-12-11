package app.odicto.mobile.network

/**
 * English words that speech models write in Devanagari, turned back into English spelling, on the device.
 *
 * People who speak Hindi use English words all the time, and they expect "मीटिंग" to read "meeting", not a
 * letter-by-letter spelling such as "miting". The transcription models have no option for that, so
 * [HinglishTransliterator] asks here before it uses its sound rules. Four sources, in order:
 *
 * 1. A curated list (`/hinglish/loanwords.tsv`): the Devanagari spellings of common English words, with their
 *    spelling variants. A spelling that is also an ordinary Hindi word is not in the list.
 * 2. Plurals of listed words ("टिकट्स" is "tickets") and letter-name acronyms of three letters or more ("ओटीपी" is "OTP").
 * 3. [EnglishPhonetics]: an index of English pronunciations, for words the list does not have.
 * 4. A listed word written with the other length of i or u ("रिव्यु" for "रिव्यू"), when the spelling has a mark of
 *    English.
 *
 * A word none of them knows returns null and keeps its Hinglish spelling from the sound rules. Nothing here uses
 * the network, and both files are read once, from the app's own resources.
 */
internal object EnglishLoanwords {
    private const val NUKTA = '\u093C'
    private const val HALANT = '\u094D'
    private const val ANUSVARA = '\u0902'
    private const val CHANDRABINDU = '\u0901'

    private val curated: Map<String, String> by lazy { load() }
    /** The first words of the two-word entries, so a word that starts none of them costs one set lookup. */
    private val pairHeads: Set<String> by lazy { curated.keys.mapNotNullTo(HashSet()) { key -> key.indexOf(' ').takeIf { it > 0 }?.let { key.substring(0, it) } } }

    /** Reads the word files on a background thread, so the first transcript does not wait for them. */
    fun warm() {
        Thread({ try { pairHeads.size; EnglishPhonetics.warm() } catch (_: Throwable) {} }, "odicto-loanwords").apply { isDaemon = true }.start()
    }

    /** The English spelling of one Devanagari word, or null when it is not a known English word. */
    fun lookup(word: String): String? {
        val key = normalize(word)
        if (key.isEmpty()) return null
        return listed(key) ?: EnglishPhonetics.lookup(key) ?: lengthVariant(key)
    }

    /** The list, its plurals and the acronyms, without the sound comparison. [key] is already normalized. */
    internal fun listed(key: String): String? = curated[key] ?: plural(key) ?: acronym(key)

    /**
     * Listed words by their spelling with every i and u short. A model writes "रिव्यू" and "रिव्यु", "स्कूल" and "स्कुल"
     * for the same word. A short spelling that two different listed words share is left out.
     */
    private val shortVowels: Map<String, String> by lazy {
        val map = HashMap<String, String>(curated.size * 2)
        val shared = HashSet<String>()
        for ((key, english) in curated) {
            if (key.indexOf(' ') >= 0) continue
            val short = shorten(key)
            val before = map.put(short, english)
            if (before != null && !before.equals(english, ignoreCase = true)) shared.add(short)
        }
        for (key in shared) map.remove(key)
        map
    }

    /**
     * Vowel length separates Hindi words ("पुल" is a bridge, "पूल" is a pool), so this applies only to a spelling with a
     * mark of English, and never to a word on the Hindi list. It is asked last: a spelling that is an English word by
     * its own sound ("फ्रीज" is "freeze") is not a variant of another one ("फ्रिज", "fridge").
     */
    private fun lengthVariant(key: String): String? {
        if (!EnglishPhonetics.hasEnglishMark(key) || EnglishPhonetics.isHindi(key)) return null
        return shortVowels[shorten(key)]
    }

    private fun shorten(key: String): String {
        if (key.none { it == 'ी' || it == 'ू' || it == 'ई' || it == 'ऊ' }) return key
        val out = StringBuilder(key.length)
        for (c in key) out.append(when (c) { 'ी' -> 'ि'; 'ू' -> 'ु'; 'ई' -> 'इ'; 'ऊ' -> 'उ'; else -> c })
        return out.toString()
    }

    /**
     * Two words that mean something else together: "वाई फाई" is "Wi-Fi" and "वेट लॉस" is "weight loss", while "वाई"
     * alone is "why" and "वेट" alone is "wait". Null when the list has no entry for the two.
     */
    fun pair(first: String, second: String): String? {
        val head = normalize(first)
        if (head !in pairHeads) return null
        return curated[head + " " + normalize(second)]
    }

    /**
     * One spelling for the variants a model may write: no nukta, chandrabindu as anusvara, and a half nasal before a
     * consonant as anusvara ("सेन्टर" and "सेंटर", "कम्पनी" and "कंपनी" are the same key). The nukta stays on ड़ and ढ़:
     * those are Hindi sounds of their own, so "बड़ी" never reads as "buddy".
     */
    internal fun normalize(word: String): String {
        var plain = true
        for (c in word) if (c == NUKTA || c == CHANDRABINDU || c == HALANT || c in '\u0958'..'\u095F' || c == '\u200C' || c == '\u200D') { plain = false; break }
        if (plain) return word
        if (word.indexOf(' ') >= 0) return word.split(' ').joinToString(" ") { normalize(it) }
        val out = StringBuilder(word.length)
        var i = 0
        while (i < word.length) {
            val c = word[i]
            when {
                c == NUKTA -> if (out.isNotEmpty() && (out[out.length - 1] == 'ड' || out[out.length - 1] == 'ढ')) out.append(c)
                c == '\u200C' || c == '\u200D' -> {}
                c == CHANDRABINDU -> out.append(ANUSVARA)
                c == '\u095C' || c == '\u095D' -> out.append(NUKTA_BASE[c - '\u0958']).append(NUKTA)
                c in '\u0958'..'\u095F' -> out.append(NUKTA_BASE[c - '\u0958'])
                i + 2 < word.length && word[i + 1] == HALANT && halfNasal(c, word[i + 2]) -> { out.append(ANUSVARA); i++ }
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private fun halfNasal(nasal: Char, next: Char): Boolean = when (nasal) {
        'न' -> next in "कखगघचछजझटठडढतथदधपफबभशषस"
        'म' -> next in "पफबभ"
        'ण' -> next in "टठडढ"
        'ङ' -> next in "कखगघ"
        'ञ' -> next in "चछजझ"
        else -> false
    }

    /** "टिकट्स", "फाइलें", "डॉक्टरों", "क्लासेस": a listed word with an English or a Hindi plural ending. */
    private fun plural(key: String): String? {
        for (ending in PLURAL_ENDINGS) {
            if (key.length <= ending.length + 1 || !key.endsWith(ending)) continue
            val base = curated[key.substring(0, key.length - ending.length)] ?: continue
            if (base.any { it == ' ' } || base.length < 3) continue
            val sibilant = SIBILANT_ENDINGS.any { base.endsWith(it) }
            // "ेस" and "िज" are the "-es" of a word that ends in a hiss ("क्लासेस"); on any other word they are not a plural.
            if (ending.length == 2 && ending[0] != HALANT && ending[1] != ANUSVARA && !sibilant) continue
            return when {
                sibilant -> base + "es"
                base.length > 2 && base.last() == 'y' && base[base.length - 2] !in "aeiou" -> base.dropLast(1) + "ies"
                else -> base + "s"
            }
        }
        return null
    }

    /** A word spelled only with English letter names, three or more of them: "ओटीपी" is "OTP", "एटीएम" is "ATM". */
    private fun acronym(key: String): String? {
        if (key.length < 5) return null
        val out = StringBuilder(6)
        var i = 0
        while (i < key.length) {
            val name = LETTER_NAMES.firstOrNull { key.startsWith(it.first, i) } ?: return null
            out.append(name.second)
            i += name.first.length
        }
        return if (out.length in 3..6) out.toString() else null
    }

    private fun load(): Map<String, String> {
        val map = HashMap<String, String>(8192)
        val stream = EnglishLoanwords::class.java.getResourceAsStream("/hinglish/loanwords.tsv") ?: return map
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isEmpty() || line[0] == '#') continue
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab == line.length - 1) continue
                val english = line.substring(tab + 1).trim()
                val key = normalize(java.text.Normalizer.normalize(line.substring(0, tab).trim(), java.text.Normalizer.Form.NFC))
                // The first entry for a spelling wins, so the file can list the common reading first.
                if (key.isNotEmpty() && english.isNotEmpty() && !map.containsKey(key)) map[key] = english
            }
        }
        return map
    }

    /** Precomposed nukta letters U+0958 to U+095F and their plain bases. */
    private val NUKTA_BASE = charArrayOf('क', 'ख', 'ग', 'ज', 'ड', 'ढ', 'फ', 'य')

    private val PLURAL_ENDINGS = listOf("\u094Dस", "\u094Dज", "ेस", "ेज", "िस", "िज", "ों", "ें")
    private val SIBILANT_ENDINGS = listOf("s", "x", "z", "ch", "sh")

    /** Longest names first, so "एक्स" is X and not A followed by something else. */
    private val LETTER_NAMES: List<Pair<String, Char>> = listOf(
        "डब्ल्यू" to 'W', "डबल्यू" to 'W', "डब्लू" to 'W', "डबलू" to 'W',
        "एक्स" to 'X', "क्यू" to 'Q', "जेड" to 'Z',
        "एच" to 'H', "एफ" to 'F', "एल" to 'L', "एम" to 'M', "एन" to 'N', "एस" to 'S', "आई" to 'I', "आर" to 'R', "वाई" to 'Y', "वाय" to 'Y',
        "बी" to 'B', "सी" to 'C', "डी" to 'D', "जी" to 'G', "जे" to 'J', "के" to 'K', "पी" to 'P', "टी" to 'T', "यू" to 'U', "वी" to 'V',
        "ए" to 'A', "ई" to 'E', "ओ" to 'O',
    ).sortedByDescending { it.first.length }
}
