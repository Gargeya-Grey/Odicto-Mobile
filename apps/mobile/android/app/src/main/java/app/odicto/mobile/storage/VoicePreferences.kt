package app.odicto.mobile.storage

import app.odicto.mobile.dictation.PromptMode
import android.content.Context
import androidx.datastore.preferences.core.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** OpenRouter's free Gemma 4 26B A4B: a fast mixture-of-experts model with reasoning off by default. */
const val DEFAULT_OPENROUTER_MODEL = "google/gemma-4-26b-a4b-it:free"
const val DEFAULT_POLISH_MODEL = DEFAULT_OPENROUTER_MODEL
const val DEFAULT_GEMINI_POLISH_MODEL = "gemini-3.8-flash"

/** OpenRouter delisted Laguna XS 2.1, so a saved slug would fail with 404. Read it as the current free default. */
internal val RETIRED_OPENROUTER_MODELS = setOf("poolside/laguna-xs-2.1", "poolside/laguna-xs-2.1:free")

/** The stored model, with a retired OpenRouter slug replaced; every other value is kept as saved. */
internal fun migrateRetiredModel(stored: String?): String? =
    if (stored in RETIRED_OPENROUTER_MODELS) DEFAULT_OPENROUTER_MODEL else stored

/**
 * Keyboard feel settings.
 *
 * [hapticLevel] replaces the old boolean so the user can pick a strength, and [keySize] plus
 * [keyFont] let the grid match personal preference. [pinnedEmoji] is the user's favourites row.
 */
data class KeySettings(
    val hapticLevel: Int = 2,
    val keySize: String = "medium",
    val keyFont: String = "instrument",
    val pinnedEmoji: List<String> = emptyList(),
    val recentEmoji: List<String> = emptyList(),
    val pinnedClips: List<String> = emptyList(),
    val clipHistory: List<String> = emptyList(),
    val tapTolerance: Int = 2,
    val autocorrectEnabled: Boolean = false,
    /** On-device glide (swipe) typing over the bundled dictionary. */
    val glideTypingEnabled: Boolean = true,
) {
    companion object {
        const val SIZE_SMALL = "small"
        const val SIZE_MEDIUM = "medium"
        const val SIZE_LARGE = "large"
        const val FONT_SYSTEM = "system"
        /** Instrument Sans, the brand face shared with the app screens. */
        const val FONT_BRAND = "instrument"
        /** Retired key faces. A stored "sansflex" or "lora" value is read as the brand face. */
        const val FONT_FLEX = "sansflex"
        const val FONT_LORA = "lora"
        val SIZES = listOf(SIZE_SMALL, SIZE_MEDIUM, SIZE_LARGE)
        val FONTS = listOf(FONT_SYSTEM, FONT_BRAND)

        /**
         * The key face to use for a stored value. Lora, then Google Sans Flex, were earlier faces;
         * both read as the brand face now. Only a deliberate, recorded "system" choice stays off it.
         */
        fun resolveFont(stored: String?, choiceRecorded: Boolean): String =
            if (stored == FONT_SYSTEM && choiceRecorded) FONT_SYSTEM else FONT_BRAND
    }
}

data class VoiceSettings(
    val enabled: Boolean = false,
    val mode: String = "raw",
    val provider: String = "gemini",
    val model: String = "",
    val haptics: Boolean = true,
    val x: Int = -1,
    val y: Int = -1,
    /**
     * Where the floating microphone sits as a share (0..1,000,000, so a pixel is never lost to rounding) of the room it can move in, so it keeps its
     * place across rotation, display-size changes and unfolding. -1 until the user places it; x and y are
     * the pixel position of the same placement and are only used when these are missing.
     */
    val anchorX: Int = -1,
    val anchorY: Int = -1,
    val liveModel: String = LiveProvider.DEFAULT_GEMINI_MODEL,
    val liveProvider: String = LiveProvider.GEMINI,
    /** The speech provider for Raw and AI; empty until the user chooses ([SpeechProvider.effective] decides then). */
    val speechProvider: String = "",
    val openaiLiveModel: String = LiveProvider.DEFAULT_OPENAI_MODEL,
    val spokenLanguage: String = SpokenLanguage.AUTOMATIC,
    val vocabularyHints: List<String> = emptyList(),
    val systemPrompt: String = "",
    /** "append" adds [systemPrompt] after Odicto's rules; "replace" uses it instead. See [app.odicto.mobile.dictation.PromptMode]. */
    val systemPromptMode: String = "append",
    val polishProvider: String = "openrouter",
    val polishModel: String = DEFAULT_POLISH_MODEL,
    val polishSystemPrompt: String = "",
    val polishSystemPromptMode: String = "append",
    val showTextPreview: Boolean = true,
    val paused: Boolean = false,
    /** Hindi in Latin script with English words in English spelling: converted on the device from what Gemini or OpenAI wrote. */
    val hinglishOutput: Boolean = false,
    val keys: KeySettings = KeySettings(),
    /** True only for Polish settings obtained from a successful DataStore read. */
    val polishSettingsReadable: Boolean = false,
)

