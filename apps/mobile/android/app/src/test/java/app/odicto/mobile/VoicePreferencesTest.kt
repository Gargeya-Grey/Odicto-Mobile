package app.odicto.mobile

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.odicto.mobile.storage.DEFAULT_GEMINI_POLISH_MODEL
import app.odicto.mobile.storage.DEFAULT_OPENROUTER_MODEL
import app.odicto.mobile.storage.DEFAULT_POLISH_MODEL
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.VoiceSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoicePreferencesTest {
    @Test fun autocorrectDefaultsOffWithoutChangingPolish() {
        val settings = VoiceSettings()
        assertEquals(false, settings.keys.autocorrectEnabled)
        assertEquals("google/gemma-4-26b-a4b-it:free", settings.polishModel)
        assertEquals("", settings.polishSystemPrompt)
    }

    @Test fun fieldPolishDefaultsDoNotChangeVoiceModelOrPrompt() {
        val settings = VoiceSettings()
        assertEquals("google/gemma-4-26b-a4b-it:free", settings.polishModel)
        assertEquals("", settings.polishSystemPrompt)
        assertEquals("", settings.model)
        assertEquals("", settings.systemPrompt)
    }

    @Test fun freeTierDefaultsUseCurrentModels() {
        assertEquals("google/gemma-4-26b-a4b-it:free", DEFAULT_OPENROUTER_MODEL)
        assertEquals(DEFAULT_OPENROUTER_MODEL, DEFAULT_POLISH_MODEL)
        assertEquals("gemini-3.8-flash", DEFAULT_GEMINI_POLISH_MODEL)
    }

    @Test fun retiredLagunaSlugsMigrateToGemmaOnRead() = runBlocking {
        for (retired in listOf("poolside/laguna-xs-2.1", "poolside/laguna-xs-2.1:free")) {
            val snapshot = MutableStateFlow(VoiceSettings())
            VoicePreferences.observe(flowOf(mutablePreferencesOf(
                stringPreferencesKey("voice_provider") to "openrouter",
                stringPreferencesKey("voice_model") to retired,
                stringPreferencesKey("voice_polish_model") to retired,
            )), snapshot, MutableStateFlow(false))
            assertEquals("openrouter", snapshot.value.provider)
            assertEquals("google/gemma-4-26b-a4b-it:free", snapshot.value.model)
            assertEquals("google/gemma-4-26b-a4b-it:free", snapshot.value.polishModel)
        }
    }

    @Test fun customModelsSurviveTheRetiredModelMigration() = runBlocking {
        val snapshot = MutableStateFlow(VoiceSettings())
        VoicePreferences.observe(flowOf(mutablePreferencesOf(
            stringPreferencesKey("voice_provider") to "openrouter",
            stringPreferencesKey("voice_model") to "poolside/laguna-xs-3:free",
            stringPreferencesKey("voice_polish_model") to "vendor/custom-polish",
        )), snapshot, MutableStateFlow(false))
        assertEquals("poolside/laguna-xs-3:free", snapshot.value.model)
        assertEquals("vendor/custom-polish", snapshot.value.polishModel)

        val empty = MutableStateFlow(VoiceSettings())
        VoicePreferences.observe(flowOf(mutablePreferencesOf()), empty, MutableStateFlow(false))
        assertEquals("", empty.value.model)
        assertEquals("google/gemma-4-26b-a4b-it:free", empty.value.polishModel)
    }

    @Test fun legacyStringSetListsLoadWithoutTypedStringCast() {
        val preferences = mutablePreferencesOf(
            stringSetPreferencesKey("voice_pinned_emoji") to setOf("🌟", "❤️"),
        )
        assertEquals(
            setOf("🌟", "❤️"),
            VoicePreferences.readList(preferences, "voice_pinned_emoji", ",", 5).toSet(),
        )
    }
}
