package app.odicto.mobile.dictation

/** Owns one composing range. Never repositions the cursor or appends a final duplicate. */
class LiveInsertion(private val initial: AiSelection) {
    var text = ""; private set
    /** Where the cursor stands when the app shows [text]. */
    val end get() = minOf(initial.start, initial.end) + text.length
    private var wrote = false
    private var stopped = false
    fun ready(current: AiSelection?, preceding: String): Boolean {
        if (stopped) return false
        return if (!wrote) initial.matches(current) else
            current?.start == end && current.end == end && preceding == text
    }
    fun update(current: AiSelection?, preceding: String, next: String, compose: (String) -> Boolean): Boolean {
        if (stopped) return false
        if (!ready(current, preceding)) { stopped = true; return false }
        if (wrote && next == text) return true
        if (!compose(next)) { stopped = true; return false }
        text = next; wrote = true
        return true
    }
    fun stop() { stopped = true }
}