object VoicePreferences {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(VoiceSettings())
    val state = mutable.asStateFlow()
    /** False until DataStore has emitted once, so callers never act on the default settings of a fresh process. */
    private val loaded = MutableStateFlow(false)
    val ready = loaded.asStateFlow()
    private var started = false
    /** One write after the other. */
    private val writes = Mutex()
    /** Changes that show already and are not in the file yet. Read and changed only while holding [shown]. */
    private var waiting = 0
    /** What shows and [waiting] change together: a tap between "nothing waits" and "show the file" would be hidden again. */
    private val shown = Any()
    /** Test seam for a stream that fails before it can emit. */
    internal var stream: (Context) -> Flow<Preferences> = { it.dataStore.data }

    /** Pins are capped so the favourites row always fits without scrolling. */
    const val MAX_PINNED = 5
    const val MAX_RECENT = 16
    const val MAX_CLIPS = 50
    const val HAPTIC_OFF = 0
    const val DEFAULT_LEVEL = 2

    /**
     * The strength the whole app uses. A store written before the levels existed only has the
     * boolean, so `false` means off and `true` means the old default rather than off.
     */
    fun levelOf(settings: VoiceSettings): Int {
        if (settings.keys.hapticLevel == DEFAULT_LEVEL && !settings.haptics) return HAPTIC_OFF
        return settings.keys.hapticLevel
    }

    fun toleranceOf(settings: VoiceSettings): Int = settings.keys.tapTolerance.coerceIn(0, 2)

    @Synchronized fun initialize(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        // An unreadable store must still release ready; otherwise the overlay waits on it forever.
        scope.launch { observe(stream(app), mutable, loaded) { waiting > 0 } }
    }

    /**
     * Follows the file. While [held] says so, changes that show already still wait to be written, and what the file says is
     * older than what the user chose.
     */
    internal suspend fun observe(
        source: Flow<Preferences>, snapshot: MutableStateFlow<VoiceSettings>, isReady: MutableStateFlow<Boolean>, held: () -> Boolean = { false },
    ) {
        source
            .map { it to true }
            .catch { emit(emptyPreferences() to false) }
            .collect { (preferences, storeReadable) ->
                val stored = read(preferences, storeReadable)
                synchronized(shown) { if (!isReady.value || !held()) snapshot.value = stored }
                isReady.value = true
            }
    }

