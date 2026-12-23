package app.odicto.mobile.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * What the bottom-right key should do for this field.
 *
 * A search box, a Go button, or Send is an editor action. Enter inserts a newline when the field
 * is multiline, when it asks for no action, when it listens to keys only (a terminal), or when it sets
 * [EditorInfo.IME_FLAG_NO_ENTER_ACTION]. An app can also name an action of its own, with its own code.
 */
internal object ImeActions {
    enum class Kind(val label: String?, val code: Int) {
        NEWLINE(null, EditorInfo.IME_ACTION_NONE),
        GO("Go", EditorInfo.IME_ACTION_GO),
        SEARCH("Search", EditorInfo.IME_ACTION_SEARCH),
        SEND("Send", EditorInfo.IME_ACTION_SEND),
        NEXT("Next", EditorInfo.IME_ACTION_NEXT),
        DONE("Done", EditorInfo.IME_ACTION_DONE),
        PREVIOUS("Prev", EditorInfo.IME_ACTION_PREVIOUS),
    }

    fun resolve(info: EditorInfo?): Kind {
        if (info == null) return Kind.NEWLINE
        val kind = resolve(info.inputType, info.imeOptions)
        return if (kind == Kind.NEWLINE && ownAction(info)) Kind.DONE else kind
    }

    /** What the app is told when the key is pressed: the code of its own action, else that of [kind]. */
    fun code(info: EditorInfo?, kind: Kind): Int = if (info != null && ownAction(info)) info.actionId else kind.code

    private fun ownAction(info: EditorInfo): Boolean =
        !info.actionLabel.isNullOrBlank() && info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0

    fun resolve(inputType: Int, imeOptions: Int): Kind {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return Kind.NEWLINE
        val multiline = inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> Kind.GO
            EditorInfo.IME_ACTION_SEARCH -> Kind.SEARCH
            EditorInfo.IME_ACTION_SEND -> Kind.SEND
            EditorInfo.IME_ACTION_NEXT -> Kind.NEXT
            EditorInfo.IME_ACTION_DONE -> Kind.DONE
            EditorInfo.IME_ACTION_PREVIOUS -> Kind.PREVIOUS
            EditorInfo.IME_ACTION_NONE -> Kind.NEWLINE
            else -> if (multiline || inputType == InputType.TYPE_NULL) Kind.NEWLINE else Kind.DONE
        }
    }

    /**
     * Whether a hold on the action key may type a new line. Only where the key shows an action and the field holds
     * more than one line of text: a one-line field (a name, a search box) keeps a new line as a hidden character.
     * `TYPE_TEXT_FLAG_IME_MULTI_LINE` does not count: it says the field is one line and asks a fullscreen keyboard
     * for more, and Odicto never shows a fullscreen editor.
     */
    fun offersNewLine(info: EditorInfo?, kind: Kind): Boolean {
        if (info == null || kind == Kind.NEWLINE) return false
        val type = info.inputType
        return type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            type and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
    }

    /** A short custom action label from the field, when it will fit on the key. */
    fun displayLabel(info: EditorInfo?, kind: Kind): String? {
        if (kind == Kind.NEWLINE) return null
        val custom = info?.actionLabel?.toString()?.trim().orEmpty()
        return if (custom.isNotEmpty() && custom.length <= 10) custom else kind.label
    }
}
