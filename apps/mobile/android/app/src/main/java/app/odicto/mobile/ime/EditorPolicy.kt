package app.odicto.mobile.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.odicto.mobile.BuildConfig

/**
 * Which editor each capability may act in.
 *
 * Voice keeps its conservative rule set, because dictation is the one capability that can move text
 * nobody can see being typed. Ordinary typing is allowed wherever a keyboard is expected to work,
 * including numeric and phone fields, so refusing those would leave the user with no way to enter
 * their own account number. Emoji and clipboard sit between the two: they write into the editor, so
 * they stay out of password fields and anything marked as not wanting personalized learning.
 */
object EditorPolicy {
    /** Voice dictation. Unchanged: text fields only, and never secure, numeric, or phone. */
    fun permits(info: EditorInfo?): Boolean {
        if (info == null) return false
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return false
        val inputType = info.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        if (inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (inputClass == InputType.TYPE_CLASS_TEXT && variation in setOf(
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            )) return false
        return inputClass == InputType.TYPE_CLASS_TEXT
    }

    /**
     * Whether the keyboard may show its letter and symbol pages here. A keyboard that refuses a
     * numeric field would strand the user, so numeric, phone, and datetime fields are allowed; a
     * password field still gets a keyboard, but only one that cannot see what is typed into it.
     */
    fun manualPermits(info: EditorInfo?): Boolean {
        if (info == null) return false
        return !isPasswordField(info) && !refusesLearning(info)
    }

    /**
     * A field in Odicto's own app. It shares the keyboard's main thread, so it cannot answer
     * editor reads (see [OwnEditorConnection]): typing works there, but nothing that reads it.
     */
    fun ownEditor(info: EditorInfo?): Boolean = info?.packageName == BuildConfig.APPLICATION_ID

    /**
     * A terminal or a remote screen. It holds no text that could be changed and listens to keys only, so Backspace
     * and Enter go out as keys.
     */
    fun keysOnly(info: EditorInfo?): Boolean = info?.inputType == InputType.TYPE_NULL

    /** Typing assistance reads the editor, so it stays out of fields that cannot answer reads. */
    fun typingAssistPermits(info: EditorInfo?): Boolean =
        info != null && manualPermits(info) && !ownEditor(info) &&
            (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT

    /**
     * A capital at the start of a sentence belongs in prose, not in an identifier. An email address,
     * a web address or a filter never gets one. Neither does a field that asks for no suggestions
     * (the usual mark of a user name or a code), unless it asks for capitals itself or is a search box.
     */
    fun autoCapPermits(info: EditorInfo?): Boolean {
        if (info == null || !typingAssistPermits(info)) return false
        val type = info.inputType
        when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_FILTER -> return false
        }
        val asksForCapitals = type and (InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS or
            InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0
        val search = (info.imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEARCH
        return type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0 || asksForCapitals || search
    }

    /** Which capitals the field gets by itself. A field that asks for none in particular gets those of a sentence. */
    internal fun capitals(info: EditorInfo?): TypingAssist.Capitals = when {
        info == null || !autoCapPermits(info) -> TypingAssist.Capitals.NONE
        info.inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> TypingAssist.Capitals.CHARACTERS
        info.inputType and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 -> TypingAssist.Capitals.WORDS
        else -> TypingAssist.Capitals.SENTENCES
    }

    /** Spelling is opt-in prose/search assistance, never an edit to an identifier or protected field. */
    fun autocorrectPermits(info: EditorInfo?): Boolean {
        if (!typingAssistPermits(info) || info == null) return false
        // Search apps can provide their own query completions while asking the IME not to show
        // candidates. Honor the user's local spelling opt-in in an ordinary search field; this
        // presentation flag is not a protected-field signal. The variation checks still apply.
        val search = (info.imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEARCH
        if (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 && !search) return false
        return (info.inputType and InputType.TYPE_MASK_VARIATION) in setOf(
            InputType.TYPE_TEXT_VARIATION_NORMAL,
            InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        )
    }

    /**
     * Glide (swipe) typing writes whole dictionary words and reads the character before them, so it
     * follows the spelling rule exactly: prose and search fields only. Never a password, number,
     * phone, email, web address, filter, name or address field, a field that asks not to learn from
     * typing, Odicto's own fields, or a field that asks for no suggestions unless it is a search box.
     * The keyboard adds the rest: the letters page only, the user's switch, and no voice or Polish work.
     */
    fun glidePermits(info: EditorInfo?): Boolean = autocorrectPermits(info)

    /** Emoji and clipboard both write text, so they are refused wherever voice is. */
    fun clipboardPermits(info: EditorInfo?): Boolean = permits(info)

    fun emojiPermits(info: EditorInfo?): Boolean = permits(info)

    /**
     * Why a capability cannot be used here, in words the user can act on, or null when it is allowed.
     *
     * A bare "not available" was reported as a bug because it read like the feature was missing. The
     * refusal almost always depends on the field, so the field is named.
     */
    fun clipboardRefusal(info: EditorInfo?): String? = refusal(info, "Clipboard")

    /**
     * [connected] is true when the keyboard still has a live input connection. The cached editor
     * info can be cleared while that connection is still the focused field, and emoji must not
     * pretend the field went away.
     */
    fun emojiRefusal(info: EditorInfo?, connected: Boolean = false): String? {
        if (info == null) return if (connected) null else "Emoji needs a focused text field."
        return refusal(info, "Emoji")
    }

    fun voiceRefusal(info: EditorInfo?): String? = refusal(info, "Voice")

    private fun refusal(info: EditorInfo?, feature: String): String? {
        if (info == null) return "$feature needs a focused text field."
        if (isPasswordField(info)) return "$feature is off in password fields."
        if (refusesLearning(info)) return "$feature is off in fields that ask not to learn from typing."
        val inputClass = info.inputType and InputType.TYPE_MASK_CLASS
        if (inputClass == InputType.TYPE_CLASS_NUMBER) return "$feature is off in number fields. You can still type."
        if (inputClass == InputType.TYPE_CLASS_PHONE) return "$feature is off in phone-number fields. You can still type."
        if (inputClass == InputType.TYPE_CLASS_DATETIME) return "$feature is off in date and time fields. You can still type."
        if (inputClass != InputType.TYPE_CLASS_TEXT) return "$feature is off in this kind of field. You can still type."
        return null
    }

    /**
     * A password field is still typeable, but nothing may read it back: no clipboard, no emoji
     * preview, and no surrounding text. A password variant is detected from the input type because
     * an IME is not told separately.
     */
    fun isPasswordField(info: EditorInfo?): Boolean {
        val inputType = info?.inputType ?: return false
        if (inputClass(inputType) != InputType.TYPE_CLASS_TEXT) return false
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> true
            else -> false
        }
    }

    private fun refusesLearning(info: EditorInfo): Boolean =
        (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    private fun inputClass(inputType: Int) = inputType and InputType.TYPE_MASK_CLASS

}