    /** The settings as the file has them; what is missing or unknown reads as its default. */
    private fun read(preferences: Preferences, storeReadable: Boolean = true): VoiceSettings {
        val haptics = preferences[booleanPreferencesKey("voice_haptics")] ?: true
        val savedPrompt = preferences[stringPreferencesKey("voice_system_prompt")] ?: ""
        val savedPolishPrompt = preferences[stringPreferencesKey("voice_polish_system_prompt")]?.takeIf { it.length <= 8_000 } ?: ""
        val rawPolishProvider = preferences.asMap().entries.firstOrNull { it.key.name == "voice_polish_provider" }?.value
        val polishProvider = (rawPolishProvider as? String)?.takeIf { it == "gemini" || it == "openrouter" }
        val polishSettingsReadable = storeReadable && (rawPolishProvider == null || polishProvider != null)
        val fontChoiceRecorded = preferences[booleanPreferencesKey("voice_key_font_migrated")] ?: false
        val rawFont = preferences[stringPreferencesKey("voice_key_font")]
        val keyFont = KeySettings.resolveFont(rawFont, fontChoiceRecorded)
        return VoiceSettings(
            enabled = preferences[booleanPreferencesKey("voice_enabled")] ?: false,
            mode = preferences[stringPreferencesKey("voice_mode")] ?: "raw",
            provider = preferences[stringPreferencesKey("voice_provider")]
                ?.takeIf { it == "gemini" || it == "openrouter" } ?: "gemini",
            model = migrateRetiredModel(preferences[stringPreferencesKey("voice_model")]) ?: "",
            haptics = haptics,
            x = preferences[intPreferencesKey("voice_x")] ?: -1,
            y = preferences[intPreferencesKey("voice_y")] ?: -1,
            anchorX = readAnchor(preferences, "voice_anchor_fx", "voice_anchor_x"),
            anchorY = readAnchor(preferences, "voice_anchor_fy", "voice_anchor_y"),
            liveModel = LiveProvider.geminiModelForStored(preferences[stringPreferencesKey("voice_live_model")]),
            liveProvider = LiveProvider.forStored(preferences.asMap().entries.firstOrNull { it.key.name == "voice_live_provider" }?.value as? String),
            speechProvider = SpeechProvider.forStored(preferences.asMap().entries.firstOrNull { it.key.name == "voice_speech_provider" }?.value as? String),
            openaiLiveModel = LiveProvider.openaiModelForStored(preferences.asMap().entries.firstOrNull { it.key.name == "voice_openai_live_model" }?.value as? String),
            spokenLanguage = SpokenLanguage.forStored(preferences.asMap().entries.firstOrNull { it.key.name == "voice_spoken_language" }?.value),
            vocabularyHints = VocabularyHints.forStored(preferences.asMap().entries.firstOrNull { it.key.name == "voice_vocabulary_hints" }?.value),
            systemPrompt = savedPrompt,
            systemPromptMode = PromptMode.forStored(preferences[stringPreferencesKey("voice_system_prompt_mode")], savedPrompt).wire,
            polishProvider = polishProvider ?: "openrouter",
            polishModel = migrateRetiredModel(preferences[stringPreferencesKey("voice_polish_model")])
                ?.takeIf { it.isNotBlank() && it.length <= 200 } ?: DEFAULT_POLISH_MODEL,
            polishSystemPrompt = savedPolishPrompt,
            polishSystemPromptMode = PromptMode.forStored(preferences[stringPreferencesKey("voice_polish_system_prompt_mode")], savedPolishPrompt).wire,
            polishSettingsReadable = polishSettingsReadable,
            showTextPreview = preferences[booleanPreferencesKey("voice_show_text_preview")] ?: true,
            paused = preferences[booleanPreferencesKey("voice_paused")] ?: false,
            hinglishOutput = preferences[booleanPreferencesKey("voice_hinglish_output")] ?: false,
            keys = KeySettings(
                // A store written before levels existed only has the boolean.
                hapticLevel = (preferences[intPreferencesKey("voice_haptic_level")]
                    ?: if (haptics) DEFAULT_LEVEL else HAPTIC_OFF).coerceIn(HAPTIC_OFF, 3),
                keySize = preferences[stringPreferencesKey("voice_key_size")]
                    ?.takeIf { it in KeySettings.SIZES } ?: KeySettings.SIZE_MEDIUM,
                keyFont = keyFont,
                tapTolerance = ((preferences.asMap().entries.firstOrNull { it.key.name == "voice_tap_tolerance" }?.value as? Int) ?: 2).coerceIn(0, 2),
                autocorrectEnabled = preferences[booleanPreferencesKey("voice_autocorrect_enabled")] ?: false,
                glideTypingEnabled = preferences[booleanPreferencesKey("voice_glide_typing_enabled")] ?: true,
                pinnedEmoji = readList(preferences, "voice_pinned_emoji", SEPARATOR, MAX_PINNED),
                recentEmoji = readList(preferences, "voice_recent_emoji", SEPARATOR, MAX_RECENT),
                pinnedClips = readList(preferences, "voice_pinned_clips", CLIP_SEPARATOR, MAX_PINNED),
                clipHistory = readList(preferences, "voice_clip_history", CLIP_SEPARATOR, MAX_CLIPS),
            ),
        )
    }

