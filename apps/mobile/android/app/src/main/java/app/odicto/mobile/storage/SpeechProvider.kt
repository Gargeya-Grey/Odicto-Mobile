package app.odicto.mobile.storage

/** Who turns speech into text in Raw and in the speech step of AI. Live has its own provider ([LiveProvider]). */
object SpeechProvider {
    const val GEMINI = "gemini"
    const val GROQ = "groq"

    /** The stored choice, or an empty string when the user has not chosen. */
    fun forStored(value: String?): String = value?.takeIf { it == GEMINI || it == GROQ } ?: ""

    /**
     * The provider a recording uses. A stored choice always wins. With nothing stored, a phone that holds a Groq key
     * and no Gemini key keeps Groq, so a user of a version before 1.11.0 dictates as before. Every other phone uses
     * Gemini. The first answer is stored ([VoicePreferences.adoptSpeechProvider]), so this second part runs once.
     */
    fun effective(stored: String?, geminiKey: Boolean, groqKey: Boolean): String =
        forStored(stored).ifEmpty { if (groqKey && !geminiKey) GROQ else GEMINI }

    /**
     * The provider of a recording and its saved key, by the rule of [effective], reading as few keys as the rule needs.
     * [key] returns the saved key of a provider, or null.
     */
    fun resolve(stored: String?, key: (String) -> String?): Pair<String, String> {
        val chosen = forStored(stored)
        if (chosen.isNotEmpty()) return chosen to key(chosen).orEmpty()
        val gemini = key(GEMINI).orEmpty()
        if (gemini.isNotEmpty()) return GEMINI to gemini
        val groq = key(GROQ).orEmpty()
        return if (groq.isNotEmpty()) GROQ to groq else GEMINI to ""
    }

    fun label(provider: String): String = if (provider == GROQ) "Groq" else "Gemini"
}
