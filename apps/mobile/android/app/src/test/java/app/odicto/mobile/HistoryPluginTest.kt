package app.odicto.mobile

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.dictation.AiSelection
import app.odicto.mobile.dictation.DeliveryOutcome
import app.odicto.mobile.dictation.DictationCoordinator
import app.odicto.mobile.dictation.DictationTarget
import app.odicto.mobile.dictation.VoiceSession
import app.odicto.mobile.dictation.VoiceUi
import app.odicto.mobile.plugins.VoicePlugin
import app.odicto.mobile.storage.HistoryDatabase
import app.odicto.mobile.storage.HistoryEntry
import com.getcapacitor.JSObject
import com.getcapacitor.PluginCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the user deletes on the History page is gone from the phone, everywhere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [VoicePluginTest.PluginHost::class, VoicePluginTest.EmptyCredentials::class])
class HistoryPluginTest {
    private class Call(name: String, data: JSObject = JSObject()) : PluginCall(null, "OdictoVoice", "test", name, data) {
        var result: JSObject? = null
        var error: String? = null
        var finished = false
        override fun resolve(data: JSObject) { result = data; finished = true }
        override fun resolve() { finished = true }
        override fun reject(message: String) { error = message; finished = true }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    /** Starts a dictation in a plain field, without a real recording service. */
    private fun startDictating() {
        DictationCoordinator.cancel()
        DictationCoordinator.registerTarget(object : DictationTarget {
            override val id = DictationTarget.IME
            override val identity: Any = this
            override fun readSelection() = AiSelection(0, 0, "")
            override fun insert(text: String) = true
        })
        DictationCoordinator.editorReady()
        VoiceSession.start(object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent) = ComponentName(this, "RecordingFixture")
            override fun startService(service: Intent) = ComponentName(this, "RecordingFixture")
        })
        assertTrue("dictating", VoiceSession.state.value.busy)
    }
    private val plugin = VoicePlugin()
    private fun <T> store(run: (app.odicto.mobile.storage.HistoryDao) -> T): T = runBlocking(Dispatchers.IO) { run(HistoryDatabase.open(context).history()) }
    private fun saved() = store { dao -> dao.list().map { it.id } }
    private fun save(id: String, at: Long) = store { it.save(HistoryEntry(id, "Text of $id", "Text of $id", "confirmed", at)) }
    private fun run(call: Call, method: (PluginCall) -> Unit): Call {
        method(call)
        val deadline = System.nanoTime() + 5_000_000_000
        while (!call.finished && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("answered", call.finished)
        return call
    }
    private fun delete(id: String?) = run(Call("deleteHistory", JSObject().apply { id?.let { put("id", it) } }), plugin::deleteHistory)

    /** The app keeps one open database for its whole life; Robolectric throws the file away after each test. */
    private fun forgetDatabase() = HistoryDatabase::class.java.getDeclaredField("instance").run { isAccessible = true; set(null, null) }

    @Before fun empty() {
        forgetDatabase()
        VoiceSession.transportActive = false
        VoiceSession.update { VoiceUi() }
        DictationCoordinator.cancel()
        DictationCoordinator.unregisterTarget(DictationTarget.IME)
    }
    @After fun leaveNothing() { HistoryDatabase.open(context).close(); empty() }

    @Test fun deletingOneDictationKeepsTheOthers() {
        save("a", 1); save("b", 2); save("c", 3)
        assertNull(delete("b").error)
        assertEquals(listOf("c", "a"), saved())
        assertNull("a row that is already gone is not a failure", delete("b").error)
    }

    @Test fun aDeleteMustNameItsDictation() {
        save("a", 1)
        assertNotNull(delete(null).error)
        assertNotNull(delete(" ").error)
        assertEquals(listOf("a"), saved())
    }

    /** The list shows the newest 200. "Delete all" means all of them, also the older ones that nobody can see. */
    @Test fun deletingAllAlsoRemovesTheRowsBelowTheList() {
        store { dao -> repeat(203) { dao.save(HistoryEntry("row$it", "t", "t", "confirmed", it.toLong())) } }
        val entries = run(Call("history"), plugin::history).result!!.getJSONArray("entries")
        assertEquals(200, entries.length())
        assertEquals("newest first", "row202", entries.getJSONObject(0).getString("id"))
        assertNull(run(Call("clearHistory"), plugin::clearHistory).error)
        assertEquals(emptyList<String>(), saved())
    }

    /** The microphone keeps the last text for its Copy button. A deleted dictation must not come back from there. */
    @Test fun theMicrophoneForgetsADeletedDictationToo() {
        fun dictate(): String {
            startDictating()
            val id = VoiceSession.operationId
            VoiceSession.completed(id, "A private sentence", DeliveryOutcome.ACCEPTED_UNVERIFIED)
            VoiceSession.transportActive = false
            save(id, 5)
            return id
        }
        val id = dictate()
        delete("another")
        assertEquals("A private sentence", VoiceSession.state.value.finalText)
        delete(id)
        assertEquals("", VoiceSession.state.value.finalText)
        assertEquals("idle", VoiceSession.state.value.phase)

        dictate()
        run(Call("clearHistory"), plugin::clearHistory)
        assertEquals("", VoiceSession.state.value.finalText)
    }

    /** Deleting old dictations while a new one runs must not end the new one. */
    @Test fun aRunningDictationIsLeftAlone() {
        save("old", 1)
        startDictating()
        assertTrue(VoiceSession.state.value.busy)
        run(Call("clearHistory"), plugin::clearHistory)
        assertTrue(VoiceSession.state.value.busy)
        assertEquals(emptyList<String>(), saved())
    }
}