    /** The fine share, or the older thousandths share scaled up, so an existing placement is kept. */
    private fun readAnchor(preferences: Preferences, fine: String, legacy: String): Int =
        preferences[intPreferencesKey(fine)]?.coerceIn(-1, 1_000_000)
            ?: (preferences[intPreferencesKey(legacy)] ?: -1).coerceIn(-1, 1000).let { if (it < 0) -1 else it * 1000 }

    /**
     * Stores [provider] as the speech provider when nothing is stored yet; a stored choice is never changed. Called the
     * first time the app opens or records after an update, so from then on only the user's tap changes the provider:
     * saving or removing a key cannot.
     */
    suspend fun adoptSpeechProvider(context: Context, provider: String) {
        val value = SpeechProvider.forStored(provider).ifEmpty { return }
        val key = stringPreferencesKey("voice_speech_provider")
        context.applicationContext.dataStore.edit { p -> if (SpeechProvider.forStored(p[key]).isEmpty()) p[key] = value }
    }

    /** Replaces every setting. */
    suspend fun save(context: Context, value: VoiceSettings) = change(context) { value }

    /**
     * Changes what [transform] changes, on top of what the file holds at that moment, and returns when it is stored. The app,
     * the keyboard, the floating microphone and the tile all write here, so writing back a whole older copy would undo what
     * another one just changed.
     */
    suspend fun change(context: Context, transform: (VoiceSettings) -> VoiceSettings) = writes.withLock {
        val stored = store(context, transform)
        synchronized(shown) { if (waiting == 0) publishSaved(mutable, stored) }
    }

