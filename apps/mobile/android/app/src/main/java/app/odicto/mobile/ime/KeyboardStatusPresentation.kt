package app.odicto.mobile.ime

import app.odicto.mobile.dictation.DeliveryOutcome
import app.odicto.mobile.dictation.VoiceUi

/** IME-only presentation. Never owns result text, delivery, insertion or retention. */
class KeyboardStatusPresentation {
    data class Feedback(val generation: Long, val summary: String, val description: String, val deadline: Long?)
    private var generation = 0L
    private var voiceKey: String? = null
    private var source = ""
    private var feedback: Feedback? = null

    fun voice(value: VoiceUi, operation: String, now: Long, timeout: Long) {
        val key = "$operation:${value.resultId}:${value.phase}:${value.locked}"
        if (voiceKey == key) {
            // A wait may change its words ("No connection. Trying again…"). A result keeps its verdict, and only its spoken
            // detail grows when the history is written. Neither renews a deadline.
            if (source == "voice") feedback = feedback?.let {
                if (value.busy) it.copy(summary = oneLine(summary(value)), description = description(value)) else it.copy(description = value.message)
            }
            return
        }
        voiceKey = key
        val visible = value.busy || value.phase in listOf("done", "error", "notice")
        if (!visible) {
            if (source == "voice") clear()
            return
        }
        show("voice", summary(value), description(value), value.busy, now, timeout)
    }

    private fun summary(value: VoiceUi): String = when {
        value.phase == "done" -> when (value.delivery) {
            DeliveryOutcome.CONFIRMED -> "Text inserted"
            DeliveryOutcome.REJECTED_STALE -> "Not inserted · Tap Copy"
            DeliveryOutcome.TYPING_STOPPED -> "Typing stopped · Tap Copy"
            else -> "Text missing? Tap Copy"
        }
        // A recording carries a message only when something needs attention; the row still says what is happening.
        value.phase == "recording" && value.message.isBlank() -> if (value.locked) "Hands-free" else "Listening…"
        else -> value.message
    }

    private fun description(value: VoiceUi): String = value.message.ifBlank { summary(value) }
    private fun oneLine(text: String): String = text.replace(Regex("[\\r\\n]+"), " ")

    /** Every explicit action/Polish transition supersedes the already observed voice feedback. */
    fun notice(message: String, busy: Boolean, now: Long, timeout: Long) {
        show("notice", message, message, busy, now, timeout)
    }

    private fun show(owner: String, summary: String, description: String, busy: Boolean, now: Long, timeout: Long) {
        source = owner
        generation++
        feedback = if (summary.isBlank()) null else Feedback(generation,
            oneLine(summary), description, if (busy) null else now + timeout)
    }

    fun current(now: Long): Feedback? {
        if (feedback?.deadline?.let { now >= it } == true) clear()
        return feedback
    }

    fun expire(expected: Long, now: Long) {
        if (feedback?.generation == expected) current(now)
    }

    private fun clear() { generation++; feedback = null }
}
