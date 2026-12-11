package app.odicto.mobile.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ConnectionPrewarmerTest {
    private class Recorder(expected: Int, private val failWith: java.io.IOException? = null) {
        val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
        val done = CountDownLatch(expected)
        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            done.countDown()
            failWith?.let { throw it }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(404).message("test")
                .body("not found".toResponseBody("text/plain".toMediaType())).build()
        }.build()
    }

    @Test fun sendsABareHeadToTheOriginWithNoKeyHeaderBodyOrPath() {
        val recorder = Recorder(1)
        val warmer = ConnectionPrewarmer({ recorder.client }, { 0L })
        assertTrue(warmer.warm("https://generativelanguage.googleapis.com/v1beta/models/gemini-transcribe-1:generateContent?key=secret#x"))
        assertTrue(recorder.done.await(3, TimeUnit.SECONDS))
        val request = recorder.requests.single()
        assertEquals("HEAD", request.method)
        assertEquals("https://generativelanguage.googleapis.com/", request.url.toString())
        assertEquals("no Authorization, API key or any other header", 0, request.headers.size)
        assertNull(request.header("Authorization"))
        assertNull(request.header("x-goog-api-key"))
        assertNull(request.body)
    }

    @Test fun eachOriginWarmsAtMostOncePerTwentySeconds() {
        val recorder = Recorder(3)
        var now = 1_000_000L
        val warmer = ConnectionPrewarmer({ recorder.client }, { now })
        assertTrue(warmer.warm(ConnectionPrewarmer.GEMINI))
        now += 5_000
        assertFalse("inside the window", warmer.warm(ConnectionPrewarmer.GEMINI))
        assertFalse("a different path is the same origin", warmer.warm("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"))
        now += ConnectionPrewarmer.MIN_INTERVAL_MS - 5_001
        assertFalse("one millisecond short of twenty seconds", warmer.warm(ConnectionPrewarmer.GEMINI))
        now += 1
        assertTrue("twenty seconds later", warmer.warm(ConnectionPrewarmer.GEMINI))
        assertTrue("another origin has its own window", warmer.warm(ConnectionPrewarmer.OPENROUTER))
        assertTrue(recorder.done.await(3, TimeUnit.SECONDS))
        assertEquals(listOf("generativelanguage.googleapis.com", "generativelanguage.googleapis.com", "openrouter.ai"), recorder.requests.map { it.url.host }.sorted())
    }

    @Test fun warmAllStartsEveryOriginWithoutWaitingForAny() {
        val gate = CountDownLatch(1)
        val arrived = CountDownLatch(2)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            arrived.countDown()
            gate.await(3, TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(200).message("ok")
                .body("".toResponseBody(null)).build()
        }.build()
        val start = System.nanoTime()
        ConnectionPrewarmer({ client }, { 0L }).warmAll(listOf(ConnectionPrewarmer.GEMINI, ConnectionPrewarmer.OPENROUTER))
        assertTrue("warmAll never blocks the caller", (System.nanoTime() - start) / 1_000_000 < 1_000)
        assertTrue("both HEADs are in flight together", arrived.await(3, TimeUnit.SECONDS))
        gate.countDown()
    }

    @Test fun failuresAndBadInputAreSwallowed() {
        val recorder = Recorder(1, java.io.IOException("unreachable"))
        val warmer = ConnectionPrewarmer({ recorder.client }, { 0L })
        assertTrue(warmer.warm(ConnectionPrewarmer.OPENROUTER))
        assertTrue(recorder.done.await(3, TimeUnit.SECONDS))
        assertFalse("not a URL", warmer.warm("not a url"))
        assertFalse("plain HTTP is never warmed", warmer.warm("http://generativelanguage.googleapis.com/"))
        val broken = ConnectionPrewarmer({ throw IllegalStateException("no client") }, { 0L })
        assertFalse(broken.warm(ConnectionPrewarmer.GEMINI))
    }

    @Test fun theSharedPrewarmClientUsesTheVoicePoolWithShortTimeouts() {
        assertTrue(HttpClients.prewarm.connectionPool === HttpClients.voice.connectionPool)
        assertEquals(2_000, HttpClients.prewarm.connectTimeoutMillis)
        assertEquals(2_000, HttpClients.prewarm.callTimeoutMillis)
        assertFalse(HttpClients.prewarm.followRedirects)
    }

    @Test fun theRetiredGroqProviderLeavesNoConstantOrClient() {
        assertTrue(ConnectionPrewarmer::class.java.fields.none { it.name.contains("GROQ", ignoreCase = true) })
        assertTrue(ConnectionPrewarmer::class.java.declaredFields.none { it.name.contains("GROQ", ignoreCase = true) })
        assertTrue(HttpClients::class.java.methods.none { it.name.contains("groq", ignoreCase = true) })
        assertTrue(HttpClients::class.java.declaredFields.none { it.name.contains("groq", ignoreCase = true) })
        assertTrue(DirectVoiceConfig::class.java.declaredFields.none { it.name.contains("groq", ignoreCase = true) })
    }
}
