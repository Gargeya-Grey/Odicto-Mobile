package app.odicto.mobile

import app.odicto.mobile.network.KeyCheck
import app.odicto.mobile.network.KeyCheckResult
import app.odicto.mobile.network.KeyVerdict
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
import java.io.IOException

class KeyCheckTest {
    private val requests = mutableListOf<Request>()
    private fun check(provider: String, key: String = KEY, code: Int = 200, body: String = "{}"): KeyCheckResult =
        KeyCheck(OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .apply { if (code == 302) header("Location", "https://example.invalid/") }
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()).check(provider, key)

    @Test fun eachKeyGoesOnlyToItsOwnProviderInAHeaderAndWithNothingElse() {
        val hosts = mapOf("gemini" to "generativelanguage.googleapis.com", "groq" to "api.groq.com",
            "openrouter" to "openrouter.ai", "openai" to "api.openai.com")
        assertEquals(hosts.keys, KeyCheck.PROVIDERS)
        for ((provider, host) in hosts) {
            requests.clear()
            assertEquals(KeyCheckResult(KeyVerdict.WORKS), check(provider))
            val request = requests.single()
            assertEquals("https", request.url.scheme)
            assertEquals(host, request.url.host)
            assertEquals("GET", request.method)
            assertNull(request.body)
            assertFalse("a key never stands in an address", request.url.toString().contains(KEY))
            if (provider == "gemini") {
                assertEquals(KEY, request.header("x-goog-api-key")); assertNull(request.header("Authorization"))
            } else {
                assertEquals("Bearer $KEY", request.header("Authorization")); assertNull(request.header("x-goog-api-key"))
            }
        }
    }

    @Test fun openRouterIsAskedAboutTheKeyBecauseItsModelListAnswersAnyKey() {
        check("openrouter")
        assertEquals("/api/v1/key", requests.single().url.encodedPath)
    }

    @Test fun aWrongKeyIsRefused() {
        val wrong = KeyCheckResult(KeyVerdict.REJECTED, KeyCheck.WRONG_KEY)
        for (provider in listOf("openai", "groq"))
            assertEquals(wrong, check(provider, code = 401, body = """{"error":{"code":"invalid_api_key"}}"""))
        assertEquals("OpenRouter gives no reason", wrong, check("openrouter", code = 401))
        val google = """{"error":{"code":400,"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}"""
        assertEquals("Google calls a wrong key a bad request", wrong, check("gemini", code = 400, body = google))
    }

    @Test fun everyOtherDoubtLeavesTheKeyUsable() {
        for (code in listOf(302, 400, 402, 403, 404, 429, 500, 503)) {
            requests.clear()
            val result = check("groq", code = code, body = "secret-detail $KEY")
            assertEquals("HTTP $code", KeyVerdict.UNKNOWN, result.verdict)
            assertTrue(result.message.contains("Groq") && result.message.contains("$code"))
            assertFalse("the provider's own text can quote the key", result.message.contains(KEY))
            assertEquals("asked once, and no redirect is followed", 1, requests.size)
        }
        assertEquals("a bad request that is not about the key", KeyVerdict.UNKNOWN, check("gemini", code = 400).verdict)
        assertEquals("a working key from an address that is not allowed", KeyVerdict.UNKNOWN,
            check("openai", code = 401, body = """{"error":{"code":"ip_not_authorized"}}""").verdict)
    }

    @Test fun aPhoneThatIsOfflineDoesNotRefuseTheKey() {
        val offline = KeyCheck(OkHttpClient.Builder().addInterceptor { throw IOException("no route $KEY") }.build())
        assertEquals(KeyCheckResult(KeyVerdict.UNKNOWN, "Odicto could not reach Google to test the key."), offline.check("gemini", KEY))
    }

    @Test fun textThatCannotBeAKeyIsRefusedWithoutARequest() {
        for (text in listOf("two words", "line\nbreak", "ключ", "key​", ""))
            assertEquals(KeyVerdict.REJECTED, check("groq", key = text).verdict)
        assertTrue(requests.isEmpty())
    }

    private companion object { const val KEY = "test-private-api-key" }
}
