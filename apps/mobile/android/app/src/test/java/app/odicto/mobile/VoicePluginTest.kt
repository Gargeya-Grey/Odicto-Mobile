package app.odicto.mobile

import android.content.Context
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.plugins.VoicePlugin
import app.odicto.mobile.storage.PersonalDictionary
import app.odicto.mobile.storage.SecureCredentialStore
import app.odicto.mobile.storage.VoicePreferences
import app.odicto.mobile.storage.dataStore
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [VoicePluginTest.PluginHost::class, VoicePluginTest.EmptyCredentials::class])
class VoicePluginTest {
    @org.junit.After fun restoreDefaults() = kotlinx.coroutines.runBlocking {
        VoicePreferences.save(ApplicationProvider.getApplicationContext(), app.odicto.mobile.storage.VoiceSettings())
    }

    @Implements(Plugin::class)
    class PluginHost {
        @Implementation fun getContext(): Context = ApplicationProvider.getApplicationContext()
        @Implementation fun getActivity(): AppCompatActivity? = null
    }

    @Implements(SecureCredentialStore::class)
    class EmptyCredentials {
        @Implementation fun get(name: String): String? = null
    }

    private class Call(data: JSObject = JSObject()) : PluginCall(null, "OdictoVoice", "test", "test", data) {
        var result: JSObject? = null
        var error: String? = null
        var finished = false
        override fun resolve(data: JSObject) { result = data; finished = true }
        override fun resolve() { finished = true }
        override fun reject(message: String) { error = message; finished = true }
    }

