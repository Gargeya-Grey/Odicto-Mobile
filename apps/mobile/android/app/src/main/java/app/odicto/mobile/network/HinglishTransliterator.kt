package app.odicto.mobile.network

import java.text.Normalizer

/**
 * Devanagari to Hinglish (Hindi in Latin script, the way people text it), on the device. Pure Kotlin, no dependencies,
 * and thread-safe.
 *
 * - Text with no Devanagari comes back as the same instance, with no allocation.
 * - Only Devanagari changes: English words, numbers, URLs, emojis, punctuation, spaces and line breaks stay verbatim.
 * - Danda and double danda become a full stop (a space before them is dropped); Devanagari digits become 0-9.
 * - Common conversational words come from a curated dictionary ("नहीं" is "nahi", not a letter-by-letter spelling).
 * - English words that a speech model wrote in Devanagari come back in English spelling ("मीटिंग" is "meeting"), from
 *   [EnglishLoanwords].
 * - Other words go through a rule engine: consonants with their nukta forms and conjuncts, vowel signs, halant,
 *   anusvara (m before p/ph/b/bh/m, else n), chandrabindu, and Hindi schwa deletion.
 * - A transliterated word at a sentence start (start of the text, or after . ! ? or a line break) is capitalized.
 */
object HinglishTransliterator {
    private const val ZWNJ = '‌'
    private const val ZWJ = '‍'
    private const val NUKTA = '़'
    private const val HALANT = '्'
    private const val ANUSVARA = 'ं'
    private const val CHANDRABINDU = 'ँ'
    private const val VISARGA = 'ः'
    private const val V_INHERENT = -1
    private const val V_NONE = -2

    fun containsDevanagari(text: CharSequence): Boolean {
        for (i in text.indices) if (text[i] in 'ऀ'..'ॿ') return true
        return false
    }

    /**
     * Returns [text] with every Devanagari word in Hinglish. [capitalizeStart] says whether the start of [text] is a
     * sentence start (false for a segment that continues an earlier sentence, as Live transcripts do).
     */
    fun toHinglish(text: String, capitalizeStart: Boolean = true): String {
        if (!containsDevanagari(text)) return text
        val out = StringBuilder(text.length + 16)
        var sentenceStart = capitalizeStart
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (isWordChar(c)) {
                var j = i + 1
                while (j < n && (isWordChar(text[j]) || (text[j] == ZWJ || text[j] == ZWNJ) && j + 1 < n && isWordChar(text[j + 1]))) j++
                // Two words that are one English expression ("वाई फाई", "वेट लॉस"): the pair is read first.
                if (j + 1 < n && (text[j] == ' ' || text[j] == '-') && isWordChar(text[j + 1])) {
                    var k = j + 2
                    while (k < n && isWordChar(text[k])) k++
                    val pair = EnglishLoanwords.pair(clean(text.substring(i, j)), clean(text.substring(j + 1, k)))
                    if (pair != null) {
                        if (sentenceStart) out.append(pair[0].uppercaseChar()).append(pair, 1, pair.length) else out.append(pair)
                        sentenceStart = false
                        i = k
                        continue
                    }
                }
                val roman = word(text.substring(i, j))
                if (roman.isNotEmpty()) {
                    if (sentenceStart) out.append(roman[0].uppercaseChar()).append(roman, 1, roman.length) else out.append(roman)
                    sentenceStart = false
                }
                i = j
                continue
            }
            when (c) {
                '।', '॥' -> {
                    while (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
                    out.append('.')
                    sentenceStart = true
                }
                '॰' -> out.append('.')
                in '०'..'९' -> { out.append('0' + (c - '०')); sentenceStart = false }
                else -> {
                    out.append(c)
                    if (c == '.' || c == '!' || c == '?' || c == '\n') sentenceStart = true
                    else if (c.isLetterOrDigit()) sentenceStart = false
                }
            }
            i++
        }
        return out.toString()
    }

    /** Letters and signs that make up a Devanagari word; danda, digits and the abbreviation sign are punctuation. */
    private fun isWordChar(c: Char) = c in 'ऀ'..'ॣ' || c in 'ॱ'..'ॿ'

    private fun clean(raw: String): String {
        val cleaned = if (raw.indexOf(ZWJ) >= 0 || raw.indexOf(ZWNJ) >= 0) raw.replace(ZWNJ.toString(), "").replace(ZWJ.toString(), "") else raw
        return Normalizer.normalize(cleaned, Normalizer.Form.NFC)
    }

