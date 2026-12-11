package app.odicto.mobile.storage

object LiveProvider {
    const val GEMINI = "gemini"
    const val OPENAI = "openai"
    /** The only Gemini Live transcription model. Every other stored id, the retired `gemini-3.5-transcribe-live` included, reads as this one. */
    const val DEFAULT_GEMINI_MODEL = "gemini-transcribe-live-1"
    val geminiModels = setOf(DEFAULT_GEMINI_MODEL)
    const val DEFAULT_OPENAI_MODEL = "gpt-live-transcribe"
    val openaiModels = setOf(DEFAULT_OPENAI_MODEL, "gpt-realtime-whisper")

    fun forStored(value: String?): String = value?.takeIf { it == GEMINI || it == OPENAI } ?: GEMINI
    fun geminiModelForStored(value: String?): String = value?.takeIf { it in geminiModels } ?: DEFAULT_GEMINI_MODEL
    fun openaiModelForStored(value: String?): String = value?.takeIf { it in openaiModels } ?: DEFAULT_OPENAI_MODEL
}