    private fun await(call: Call) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!call.finished && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("plugin call finished", true, call.finished)
        assertNull(call.error)
    }

    /** Waits for a call to resolve or reject, without asserting which. */
    private fun settle(call: Call) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!call.finished && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("plugin call finished", true, call.finished)
    }

    @Test fun checkKeyAsksOnceReturnsTheVerdictAndNeverRepeatsTheKeyInAnError() {
        val asked = mutableListOf<Pair<String, String>>()
        val plugin = VoicePlugin()
        fun run(provider: String?, key: String?): Call =
            Call(JSObject().apply { provider?.let { put("provider", it) }; key?.let { put("key", it) } }).also { plugin.checkKey(it); settle(it) }
        plugin.keyCheck = { provider, key ->
            asked.add(provider to key)
            app.odicto.mobile.network.KeyCheckResult(app.odicto.mobile.network.KeyVerdict.REJECTED, "Wrong key")
        }
        val refused = run("groq", "  private-key  ")
        assertEquals(listOf("groq" to "private-key"), asked)
        assertEquals("rejected", refused.result?.getString("verdict"))
        assertEquals("Wrong key", refused.result?.getString("message"))
        assertEquals("Unsupported provider", run("elsewhere", "private-key").error)
        assertEquals("Enter a key", run("groq", " ").error)
        assertEquals("neither reached a provider", 1, asked.size)
        plugin.keyCheck = { _, key -> throw IllegalArgumentException("Unexpected char in $key") }
        assertEquals("Could not test the key", run("groq", "private-key").error)
    }

    @Test fun personalDictionaryBridgeListsNewestFirstAddsRemovesClearsAndRejectsInvalidWords() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = java.io.File(context.noBackupFilesDir, "dictionary")
        PersonalDictionary.resetForTest()
        folder.deleteRecursively()
        try {
            val plugin = VoicePlugin()
            fun run(method: (PluginCall) -> Unit, word: String? = null): Call {
                val call = Call(if (word == null) JSObject() else JSObject().put("word", word))
                method(call)
                settle(call)
                return call
            }
            fun words(call: Call): List<String> {
                assertNull(call.error)
                val list = call.result!!.getJSONArray("words")
                return (0 until list.length()).map { list.getString(it) }
            }
            assertEquals(emptyList<String>(), words(run(plugin::personalWords)))
            assertEquals(listOf("Odicto"), words(run(plugin::addPersonalWord, "Odicto")))
            assertEquals("newest first", listOf("Hinglish", "Odicto"), words(run(plugin::addPersonalWord, "  Hinglish ")))
            assertEquals("a new casing replaces the old and moves to the front", listOf("odicto", "Hinglish"),
                words(run(plugin::addPersonalWord, "odicto")))

            for (bad in listOf("two words", "abc1", "x", "", null)) {
                val call = run(plugin::addPersonalWord, bad)
                assertNotNull("'$bad' must be refused", call.error)
                assertNull(call.result)
            }
            assertEquals("Enter a single word using letters only (2 to 32)", run(plugin::addPersonalWord, "two words").error)
            assertEquals("refused words change nothing", listOf("odicto", "Hinglish"), words(run(plugin::personalWords)))

            assertEquals(listOf("odicto"), words(run(plugin::removePersonalWord, "HINGLISH")))
            assertEquals("removing an unknown word is harmless", listOf("odicto"), words(run(plugin::removePersonalWord, "absent")))
            assertNotNull(run(plugin::removePersonalWord, " ").error)
            assertEquals(emptyList<String>(), words(run(plugin::clearPersonalWords)))
            assertEquals(emptyList<String>(), words(run(plugin::personalWords)))

            PersonalDictionary.awaitIdle()
            val saved = java.io.File(folder, "words-v1.json")
            assertEquals("the words live only in the no-backup folder", true, saved.isFile)
            assertEquals("[]", org.json.JSONObject(saved.readText()).getJSONArray("words").toString())
        } finally {
            PersonalDictionary.resetForTest()
            folder.deleteRecursively()
        }
    }

    @Test fun vocabularyTagsRoundTripClearAndRejectInvalidValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking { VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings()) }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        fun status(): JSObject { val c = Call(); plugin.status(c); await(c); return c.result!! }
        fun save(patch: JSObject) { val c = Call(patch); plugin.save(c); await(c) }
        assertEquals(0, status().getJSONArray("vocabularyHints").length())
        save(JSObject().put("vocabularyHints", org.json.JSONArray().put("Odicto").put("New Delhi")))
        save(JSObject().put("spokenLanguage", "hi"))
        assertEquals("[\"Odicto\",\"New Delhi\"]", status().getJSONArray("vocabularyHints").toString())
        for (bad in listOf<Any>("Odicto", org.json.JSONArray().put(42), org.json.JSONArray().put("x".repeat(225)), org.json.JSONObject.NULL)) {
            val call = Call(JSObject().put("vocabularyHints", bad))
            plugin.save(call)
            assertNotNull(call.error)
            assertEquals(2, status().getJSONArray("vocabularyHints").length())
        }
        save(JSObject().put("vocabularyHints", org.json.JSONArray()))
        assertEquals(0, status().getJSONArray("vocabularyHints").length())
        assertEquals("hi", status().getString("spokenLanguage"))
    }

    @Test fun spokenLanguageRoundTripsAndRejectsInvalidPatches() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking { VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings()) }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        fun status(): JSObject { val c = Call(); plugin.status(c); await(c); return c.result!! }
        fun save(patch: JSObject) { val c = Call(patch); plugin.save(c); await(c) }
        assertEquals("", status().getString("spokenLanguage"))
        save(JSObject().put("spokenLanguage", "hi"))
        assertEquals("hi", status().getString("spokenLanguage"))
        save(JSObject().put("keySize", "large"))
        assertEquals("hi", status().getString("spokenLanguage"))
        for (bad in listOf<Any>("hi,en", "Hinglish", 42, org.json.JSONObject.NULL)) {
            val call = Call(JSObject().put("spokenLanguage", bad))
            plugin.save(call)
            assertNotNull("invalid language rejected: $bad", call.error)
            assertEquals("hi", status().getString("spokenLanguage"))
        }
        save(JSObject().put("spokenLanguage", ""))
        assertEquals("", status().getString("spokenLanguage"))
    }

    @Test fun polishProviderAndModelRoundTripIndependentlyOfAnswers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(provider = "openrouter", polishModel = "fixture/old-model"))
        }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        fun status(): JSObject { val c = Call(); plugin.status(c); await(c); return c.result!! }
        fun save(patch: JSObject) { val c = Call(patch); plugin.save(c); await(c) }

        assertEquals("openrouter", status().getString("polishProvider"))
        assertEquals("fixture/old-model", status().getString("polishModel"))
        save(JSObject().put("polishProvider", "gemini").put("polishModel", "fixture-gemini"))
        assertEquals("gemini", status().getString("polishProvider"))
        assertEquals("fixture-gemini", status().getString("polishModel"))
        assertEquals("openrouter", status().getString("provider"))
        save(JSObject().put("keySize", "large"))
        assertEquals("gemini", status().getString("polishProvider"))
        assertEquals("fixture-gemini", status().getString("polishModel"))
        save(JSObject().put("polishProvider", "openrouter"))
        assertEquals("google/gemma-4-26b-a4b-it:free", status().getString("polishModel"))
        save(JSObject().put("polishProvider", "gemini"))
        assertEquals("gemini-3.8-flash", status().getString("polishModel"))
        save(JSObject().put("provider", "openrouter").put("model", ""))
        assertEquals("google/gemma-4-26b-a4b-it:free", status().getString("model"))
    }

    @Test fun autocorrectRoundTripPreservesOmittedSettingAndIndependentPolishConfiguration() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(
                provider = "openrouter",
                model = "fixture/voice-model",
                systemPrompt = "Fixture voice prompt",
                polishModel = "fixture/polish-model",
                polishSystemPrompt = "Fixture polish prompt",
            ))
        }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        val initial = Call()
        plugin.status(initial)
        await(initial)
        assertEquals(false, initial.result!!.getBoolean("autocorrectEnabled"))

        val enable = Call(JSObject().put("autocorrectEnabled", true))
        plugin.save(enable)
        await(enable)
        for (patch in listOf(
            JSObject().put("keySize", "large"),
            JSObject().put("autocorrectEnabled", "false"),
            JSObject().put("autocorrectEnabled", org.json.JSONObject.NULL),
        )) {
            val save = Call(patch)
            plugin.save(save)
            await(save)
            val status = Call()
            plugin.status(status)
            await(status)
            assertEquals(true, status.result!!.getBoolean("autocorrectEnabled"))
            assertEquals("large", status.result!!.getString("keySize"))
            assertEquals("fixture/voice-model", status.result!!.getString("model"))
            assertEquals("Fixture voice prompt", status.result!!.getString("systemPrompt"))
            assertEquals("fixture/polish-model", status.result!!.getString("polishModel"))
            assertEquals("Fixture polish prompt", status.result!!.getString("polishSystemPrompt"))
        }
        val disable = Call(JSObject().put("autocorrectEnabled", false))
        plugin.save(disable)
        await(disable)
        val disabled = Call()
        plugin.status(disabled)
        await(disabled)
        assertEquals(false, disabled.result!!.getBoolean("autocorrectEnabled"))
        assertEquals("fixture/polish-model", disabled.result!!.getString("polishModel"))
        assertEquals("Fixture polish prompt", disabled.result!!.getString("polishSystemPrompt"))
    }

    @Test fun theSpeechProviderIsGeminiUntilChosenSavesOnItsOwnAndRefusesAnUnknownName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        fun status(): JSObject = Call().also { plugin.status(it); await(it) }.result!!
        fun save(patch: JSObject) = Call(patch).also { plugin.save(it); settle(it) }

        assertEquals("nothing is stored before the first read", "", VoicePreferences.state.value.speechProvider)
        assertEquals("no key and no choice", "gemini", status().getString("speechProvider"))
        fun stored(): String {
            val deadline = System.nanoTime() + 5_000_000_000
            while (VoicePreferences.state.value.speechProvider.isEmpty() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
            return VoicePreferences.state.value.speechProvider
        }
        assertEquals("the first answer is stored, so a later key change cannot switch the provider", "gemini", stored())
        kotlinx.coroutines.runBlocking { VoicePreferences.adoptSpeechProvider(context, "groq") }
        assertEquals("a stored provider is never adopted over", "gemini", status().getString("speechProvider"))
        kotlinx.coroutines.runBlocking { VoicePreferences.adoptSpeechProvider(context, "whisper") }
        assertEquals("gemini", status().getString("speechProvider"))
        assertNull(save(JSObject().put("speechProvider", "groq")).error)
        assertEquals("groq", status().getString("speechProvider"))
        assertNull("another setting leaves the choice alone", save(JSObject().put("hinglishOutput", true)).error)
        assertEquals("groq", status().getString("speechProvider"))
        for (bad in listOf("whisper", "", "GROQ")) {
            assertEquals("Unsupported speech provider", save(JSObject().put("speechProvider", bad)).error)
            assertEquals("groq", status().getString("speechProvider"))
        }
        assertNull(save(JSObject().put("speechProvider", "gemini")).error)
        assertEquals("gemini", status().getString("speechProvider"))
    }

    @Test fun glidePunctuationAndHinglishRoundTripAndIgnoreOmittedOrNonBooleanValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(
                model = "fixture/voice-model",
                keys = app.odicto.mobile.storage.KeySettings(autocorrectEnabled = true),
            ))
        }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        fun status(): JSObject = Call().also { plugin.status(it); await(it) }.result!!
        fun save(patch: JSObject) = Call(patch).also { plugin.save(it); await(it) }

        val initial = status()
        assertEquals(true, initial.getBoolean("glideTypingEnabled"))
        assertEquals(false, initial.getBoolean("hinglishOutput"))
        assertFalse("Raw always formats: there is no Smart punctuation setting", initial.has("groqSmartPunctuation"))

        // A stale groqSmartPunctuation from an older web bundle is ignored harmlessly.
        save(JSObject().put("glideTypingEnabled", false).put("groqSmartPunctuation", false).put("hinglishOutput", true))
        for (patch in listOf(
            JSObject().put("keySize", "large"),
            JSObject().put("glideTypingEnabled", "true").put("hinglishOutput", "false"),
            JSObject().put("glideTypingEnabled", org.json.JSONObject.NULL)
                .put("hinglishOutput", org.json.JSONObject.NULL),
            JSObject().put("autocorrectEnabled", true),
        )) {
            save(patch)
            val current = status()
            assertEquals(false, current.getBoolean("glideTypingEnabled"))
            assertFalse(current.has("groqSmartPunctuation"))
            assertEquals(true, current.getBoolean("hinglishOutput"))
            assertEquals(true, current.getBoolean("autocorrectEnabled"))
            assertEquals("fixture/voice-model", current.getString("model"))
        }

        // Each setting saves on its own without touching the other.
        save(JSObject().put("hinglishOutput", false))
        val afterHinglish = status()
        assertEquals(false, afterHinglish.getBoolean("hinglishOutput"))
        assertEquals(false, afterHinglish.getBoolean("glideTypingEnabled"))
        save(JSObject().put("glideTypingEnabled", true))
        val restored = status()
        assertEquals(true, restored.getBoolean("glideTypingEnabled"))
        assertFalse(restored.has("groqSmartPunctuation"))
        assertEquals(false, restored.getBoolean("hinglishOutput"))
        assertEquals("large", restored.getString("keySize"))
    }

    @Test fun promptModesRoundTripAndAnOmittedOrUnknownModeNeverChangesTheSavedOne() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(systemPrompt = "Fixture voice prompt", polishSystemPrompt = "Fixture polish prompt"))
        }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        fun status(): JSObject { val c = Call(); plugin.status(c); await(c); return c.result!! }
        fun save(patch: JSObject): Call { val c = Call(patch); plugin.save(c); await(c); return c }

        assertEquals("append", status().getString("systemPromptMode"))
        assertEquals("append", status().getString("polishSystemPromptMode"))

        assertNull(save(JSObject().put("systemPromptMode", "replace").put("polishSystemPromptMode", "replace")).error)
        assertEquals("replace", status().getString("systemPromptMode"))
        assertEquals("replace", status().getString("polishSystemPromptMode"))

        assertNull(save(JSObject().put("keySize", "large")).error)
        assertEquals("a save that does not mention the mode keeps it", "replace", status().getString("systemPromptMode"))

        val refused = Call(JSObject().put("systemPromptMode", "sepia")).also { plugin.save(it) }
        val deadline = System.nanoTime() + 5_000_000_000
        while (!refused.finished && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertNotNull("an unknown mode is refused", refused.error)
        assertEquals("replace", status().getString("systemPromptMode"))

        assertNull(save(JSObject().put("systemPromptMode", "append")).error)
        assertEquals("append", status().getString("systemPromptMode"))
        assertEquals("the other prompt's mode is untouched", "replace", status().getString("polishSystemPromptMode"))
    }
    @Test fun toleranceOnlySavePreservesCustomProviderModel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            VoicePreferences.save(context, app.odicto.mobile.storage.VoiceSettings(provider = "openrouter", model = "fixture/custom-model"))
        }
        VoicePreferences.initialize(context)
        val plugin = VoicePlugin()
        val save = Call(JSObject().put("tapTolerance", 1))
        plugin.save(save)
        await(save)
        val status = Call()
        plugin.status(status)
        await(status)
        assertEquals("fixture/custom-model", status.result!!.getString("model"))
        assertEquals(1, status.result!!.getInt("tapTolerance"))
    }

    /** The keyboard pins an emoji or changes the mode while a save from Settings is on its way. */
    @Test fun savingOneSettingKeepsWhatTheKeyboardChangedMeanwhile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoicePreferences.initialize(context)
        val mode = androidx.datastore.preferences.core.stringPreferencesKey("voice_mode")
        repeat(20) { round ->
            val chosen = if (round % 2 == 0) "live" else "ai"
            kotlinx.coroutines.runBlocking { context.dataStore.edit { it[mode] = chosen } }
            val save = Call(JSObject().put("tapTolerance", round % 3))
            VoicePlugin().save(save)
            await(save)
            val stored = kotlinx.coroutines.runBlocking { context.dataStore.data.first() }
            assertEquals("round $round", chosen, stored[mode])
            assertEquals(round % 3, stored[androidx.datastore.preferences.core.intPreferencesKey("voice_tap_tolerance")])
        }
    }

    @Test fun spacingStatusRoundTripPreservesOmittedAndInvalidValues() {
        VoicePreferences.initialize(ApplicationProvider.getApplicationContext())
        val call = Call()
        VoicePlugin().status(call)
        await(call)
        assertEquals(2, call.result!!.getInt("tapTolerance"))
        val plugin = VoicePlugin()
        for ((supplied, expected) in listOf(0 to 0, 1 to 1, 2 to 2, -5 to 0, 99 to 2, 1.0 to 1, Long.MAX_VALUE to 2, Long.MIN_VALUE to 0)) {
            val save = Call(JSObject().put("tapTolerance", supplied))
            plugin.save(save)
            await(save)
            val status = Call()
            plugin.status(status)
            await(status)
            assertEquals(expected, status.result!!.getInt("tapTolerance"))
        }
        val select = Call(JSObject().put("tapTolerance", 1))
        plugin.save(select)
        await(select)
        for (patch in listOf(JSObject().put("keySize", "large"), JSObject().put("tapTolerance", "0"), JSObject().put("tapTolerance", true), JSObject().put("tapTolerance", org.json.JSONObject.NULL), JSObject().put("tapTolerance", 0.5), JSObject().put("tapTolerance", JSObject()))) {
            val save = Call(patch)
            plugin.save(save)
            await(save)
            val status = Call()
            plugin.status(status)
            await(status)
            assertEquals(1, status.result!!.getInt("tapTolerance"))
            assertEquals("large", status.result!!.getString("keySize"))
        }
    }
}