    private fun word(raw: String): String {
        val key = clean(raw)
        // A Hindi word first, then an English word in English spelling, then the sound rules.
        return DICTIONARY[key] ?: EnglishLoanwords.lookup(key) ?: rules(key)
    }

    // ---- Rule engine ----

    private class Syl(@JvmField var cons: String?, @JvmField val consChar: Char, @JvmField var vowel: Int) {
        @JvmField var deleted = false
        @JvmField var nasal = '\u0000'
        @JvmField var visarga = false
        val hasVowel: Boolean get() = vowel != V_NONE && !deleted
    }

    private fun rules(w: String): String {
        val units = parse(w)
        if (units.isEmpty()) return ""
        deleteSchwas(units)
        return render(units)
    }

    private fun parse(w: String): ArrayList<Syl> {
        val units = ArrayList<Syl>(w.length)
        var i = 0
        val n = w.length
        while (i < n) {
            val c = w[i]
            val consonant = consonantOf(c)
            if (consonant != null) {
                var roman: String = consonant
                var base = c
                i++
                if (i < n && w[i] == NUKTA) { roman = nuktaOf(c) ?: roman; i++ }
                if (c in 'क़'..'य़') base = NUKTA_BASE[c - 'क़']
                val syl = Syl(roman, base, V_INHERENT)
                if (i < n && w[i] == HALANT) {
                    // ज्ञ is said "gy" in Hindi, not "jn".
                    if (c == 'ज' && i + 1 < n && w[i + 1] == 'ञ') { syl.cons = "gy"; i += 2 }
                    else { syl.vowel = V_NONE; units.add(syl); i++; continue }
                }
                if (i < n && vowelClass(w[i]) != null && isMatra(w[i])) { syl.vowel = w[i].code; i++ }
                units.add(syl)
                continue
            }
            when {
                vowelClass(c) != null && !isMatra(c) -> units.add(Syl(null, c, c.code))
                c == ANUSVARA || c == CHANDRABINDU || c == 'ऀ' -> units.lastOrNull()?.nasal = if (c == ANUSVARA) ANUSVARA else CHANDRABINDU
                c == VISARGA -> units.lastOrNull()?.visarga = true
                c == 'ॐ' -> units.add(Syl("om", c, V_NONE))
                // A stray vowel sign with no consonant (broken input): read it as its vowel.
                isMatra(c) -> units.add(Syl(null, c, c.code))
            }
            i++
        }
        return units
    }

    /** Hindi drops the inherent "a" at the end of most words and between a vowel and a consonant-vowel pair. */
    private fun deleteSchwas(units: ArrayList<Syl>) {
        val vowels = units.count { it.vowel != V_NONE }
        val lastIndex = units.lastIndex
        val last = units[lastIndex]
        if (last.cons != null && last.vowel == V_INHERENT && vowels >= 2 && last.nasal == '\u0000' && !last.visarga) {
            val prev = units[lastIndex - 1]
            // A final conjunct keeps its "a" when it ends in a semivowel (mitra, satya, shukla) or is ज्ञ (yagya).
            val keep = prev.vowel == V_NONE && last.consChar in "यरलव" || last.cons == "gy" ||
                // A final य after an i sound keeps it too (priya, bhartiya).
                last.consChar == 'य' && prev.vowel.let { it == 'ि'.code || it == 'ी'.code || it == 'इ'.code || it == 'ई'.code }
            if (!keep) last.deleted = true
        }
        // Right to left: V C(a) C V loses the middle "a" (karna, samajhna, ladka, matlab).
        for (k in lastIndex - 1 downTo 1) {
            val u = units[k]
            if (u.cons == null || u.vowel != V_INHERENT || u.deleted || u.nasal != '\u0000' || u.visarga) continue
            val prev = units[k - 1]
            val next = units[k + 1]
            val prevOpen = prev.hasVowel && prev.nasal == '\u0000' && !prev.visarga
            val nextSyllable = next.cons != null && next.hasVowel
            if (prevOpen && nextSyllable) u.deleted = true
        }
    }

