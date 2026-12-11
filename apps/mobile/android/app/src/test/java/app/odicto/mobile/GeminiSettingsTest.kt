package app.odicto.mobile

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.network.DirectVoiceConfig
import app.odicto.mobile.storage.LiveProvider
import app.odicto.mobile.storage.SpokenLanguage
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.VoiceSettings
import app.odicto.mobile.storage.dataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Live model ids and Google language codes, as plain functions. */
class GeminiSettingsTest {
    @Test fun anyStoredGeminiLiveModelReadsAsTheCurrentOne() {
        assertEquals("gemini-transcribe-live-1", LiveProvider.DEFAULT_GEMINI_MODEL)
        for (stored in listOf(null, "", " ", "gemini-3.5-transcribe-live", "gemini-3.5-flash-live", "fixture-gemini", "GEMINI-TRANSCRIBE-LIVE-1", "models/gemini-transcribe-live-1")) {
            assertEquals("stored: '$stored'", "gemini-transcribe-live-1", LiveProvider.geminiModelForStored(stored))
        }
        assertEquals("gemini-transcribe-live-1", LiveProvider.geminiModelForStored("gemini-transcribe-live-1"))
        assertEquals(setOf("gemini-transcribe-live-1"), LiveProvider.geminiModels)
        assertEquals("the default of a new install", "gemini-transcribe-live-1", VoiceSettings().liveModel)
        assertEquals("gemini-transcribe-live-1", DirectVoiceConfig("live").liveModel)
    }

    @Test fun theProviderAndOpenAiModelReadersAreUnchanged() {
        assertEquals("gemini", LiveProvider.forStored(null)); assertEquals("openai", LiveProvider.forStored("openai")); assertEquals("gemini", LiveProvider.forStored("x"))
        assertEquals("gpt-live-transcribe", LiveProvider.openaiModelForStored(null))
        assertEquals("gpt-realtime-whisper", LiveProvider.openaiModelForStored("gpt-realtime-whisper"))
    }

    @Test fun geminiCodesFollowTheChosenLanguage() {
        assertEquals(emptyList<String>(), SpokenLanguage.geminiCodes("", false))
        assertEquals(listOf("hi-IN"), SpokenLanguage.geminiCodes("hi", false))
        assertEquals(listOf("en-US"), SpokenLanguage.geminiCodes("en", false))
        assertEquals("not in Google's table: detected automatically", emptyList<String>(), SpokenLanguage.geminiCodes("ta", false))
        assertEquals(listOf("cmn-Hans-CN"), SpokenLanguage.geminiCodes("zh", false))
        assertEquals(listOf("pt-BR"), SpokenLanguage.geminiCodes("pt", false))
        assertEquals(listOf("es-419"), SpokenLanguage.geminiCodes("es", false))
        assertEquals(listOf("nb-NO"), SpokenLanguage.geminiCodes("no", false))
        assertEquals(listOf("fil-PH"), SpokenLanguage.geminiCodes("tl", false))
        assertEquals(listOf("yue-Hant-HK"), SpokenLanguage.geminiCodes("yue", false))
        assertEquals(listOf("fr-FR"), SpokenLanguage.geminiCodes("fr", false))
        assertEquals("a value that is no spoken language gives no code", emptyList<String>(), SpokenLanguage.geminiCodes("xx", false))
    }

    @Test fun hinglishNamesHindiAndIndianEnglishOnlyForAutomaticHindiAndEnglish() {
        for (spoken in listOf("", "hi", "en")) assertEquals(spoken, listOf("hi-IN", "en-IN"), SpokenLanguage.geminiCodes(spoken, true))
        assertEquals(listOf("fr-FR"), SpokenLanguage.geminiCodes("fr", true))
        assertEquals(emptyList<String>(), SpokenLanguage.geminiCodes("ta", true))
        assertEquals(listOf("cmn-Hans-CN"), SpokenLanguage.geminiCodes("zh", true))
    }

    @Test fun everyCodeInTheTableIsWellFormedAndEveryKeyIsAPickerLanguage() {
        val field = SpokenLanguage::class.java.getDeclaredField("gemini").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val table = field.get(SpokenLanguage) as Map<String, String>
        assertTrue("the table has entries", table.size > 50)
        val shape = Regex("^[a-z]{2,3}(-[A-Z][a-z]{3})?-([A-Z]{2}|\\d{3})$")
        for ((key, value) in table) {
            assertTrue("key '$key' is not in SpokenLanguage.codes", key in SpokenLanguage.codes)
            assertTrue("value '$value' for '$key' is not BCP-47 shaped", shape.matches(value))
        }
        // The public function agrees with the table for every picker language, in both modes.
        for (code in SpokenLanguage.codes) {
            assertTrue("$code supported", SpokenLanguage.isSupported(code))
            val plain = SpokenLanguage.geminiCodes(code, false)
            assertEquals(code, listOfNotNull(table[code]), plain)
            assertTrue(plain.size <= 1)
            val hinglish = SpokenLanguage.geminiCodes(code, true)
            assertEquals(code, if (code == "hi" || code == "en") listOf("hi-IN", "en-IN") else plain, hinglish)
        }
        assertTrue(SpokenLanguage.isSupported(""))
        assertFalse(SpokenLanguage.isSupported("xx"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GeminiLiveModelPreferencesTest {
    private val key = stringPreferencesKey("voice_live_model")

    @Test fun aStoredRetiredModelIsReadAsTheCurrentOneAndAnAbsentOneAsTheDefault() = runBlocking {
        for (stored in listOf("gemini-3.5-transcribe-live", "", "unknown-model", null)) {
            val snapshot = MutableStateFlow(VoiceSettings(liveModel = "something"))
            val prefs = if (stored == null) mutablePreferencesOf() else mutablePreferencesOf(key to stored)
            VoicePreferences.observe(flowOf(prefs), snapshot, MutableStateFlow(false))
            assertEquals("stored '$stored'", "gemini-transcribe-live-1", snapshot.value.liveModel)
        }
    }

    @Test fun savingAnOldModelWritesTheCurrentOne() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        VoicePreferences.save(context, VoiceSettings(liveModel = "gemini-3.5-transcribe-live"))
        assertEquals("gemini-transcribe-live-1", context.dataStore.data.first()[key])
        VoicePreferences.save(context, VoiceSettings())
    }
}
