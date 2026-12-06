package app.odicto.mobile.ime

/**
 * The symbol each letter key types when it is held.
 *
 * One map for both places a symbol lives: a letter's symbol is the key at the same position on the
 * 123 page, so learning either one teaches the other. The order follows the symbol layout most
 * Android users already know. The two lower rows, nearest the thumbs, hold the most used marks.
 */
internal object HoldSymbols {
    val TOP_ROW = listOf("%", "\\", "|", "=", "[", "]", "<", ">", "{", "}")
    val HOME_ROW = listOf("@", "#", "$", "_", "&", "-", "+", "(", ")")
    val BOTTOM_ROW = listOf("*", "\"", "'", ":", ";", "!", "?")

    private val byLetter: Map<Char, String> =
        ("qwertyuiop".toList().zip(TOP_ROW) + "asdfghjkl".toList().zip(HOME_ROW) + "zxcvbnm".toList().zip(BOTTOM_ROW)).toMap()

    fun symbolFor(letter: String): String? = letter.singleOrNull()?.let { byLetter[it.lowercaseChar()] }

    /** What a hold on a key that just typed [typed] offers: its symbol first, then its capital. */
    fun choices(typed: String): List<String> {
        val symbol = symbolFor(typed) ?: return emptyList()
        return if (typed[0].isLowerCase()) listOf(symbol, typed.uppercase()) else listOf(symbol)
    }

    /**
     * Where each choice sits in a strip of cells. The first choice goes in [home], the cell under the
     * finger, so a release without a slide always gives it, also when the strip was pushed sideways
     * to stay on screen.
     */
    fun arrange(choices: List<String>, home: Int): List<String> {
        if (choices.isEmpty()) return choices
        val at = home.coerceIn(0, choices.size - 1)
        val rest = choices.drop(1).iterator()
        return List(choices.size) { index -> if (index == at) choices[0] else rest.next() }
    }
}
