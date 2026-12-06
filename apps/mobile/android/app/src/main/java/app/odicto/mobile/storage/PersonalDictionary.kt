package app.odicto.mobile.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The user's own words (names, Hinglish, product terms) that glide typing may produce and
 * autocorrect must leave alone.
 *
 * Device only, like the clipboard history: one JSON file in `noBackupFilesDir`, so Android backup
 * never copies it. Nothing is logged and nothing is sent. The keyboard adds a word only when the user
 * taps "+ word" in a field where typing assistance may learn (never a password, email, web address,
 * number or a field that asks for no personalized learning).
 *
 * [words] is the in-memory copy, oldest first. A change updates it at once; the file is written in
 * the background, one atomic replace per change, in order.
 */
object PersonalDictionary {
    const val MAX_WORDS = 500
    const val MIN_LENGTH = 2
    const val MAX_LENGTH = 32
    private const val FILE = "dictionary/words-v1.json"
    private const val VERSION = 1
    private val VALID = Regex("^[A-Za-z]+(?:'[A-Za-z]+)?$")

    private val mutable = MutableStateFlow<List<String>>(emptyList())
    val words: StateFlow<List<String>> = mutable.asStateFlow()
    private val loadedState = MutableStateFlow(false)
    /** True once the saved file has been read into [words]; the settings bridge waits for it before answering. */
    val ready: StateFlow<Boolean> = loadedState.asStateFlow()

    private val lock = Any()
    @Volatile private var file: File? = null
    @Volatile private var loaded = false
    /** Changes made before the file finished loading; replayed over what it held. */
    private val pending = ArrayList<(List<String>) -> List<String>>()
    private val executor: ExecutorService = newExecutor()

    private fun newExecutor(): ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "odicto-dictionary").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /** Reads the saved words off the calling thread, once per process. Safe to call often. */
    fun initialize(context: Context) {
        synchronized(lock) {
            if (file != null) return
            file = File(context.applicationContext?.noBackupFilesDir ?: context.noBackupFilesDir, FILE)
        }
        executor.execute {
            val stored = read(file ?: return@execute)
            synchronized(lock) {
                var merged = stored
                for (change in pending) merged = change(merged)
                pending.clear()
                loaded = true
                mutable.value = merged
                loadedState.value = true
                if (merged != stored) persist(merged)
            }
        }
    }

    /**
     * The word as it would be saved: trimmed, letters a to z in any case with at most one inner
     * apostrophe, [MIN_LENGTH] to [MAX_LENGTH] long. Null when it does not qualify.
     */
    fun normalize(raw: String): String? {
        val word = raw.trim().replace('’', '\'')
        if (word.length !in MIN_LENGTH..MAX_LENGTH || !VALID.matches(word)) return null
        return word
    }

    /** Whether [word] is saved, in any case. */
    fun contains(word: String): Boolean = words.value.any { it.equals(word.trim(), ignoreCase = true) }

    /**
     * Saves [word]. A word saved before in another case is replaced by this casing and moves to the
     * newest place. Past [MAX_WORDS] the oldest words go. Returns false when [word] does not qualify.
     */
    fun add(context: Context, word: String): Boolean {
        val clean = normalize(word) ?: return false
        change(context) { current ->
            val kept = current.filterNot { it.equals(clean, ignoreCase = true) } + clean
            if (kept.size > MAX_WORDS) kept.drop(kept.size - MAX_WORDS) else kept
        }
        return true
    }

    /** Removes [word] in any case. Returns false when it was not saved. */
    fun remove(context: Context, word: String): Boolean {
        val target = word.trim()
        if (!contains(target)) return false
        change(context) { current -> current.filterNot { it.equals(target, ignoreCase = true) } }
        return true
    }

    /** Removes every saved word. */
    fun clear(context: Context) = change(context) { emptyList() }

    private fun change(context: Context, update: (List<String>) -> List<String>) {
        initialize(context)
        synchronized(lock) {
            val next = update(mutable.value)
            if (!loaded) pending += update
            if (next == mutable.value) return
            mutable.value = next
            if (loaded) persist(next)
        }
    }

    /**
     * The words glide typing and autocorrect treat as the user's: [personal] first, then each
     * vocabulary hint that is one word of letters (a phrase or a term with digits is left to voice).
     * Case-insensitive duplicates keep the first casing.
     */
    fun combinedWords(personal: List<String>, vocabularyHints: List<String>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>(personal.size + vocabularyHints.size)
        for (raw in personal.asSequence() + vocabularyHints.asSequence()) {
            val word = normalize(raw) ?: continue
            if (seen.add(word.lowercase(Locale.ROOT))) out += word
        }
        return out
    }

    /** One merged list and its lowercase set, reused while neither input list changes. */
    class Combined internal constructor(val words: List<String>, val lowercase: Set<String>)

    @Volatile private var memo: Triple<List<String>, List<String>, Combined>? = null

    /** [combinedWords] of the saved words and [vocabularyHints], cached by list identity. */
    fun combinedWith(vocabularyHints: List<String>): Combined {
        val personal = words.value
        memo?.let { (p, h, combined) -> if (p === personal && h === vocabularyHints) return combined }
        val merged = combinedWords(personal, vocabularyHints)
        return Combined(merged, merged.mapTo(HashSet(merged.size * 2)) { it.lowercase(Locale.ROOT) })
            .also { memo = Triple(personal, vocabularyHints, it) }
    }

    private fun persist(snapshot: List<String>) {
        val target = file ?: return
        executor.execute { write(target, snapshot) }
    }

    private fun read(target: File): List<String> = try {
        if (!target.isFile) emptyList() else {
            val json = JSONObject(target.readText(Charsets.UTF_8))
            if (json.optInt("version") != VERSION) emptyList() else {
                val values = json.optJSONArray("words") ?: JSONArray()
                val seen = HashSet<String>()
                val out = ArrayList<String>()
                for (index in 0 until values.length()) {
                    val word = (values.opt(index) as? String)?.let(::normalize) ?: continue
                    if (seen.add(word.lowercase(Locale.ROOT))) out += word
                }
                if (out.size > MAX_WORDS) out.drop(out.size - MAX_WORDS) else out
            }
        }
    } catch (_: Exception) { emptyList() }

    /** Writes a sibling file and swaps it in, so a crash leaves the old list or the new one, never half. */
    private fun write(target: File, snapshot: List<String>) {
        try {
            target.parentFile?.mkdirs()
            val temporary = File(target.parentFile, target.name + ".tmp")
            temporary.writeText(JSONObject().put("version", VERSION).put("words", JSONArray(snapshot)).toString(), Charsets.UTF_8)
            if (!temporary.renameTo(target)) {
                // Some file systems refuse to rename over an existing file.
                target.delete()
                if (!temporary.renameTo(target)) temporary.delete()
            }
        } catch (_: Exception) {
            // The in-memory list stays; the next change tries again. Nothing about the words is logged.
        }
    }

    /** Waits for queued reads and writes. Tests only. */
    internal fun awaitIdle(timeoutMs: Long = 5_000) {
        executor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Forgets the in-memory state and the file binding, so a test starts clean. Tests only. */
    internal fun resetForTest() {
        awaitIdle()
        synchronized(lock) {
            file = null
            loaded = false
            loadedState.value = false
            pending.clear()
            mutable.value = emptyList()
            memo = null
        }
    }
}
