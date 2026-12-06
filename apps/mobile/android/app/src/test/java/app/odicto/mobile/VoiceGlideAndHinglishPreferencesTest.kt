package app.odicto.mobile

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.storage.KeySettings
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.VoiceSettings
import app.odicto.mobile.storage.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceGlideAndHinglishPreferencesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val glideKey = booleanPreferencesKey("voice_glide_typing_enabled")
    /** The retired Smart punctuation switch: an upgraded store may still hold it, and it is ignored. */
    private val legacyPunctuationKey = booleanPreferencesKey("voice_groq_smart_punctuation")
    private val hinglishKey = booleanPreferencesKey("voice_hinglish_output")

    @org.junit.After fun restoreDefaults() = runBlocking {
        VoicePreferences.save(context, VoiceSettings())
    }

    @Test fun defaultsMatchANewInstall() {
        val settings = VoiceSettings()
        assertEquals(true, settings.keys.glideTypingEnabled)
        assertEquals(false, settings.hinglishOutput)
    }

    @Test fun absentKeysUseDefaultsAndSavedValuesAreReadFromDataStore() = runBlocking {
        val marker = "glide-absent-${System.nanoTime()}"
        // A store written before these settings existed has neither key; an older one may hold the retired switch.
        context.dataStore.edit {
            it.clear()
            it[stringPreferencesKey("voice_model")] = marker
            it[booleanPreferencesKey("voice_autocorrect_enabled")] = true
            it[legacyPunctuationKey] = false
        }
        VoicePreferences.initialize(context)
        val initial = withTimeout(5_000) { VoicePreferences.state.first { it.model == marker } }
        assertEquals(true, initial.keys.glideTypingEnabled)
        assertEquals(false, initial.hinglishOutput)
        assertEquals(true, initial.keys.autocorrectEnabled)

        for (flipped in listOf(true, false)) {
            val glide = !flipped
            val hinglish = flipped
            VoicePreferences.save(
                context,
                initial.copy(
                    hinglishOutput = hinglish,
                    keys = KeySettings(autocorrectEnabled = true, glideTypingEnabled = glide),
                ),
            )
            val stored = context.dataStore.data.first()
            assertEquals(glide, stored[glideKey])
            assertEquals("save never rewrites the retired switch", false, stored[legacyPunctuationKey])
            assertEquals(hinglish, stored[hinglishKey])
            val published = VoicePreferences.state.value
            assertEquals(glide, published.keys.glideTypingEnabled)
            assertEquals(hinglish, published.hinglishOutput)

            // A fresh store emission, rather than save's immediate publication, proves the read path.
            val loadedMarker = "glide-loaded-$flipped-${System.nanoTime()}"
            context.dataStore.edit {
                it[glideKey] = !glide
                it[hinglishKey] = !hinglish
                it[stringPreferencesKey("voice_model")] = loadedMarker
            }
            val loaded = withTimeout(5_000) { VoicePreferences.state.first { it.model == loadedMarker } }
            assertEquals(!glide, loaded.keys.glideTypingEnabled)
            assertEquals(!hinglish, loaded.hinglishOutput)
            assertEquals(true, loaded.keys.autocorrectEnabled)
        }
    }
}
