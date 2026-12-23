package app.odicto.mobile.plugins

/** Tells "the user said no" from "Android no longer asks". Only the second one needs another way to give the permission. */
internal object PermissionQuestion {
    /** Nobody reads a question and answers it faster than this. */
    private const val ANSWERED_BY_A_PERSON_MS = 1_000L

    /**
     * True when Android refused without showing its question. It does so after two refusals, at once and in silence, so the
     * button that asked would seem dead. It does not report this. It does always ask when it recommends an explanation first
     * ([explainBefore]), it recommends one after a first refusal ([explainAfter]), and a silent answer takes [tookMs] far less
     * time than a person does.
     */
    fun wasNeverShown(granted: Boolean, explainBefore: Boolean, explainAfter: Boolean, tookMs: Long): Boolean =
        !granted && !explainBefore && !explainAfter && tookMs < ANSWERED_BY_A_PERSON_MS
}