    private fun render(units: ArrayList<Syl>): String {
        val out = StringBuilder(units.size * 3)
        val lastIndex = units.lastIndex
        for (k in units.indices) {
            val u = units[k]
            if (u.cons != null) out.append(u.cons)
            else if (k > 0 && (u.vowel == 'ए'.code || u.vowel == 'ई'.code && units[k - 1].vowel == V_INHERENT)) {
                // A glide between vowels, as people write it: liye, gaye, naye, gayi.
                val prev = units[k - 1].vowel
                if (prev == V_INHERENT || prev == 'ा'.code || prev == 'आ'.code || prev == 'ि'.code || prev == 'ी'.code) out.append('y')
            }
            val final = k == lastIndex
            val nasalFinal = final && u.nasal != '\u0000'
            if (u.hasVowel) out.append(vowel(u, final, nasalFinal, units.size == 1))
            if (u.nasal != '\u0000' && !(nasalFinal && u.hasVowel && u.vowel != V_INHERENT)) {
                val next = if (k < lastIndex) units[k + 1] else null
                out.append(if (u.nasal == ANUSVARA && next?.cons != null && next.consChar in "पफबभम") 'm' else 'n')
            }
            if (u.visarga) out.append('h')
        }
        return out.toString()
    }

    /** One vowel. Word-final long vowels are written short (karna, nahi, tu); a final nasal is folded in (hain, karein). */
    private fun vowel(u: Syl, final: Boolean, nasalFinal: Boolean, single: Boolean): String {
        if (u.vowel == V_INHERENT) return "a"
        val c = u.vowel.toChar()
        val shortFinal = final && !(single && u.cons == null)
        return when (vowelClass(c)) {
            'A' -> "a"
            'Ā' -> if (nasalFinal) "aan" else if (shortFinal) "a" else "aa"
            'I' -> if (nasalFinal) "in" else "i"
            'Ī' -> if (nasalFinal) "in" else if (shortFinal) "i" else "ee"
            'U' -> if (nasalFinal) "un" else "u"
            'Ū' -> if (nasalFinal) "oon" else if (shortFinal) "u" else "oo"
            'R' -> if (nasalFinal) "rin" else "ri"
            'L' -> "li"
            'E' -> if (nasalFinal) "ein" else "e"
            'Y' -> if (nasalFinal) "ain" else "ai"
            'O' -> if (nasalFinal) "on" else "o"
            'W' -> if (nasalFinal) "aun" else "au"
            else -> ""
        }
    }

    private fun isMatra(c: Char) = c in 'ऺ'..'ॏ' && c != NUKTA && c != HALANT && c != 'ऽ' ||
        c == 'ॕ' || c == 'ॖ' || c == 'ॗ' || c == 'ॢ' || c == 'ॣ'

    /** The vowel family of a vowel sign or an independent vowel, or null. */
    private fun vowelClass(c: Char): Char? = when (c) {
        'अ', 'ऄ' -> 'A'
        'आ', 'ा' -> 'Ā'
        'इ', 'ि' -> 'I'
        'ई', 'ी' -> 'Ī'
        'उ', 'ु', 'ॖ', 'ॗ' -> 'U'
        'ऊ', 'ू' -> 'Ū'
        'ऋ', 'ॠ', 'ृ', 'ॄ' -> 'R'
        'ऌ', 'ॡ', 'ॢ', 'ॣ' -> 'L'
        'ए', 'ऎ', 'ऍ', 'ॲ', 'े', 'ॆ', 'ॅ', 'ॕ', 'ऺ', 'ॎ' -> 'E'
        'ऐ', 'ै' -> 'Y'
        'ओ', 'ऒ', 'ऑ', 'ो', 'ॊ', 'ॉ', 'ऻ', 'ॏ' -> 'O'
        'औ', 'ौ' -> 'W'
        else -> null
    }

    private fun consonantOf(c: Char): String? = when (c) {
        'क' -> "k"; 'ख' -> "kh"; 'ग' -> "g"; 'घ' -> "gh"; 'ङ' -> "n"
        'च' -> "ch"; 'छ' -> "chh"; 'ज' -> "j"; 'झ' -> "jh"; 'ञ' -> "n"
        'ट' -> "t"; 'ठ' -> "th"; 'ड' -> "d"; 'ढ' -> "dh"; 'ण' -> "n"
        'त' -> "t"; 'थ' -> "th"; 'द' -> "d"; 'ध' -> "dh"; 'न' -> "n"; 'ऩ' -> "n"
        'प' -> "p"; 'फ' -> "ph"; 'ब' -> "b"; 'भ' -> "bh"; 'म' -> "m"
        'य' -> "y"; 'र' -> "r"; 'ऱ' -> "r"; 'ल' -> "l"; 'ळ' -> "l"; 'ऴ' -> "l"; 'व' -> "v"
        'श' -> "sh"; 'ष' -> "sh"; 'स' -> "s"; 'ह' -> "h"
        'क़' -> "q"; 'ख़' -> "kh"; 'ग़' -> "gh"; 'ज़' -> "z"
        'ड़' -> "d"; 'ढ़' -> "dh"; 'फ़' -> "f"; 'य़' -> "y"
        'ॹ' -> "z"; 'ॺ' -> "y"; 'ॻ' -> "g"; 'ॼ' -> "j"; 'ॾ' -> "d"; 'ॿ' -> "b"
        else -> null
    }

