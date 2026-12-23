package app.odicto.mobile.dictation

/** Insertion channel for a dictation session: the Odicto IME, the only one. */
enum class DeliveryOutcome {
    /** The field showed the words. */
    CONFIRMED,
    /** They were sent to the app, and nothing proves that they are there. */
    ACCEPTED_UNVERIFIED,
    /** Refused before anything was sent. The field holds none of them. */
    REJECTED_STALE,
    /** Live was refused its last words. The field can hold the part that was typed before. */
    TYPING_STOPPED,
}

interface DictationTarget {
    val identity: Any get() = this
    val selectionVersion: Long get() = 0
    fun deliver(text: String): DeliveryOutcome = if (insert(text)) DeliveryOutcome.ACCEPTED_UNVERIFIED else DeliveryOutcome.REJECTED_STALE
    val id: String
    fun readSelection(): AiSelection?
    /**
     * Writes [text]. False only when it was refused before anything went to the app. After that no answer from the app
     * proves anything, neither a yes nor a no: [showsDelivered] looks.
     */
    fun insert(text: String): Boolean
    fun selectAll(): Boolean = false
    /** Puts a plain cursor at [position]. Only used to take back a highlight that Odicto itself made. */
    fun placeCursor(position: Int): Boolean = false
    /** Whether the field now shows the text of the last write, right before its cursor. False when it cannot be known. */
    suspend fun showsDelivered(): Boolean = false
    fun refresh() = Unit
    fun beginLive(): Boolean = false
    /** Shows [text] in Live's own range. With [finish] it is the last one, and false means what it means for [insert]. */
    fun writeLive(text: String, finish: Boolean): Boolean = false
    suspend fun awaitLiveReady(): Boolean = true
    fun endLive() {}
    companion object {
        const val IME = "ime"
    }
}
