package app.odicto.mobile.storage

/**
 * The spoken language the user chose. Stored as the short codes the picker has always used; empty means automatic.
 * [geminiCodes] turns a choice into the BCP-47 codes Google lists for `gemini-transcribe-1` and
 * `gemini-transcribe-live-1`.
 */
object SpokenLanguage {
    const val AUTOMATIC = ""
    val codes: Set<String> = setOf(
        "en", "zh", "de", "es", "ru", "ko", "fr", "ja", "pt", "tr", "pl", "ca",
        "nl", "ar", "sv", "it", "id", "hi", "fi", "vi", "he", "uk", "el", "ms",
        "cs", "ro", "da", "hu", "ta", "no", "th", "ur", "hr", "bg", "lt", "la",
        "mi", "ml", "cy", "sk", "te", "fa", "lv", "bn", "sr", "az", "sl", "kn",
        "et", "mk", "br", "eu", "is", "hy", "ne", "mn", "bs", "kk", "sq", "sw",
        "gl", "mr", "pa", "si", "km", "sn", "yo", "so", "af", "oc", "ka", "be",
        "tg", "sd", "gu", "am", "yi", "lo", "uz", "fo", "ht", "ps", "tk", "nn",
        "mt", "sa", "lb", "my", "bo", "tl", "mg", "as", "tt", "haw", "ln", "ha",
        "ba", "jw", "su", "yue",
    )

    fun isSupported(value: String): Boolean = value == AUTOMATIC || value in codes

    fun forStored(value: Any?): String = (value as? String)?.takeIf(::isSupported) ?: AUTOMATIC

    /** Stored code to the code in Google's supported-language table (read 11 Dec 2026). A language not listed there is detected automatically. */
    private val gemini: Map<String, String> = mapOf(
        "af" to "af-ZA", "am" to "am-ET", "ar" to "ar-EG", "hy" to "hy-AM", "as" to "as-IN", "az" to "az-AZ",
        "be" to "be-BY", "bn" to "bn-IN", "bs" to "bs-BA", "bg" to "bg-BG", "my" to "my-MM", "yue" to "yue-Hant-HK",
        "ca" to "ca-ES", "km" to "km-KH", "hr" to "hr-HR", "cs" to "cs-CZ", "da" to "da-DK", "nl" to "nl-NL",
        "en" to "en-US", "et" to "et-EE", "fa" to "fa-IR", "tl" to "fil-PH", "fi" to "fi-FI", "fr" to "fr-FR",
        "gl" to "gl-ES", "ka" to "ka-GE", "de" to "de-DE", "el" to "el-GR", "gu" to "gu-IN", "ha" to "ha-NG",
        "he" to "he-IL", "hi" to "hi-IN", "hu" to "hu-HU", "is" to "is-IS", "id" to "id-ID", "it" to "it-IT",
        "ja" to "ja-JP", "jw" to "jv-ID", "kn" to "kn-IN", "kk" to "kk-KZ", "ko" to "ko-KR", "lv" to "lv-LV",
        "ln" to "ln-CD", "lt" to "lt-LT", "mk" to "mk-MK", "ms" to "ms-MY", "ml" to "ml-IN", "mt" to "mt-MT",
        "zh" to "cmn-Hans-CN", "mr" to "mr-IN", "mn" to "mn-MN", "ne" to "ne-NP", "no" to "nb-NO", "pl" to "pl-PL",
        "pt" to "pt-BR", "pa" to "pa-Guru-IN", "ro" to "ro-RO", "ru" to "ru-RU", "sr" to "sr-RS", "sd" to "sd-Arab-IN",
        "sk" to "sk-SK", "sl" to "sl-SI", "es" to "es-419", "sw" to "sw-KE", "sv" to "sv-SE", "tg" to "tg-TJ",
        "te" to "te-IN", "th" to "th-TH", "tr" to "tr-TR", "uk" to "uk-UA", "uz" to "uz-UZ", "vi" to "vi-VN",
    )

    /**
     * The `languageCodes` for one request; empty means automatic detection. With Hinglish on and Automatic, Hindi or
     * English chosen, both Hindi and Indian English are named: measured on 11 Dec 2026, that makes the models write
     * more of the spoken English words in English spelling. Any other choice is sent as chosen.
     */
    fun geminiCodes(spoken: String, hinglish: Boolean): List<String> = when {
        hinglish && (spoken == AUTOMATIC || spoken == "hi" || spoken == "en") -> listOf("hi-IN", "en-IN")
        else -> listOfNotNull(gemini[spoken])
    }
}
