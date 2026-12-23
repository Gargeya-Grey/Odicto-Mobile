package app.odicto.mobile.ime

/**
 * Typing habits that do not need an editor connection: when a letter should come out as a capital,
 * and when a second space should become a period.
 *
 * A held letter never changes silently: digits have their own row, and a swap nobody chose (Q
 * becoming 1) read as the key changing under the finger. Its symbol and its capital are offered in
 * a strip the user releases on (see [HoldSymbols]).
 */
internal object TypingAssist {
    private val sentenceEnd = Regex(".*[.!?]\\s+", RegexOption.DOT_MATCHES_ALL)

    /** Which letters a field wants as capitals: a name every first one, a booking code all of them. */
    enum class Capitals { NONE, SENTENCES, WORDS, CHARACTERS }

    fun shouldAutoCap(before: String, capitals: Capitals = Capitals.SENTENCES): Boolean = when (capitals) {
        Capitals.NONE -> false
        Capitals.SENTENCES -> before.isEmpty() || before.last() == '\n' || before.matches(sentenceEnd)
        Capitals.WORDS -> before.trimEnd { it in OPENING_MARKS }.let { it.isEmpty() || it.last().isWhitespace() }
        Capitals.CHARACTERS -> true
    }

    /** What is certain about the next letter once [written] is in the field. Null: the text before it must tell. */
    fun capitalAfter(written: String): Boolean? = when {
        written.endsWith("\n") || written.endsWith(". ") || written.endsWith("! ") || written.endsWith("? ") -> true
        written.lastOrNull()?.isLetterOrDigit() == true -> false
        else -> null
    }

    /** A mark that belongs to the word before it, with no space between them. */
    fun closesWord(mark: String): Boolean = mark.length == 1 && mark[0] in CLOSING_MARKS

    /** True when [before] already ends in a space that follows a letter, so the next space is ". ". */
    fun periodForSecondSpace(before: String): Boolean {
        if (before.length < 2 || !before.endsWith(' ')) return false
        return before[before.length - 2].isLetter()
    }

    private const val OPENING_MARKS = "([{\"'\u201C\u2018"
    private const val CLOSING_MARKS = ".,!?;:)]}\u2026\u201D"
}