    /** As [change], for a tap: it shows at once and is stored behind it, in the order the changes were made. */
    fun update(context: Context, transform: (VoiceSettings) -> VoiceSettings) {
        synchronized(shown) {
            waiting++
            mutable.update { normalized(transform(it)) }
        }
        // Undispatched: this one stands in the queue before the next one can be made.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writes.withLock {
                // A full or failing disk must not end the keyboard. The change then lasts until the app is started again.
                val stored = try { store(context, transform) } catch (_: IOException) { null }
                synchronized(shown) { if (--waiting == 0 && stored != null) publishSaved(mutable, stored) }
            }
        }
    }

    private suspend fun store(context: Context, transform: (VoiceSettings) -> VoiceSettings): VoiceSettings =
        read(context.applicationContext.dataStore.edit { p -> write(p, transform(read(p))) })

    private fun write(p: MutablePreferences, value: VoiceSettings) {
        require(VocabularyHints.fits(value.vocabularyHints)) { "Keep vocabulary hints short" }
        p[booleanPreferencesKey("voice_enabled")] = value.enabled; p[stringPreferencesKey("voice_mode")] = value.mode
        p[stringPreferencesKey("voice_provider")] = value.provider; p[stringPreferencesKey("voice_model")] = value.model
        p[booleanPreferencesKey("voice_haptics")] = value.haptics; p[intPreferencesKey("voice_x")] = value.x; p[intPreferencesKey("voice_y")] = value.y
        p[intPreferencesKey("voice_anchor_fx")] = value.anchorX; p[intPreferencesKey("voice_anchor_fy")] = value.anchorY
        p[stringPreferencesKey("voice_live_model")] = LiveProvider.geminiModelForStored(value.liveModel)
        p[stringPreferencesKey("voice_live_provider")] = LiveProvider.forStored(value.liveProvider)
        SpeechProvider.forStored(value.speechProvider).let { if (it.isEmpty()) p.remove(stringPreferencesKey("voice_speech_provider")) else p[stringPreferencesKey("voice_speech_provider")] = it }
        p[stringPreferencesKey("voice_openai_live_model")] = LiveProvider.openaiModelForStored(value.openaiLiveModel)
        p[stringPreferencesKey("voice_spoken_language")] = SpokenLanguage.forStored(value.spokenLanguage)
        p[stringPreferencesKey("voice_vocabulary_hints")] = org.json.JSONArray(VocabularyHints.normalize(value.vocabularyHints)).toString()
        p[stringPreferencesKey("voice_system_prompt")] = value.systemPrompt
        p[stringPreferencesKey("voice_system_prompt_mode")] = value.systemPromptMode
        p[stringPreferencesKey("voice_polish_provider")] = value.polishProvider
        p[stringPreferencesKey("voice_polish_model")] = value.polishModel
        p[stringPreferencesKey("voice_polish_system_prompt")] = value.polishSystemPrompt
        p[stringPreferencesKey("voice_polish_system_prompt_mode")] = value.polishSystemPromptMode
        p[booleanPreferencesKey("voice_show_text_preview")] = value.showTextPreview
        p[booleanPreferencesKey("voice_paused")] = value.paused
        p[booleanPreferencesKey("voice_hinglish_output")] = value.hinglishOutput
        p[intPreferencesKey("voice_haptic_level")] = value.keys.hapticLevel
        p[stringPreferencesKey("voice_key_size")] = value.keys.keySize
        p[stringPreferencesKey("voice_key_font")] = value.keys.keyFont
        p[intPreferencesKey("voice_tap_tolerance")] = toleranceOf(value)
        p[booleanPreferencesKey("voice_autocorrect_enabled")] = value.keys.autocorrectEnabled
        p[booleanPreferencesKey("voice_glide_typing_enabled")] = value.keys.glideTypingEnabled
        p[booleanPreferencesKey("voice_key_font_migrated")] = true
        p[stringPreferencesKey("voice_pinned_emoji")] = value.keys.pinnedEmoji.joinToString(SEPARATOR)
        p[stringPreferencesKey("voice_recent_emoji")] = value.keys.recentEmoji.joinToString(SEPARATOR)
    }

    internal fun publishSaved(snapshot: MutableStateFlow<VoiceSettings>, value: VoiceSettings) {
        snapshot.update { current ->
            normalized(value).copy(polishSettingsReadable = current.polishSettingsReadable && value.polishSettingsReadable)
        }
    }

    private fun normalized(value: VoiceSettings): VoiceSettings = value.copy(liveProvider = LiveProvider.forStored(value.liveProvider), openaiLiveModel = LiveProvider.openaiModelForStored(value.openaiLiveModel), vocabularyHints = VocabularyHints.normalize(value.vocabularyHints).takeIf(VocabularyHints::fits).orEmpty(), spokenLanguage = SpokenLanguage.forStored(value.spokenLanguage), keys = value.keys.copy(tapTolerance = toleranceOf(value)))

    internal fun readList(preferences: Preferences, name: String, separator: String, limit: Int): List<String> {
        val value = preferences.asMap().entries.firstOrNull { it.key.name == name }?.value
        val items = when (value) {
            is String -> value.split(separator)
            is Set<*> -> value.filterIsInstance<String>()
            else -> emptyList()
        }
        return items.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(limit)
    }

    /** Toggles a pin, keeping the row at five and never duplicating an entry. */
    fun withPinned(emoji: String, keys: KeySettings): KeySettings {
        if (emoji.isBlank()) return keys
        val current = keys.pinnedEmoji
        val next = if (current.contains(emoji)) current - emoji else (current + emoji).takeLast(MAX_PINNED)
        return keys.copy(pinnedEmoji = next)
    }

    /** Newest first, capped at two rows. A repeat use moves that emoji back to the front. */
    fun rememberEmoji(emoji: String, keys: KeySettings): KeySettings {
        if (emoji.isBlank()) return keys
        val next = listOf(emoji) + keys.recentEmoji.filter { it != emoji }
        return keys.copy(recentEmoji = next.take(MAX_RECENT))
    }

    /** Pinning lifts a clip to the top and out of the deletable list. Unpinning puts it back. */
    fun withPinnedClip(text: String, keys: KeySettings): KeySettings {
        if (text.isEmpty()) return keys
        return if (text in keys.pinnedClips) {
            keys.copy(
                pinnedClips = keys.pinnedClips - text,
                clipHistory = (listOf(text) + keys.clipHistory.filter { it != text }).take(MAX_CLIPS),
            )
        } else {
            keys.copy(
                pinnedClips = listOf(text) + keys.pinnedClips.filter { it != text },
                clipHistory = keys.clipHistory.filter { it != text },
            )
        }
    }

    private const val SEPARATOR = ","
    private const val CLIP_SEPARATOR = "\u001F"
}