    /** A consonant followed by a separate nukta sign. */
    private fun nuktaOf(c: Char): String? = when (c) {
        'क' -> "q"; 'ख' -> "kh"; 'ग' -> "gh"; 'ज' -> "z"; 'ड' -> "d"; 'ढ' -> "dh"; 'फ' -> "f"; 'य' -> "y"; 'र' -> "r"
        else -> null
    }

    private val NUKTA_BASE = charArrayOf('क', 'ख', 'ग', 'ज', 'ड', 'ढ', 'फ', 'य')

    // ---- Dictionary ----

    /** High-frequency conversational words, spelled the way Hinglish is usually texted. Keys are NFC-normalized. */
    private val DICTIONARY: Map<String, String> by lazy {
        val map = HashMap<String, String>(512)
        for (entry in WORDS.split('|')) {
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            map[Normalizer.normalize(entry.substring(0, eq).trim(), Normalizer.Form.NFC)] = entry.substring(eq + 1).trim()
        }
        map
    }

    private const val WORDS =
        "मैं=main|मै=main|में=mein|मेँ=mein|हूँ=hoon|हूं=hoon|है=hai|हैं=hain|हैँ=hain|था=tha|थी=thi|थे=the|थीं=theen|" +
        "हो=ho|होगा=hoga|होगी=hogi|होंगे=honge|होता=hota|होती=hoti|होते=hote|होना=hona|होकर=hokar|हुआ=hua|हुई=hui|हुए=hue|" +
        "नहीं=nahi|नही=nahi|नहीँ=nahi|ना=na|न=na|मत=mat|क्या=kya|क्यों=kyun|क्यूँ=kyun|क्यूं=kyun|क्योंकि=kyunki|" +
        "कैसे=kaise|कैसा=kaisa|कैसी=kaisi|कहाँ=kahan|कहां=kahan|यहाँ=yahan|यहां=yahan|वहाँ=wahan|वहां=wahan|" +
        "कब=kab|जब=jab|तब=tab|अब=ab|कौन=kaun|किसको=kisko|किसे=kise|किस=kis|कितना=kitna|कितनी=kitni|कितने=kitne|" +
        "और=aur|या=ya|भी=bhi|ही=hi|तो=toh|पर=par|लेकिन=lekin|मगर=magar|बल्कि=balki|अगर=agar|कि=ki|की=ki|का=ka|के=ke|" +
        "को=ko|से=se|ने=ne|तक=tak|लिए=liye|लिये=liye|साथ=saath|बाद=baad|पहले=pehle|बहुत=bahut|बहोत=bahut|" +
        "अच्छा=achha|अच्छी=achhi|अच्छे=achhe|बुरा=bura|ठीक=theek|सही=sahi|गलत=galat|ग़लत=galat|" +
        "अभी=abhi|कभी=kabhi|सभी=sabhi|सब=sab|फिर=phir|सिर्फ=sirf|सिर्फ़=sirf|बिल्कुल=bilkul|बिलकुल=bilkul|" +
        "ज़रूर=zaroor|जरूर=zaroor|शायद=shayad|मतलब=matlab|समझ=samajh|समझा=samjha|समझे=samjhe|समझो=samjho|पता=pata|" +
        "मुझे=mujhe|मुझको=mujhko|मुझसे=mujhse|तुझे=tujhe|तुम्हें=tumhein|तुम्हे=tumhe|उन्हें=unhein|उन्हे=unhe|हमें=humein|" +
        "हमे=humein|उसे=use|इसे=ise|हम=hum|हमने=humne|तुम=tum|आप=aap|आपको=aapko|वो=woh|वह=woh|यह=yeh|ये=ye|वे=ve|" +
        "उस=us|इस=is|उन=un|इन=in|उसका=uska|उसकी=uski|उसके=uske|इसका=iska|इसकी=iski|इसके=iske|उनका=unka|उनकी=unki|" +
        "उनके=unke|हमारा=humara|हमारी=humari|हमारे=humare|तुम्हारा=tumhara|तुम्हारी=tumhari|तुम्हारे=tumhare|" +
        "आपका=aapka|आपकी=aapki|आपके=aapke|मेरा=mera|मेरी=meri|मेरे=mere|तेरा=tera|तेरी=teri|तेरे=tere|" +
        "अपना=apna|अपनी=apni|अपने=apne|कोई=koi|कुछ=kuch|किसी=kisi|लोग=log|लोगों=logon|बात=baat|बातें=baatein|" +
        "काम=kaam|दिन=din|रात=raat|सुबह=subah|शाम=shaam|कल=kal|आज=aaj|परसों=parson|समय=samay|वक़्त=waqt|वक्त=waqt|" +
        "घर=ghar|भाई=bhai|बहन=behen|माँ=maa|मां=maa|पापा=papa|यार=yaar|दोस्त=dost|प्यार=pyaar|खुश=khush|ख़ुश=khush|" +
        "ज़्यादा=zyada|ज्यादा=zyada|कम=kam|थोड़ा=thoda|थोडा=thoda|थोड़ी=thodi|जल्दी=jaldi|धीरे=dheere|" +
        "चलो=chalo|चल=chal|देखो=dekho|देख=dekh|सुनो=suno|सुन=sun|बोलो=bolo|बोल=bol|बताओ=batao|बता=bata|" +
        "मिलते=milte|मिलेंगे=milenge|मिलना=milna|मिल=mil|जाना=jana|जा=ja|जाओ=jao|जाता=jata|जाती=jati|जाते=jaate|" +
        "आना=aana|आओ=aao|आता=aata|आती=aati|आते=aate|खाना=khana|पीना=peena|सोना=sona|देना=dena|लेना=lena|" +
        "करना=karna|करो=karo|कर=kar|करके=karke|करते=karte|करता=karta|करती=karti|करें=karein|करेंगे=karenge|" +
        "करूँगा=karunga|करूंगा=karunga|किया=kiya|किये=kiye|किए=kiye|रहा=raha|रही=rahi|रहे=rahe|रहना=rehna|" +
        "गया=gaya|गई=gayi|गयी=gayi|गए=gaye|गये=gaye|आया=aaya|आई=aayi|आए=aaye|आये=aaye|दिया=diya|लिया=liya|" +
        "कहा=kaha|कहो=kaho|बोला=bola|वाला=wala|वाली=wali|वाले=wale|सकता=sakta|सकती=sakti|सकते=sakte|" +
        "चाहिए=chahiye|चाहिये=chahiye|चाहता=chahta|चाहती=chahti|पड़ेगा=padega|पड़ता=padta|लगता=lagta|लगती=lagti|" +
        "लगा=laga|लगे=lage|हाँ=haan|हां=haan|जी=ji|धन्यवाद=dhanyavaad|शुक्रिया=shukriya|नमस्ते=namaste|अरे=arre|" +
        "हिंदी=hindi|हिन्दी=hindi|भारत=bharat|ज़िंदगी=zindagi|जिंदगी=zindagi|दुनिया=duniya|पानी=paani|पैसे=paise|" +
        "पैसा=paisa|अंदर=andar|बाहर=bahar|ऊपर=upar|नीचे=neeche|आगे=aage|पीछे=peeche|सामने=saamne|पास=paas|दूर=door|" +
        "बड़ा=bada|बड़ी=badi|बड़े=bade|छोटा=chhota|छोटी=chhoti|छोटे=chhote|नया=naya|नई=nayi|नए=naye|पुराना=purana|" +
        "एक=ek|दो=do|तीन=teen|चार=chaar|पाँच=paanch|पांच=paanch|दस=das|सौ=sau|हज़ार=hazaar|हजार=hazaar|" +
        "पहला=pehla|दूसरा=doosra|आदमी=aadmi|औरत=aurat|बच्चा=bachcha|बच्चे=bachche|लड़का=ladka|लड़की=ladki|" +
        "लड़के=ladke|सच=sach|झूठ=jhooth|मुश्किल=mushkil|आसान=aasaan|ज़रा=zara|जरा=zara|बस=bas|वैसे=waise|ऐसे=aise|" +
        "ऐसा=aisa|ऐसी=aisi|वैसा=waisa|जैसे=jaise|जैसा=jaisa|इसलिए=isliye|इसीलिए=isiliye|तभी=tabhi|यही=yahi|" +
        "वही=wahi|कहीं=kahin|सोच=soch|सोचा=socha|सोचो=socho|पूछो=poochho|पूछा=poochha|बैठो=baitho|उठो=utho|" +
        "रुको=ruko|फ़ोन=phone|फोन=phone|मैसेज=message|ऑफिस=office|ऑफ़िस=office|ओके=okay|सॉरी=sorry|प्लीज़=please|" +
        "प्लीज=please|थैंक्स=thanks|टाइम=time|मीटिंग=meeting"
}
