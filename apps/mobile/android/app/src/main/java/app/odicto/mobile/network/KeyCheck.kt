package app.odicto.mobile.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** [REJECTED] only when the provider says that the key itself is wrong; every other doubt is [UNKNOWN]. */
enum class KeyVerdict(val wire: String) { WORKS("works"), REJECTED("rejected"), UNKNOWN("unknown") }

/** [message] is written for the user and never holds the key or the provider's own text. Empty when the key works. */
data class KeyCheckResult(val verdict: KeyVerdict, val message: String = "")

/**
 * Google's own word for a wrong or expired key. A request is answered with a bad request that names the reason; a Live
 * socket opens and is then closed with 1007 and a sentence. Any other bad request is not the key's fault.
 */
internal fun googleRefusesKey(code: Int, said: String): Boolean = when (code) {
    400, 401 -> "API_KEY_INVALID" in said
    1007 -> said.startsWith("API key", ignoreCase = true)
    else -> false
}

/** The start of an error answer, read for a known reason and never shown or logged. Empty when it cannot be read. */
internal fun Response.said(): String = try { peekBody(16L * 1024).string() } catch (_: IOException) { "" }

/**
 * Asks a provider once whether a key works, when the user saves a new key. The request is a small GET that carries the
 * key and nothing else: no audio, no text, no settings. It uses no quota for speech or answers, and neither the key nor
 * the answer is logged. A key that works here can still lack access to one model.
 */
class KeyCheck(client: OkHttpClient? = null) {
    private val client by lazy {
        (client ?: HttpClients.shared).newBuilder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun check(provider: String, key: String): KeyCheckResult {
        val name = NAMES.getValue(provider)
        // A key travels in a header, where a space or a letter outside plain ASCII cannot stand.
        if (key.isEmpty() || key.any { it !in '!'..'~' }) return KeyCheckResult(KeyVerdict.REJECTED, WRONG_KEY)
        return try {
            client.newCall(request(provider, key)).execute().use { response ->
                when {
                    response.isSuccessful -> KeyCheckResult(KeyVerdict.WORKS)
                    refused(provider, response) -> KeyCheckResult(KeyVerdict.REJECTED, WRONG_KEY)
                    else -> KeyCheckResult(KeyVerdict.UNKNOWN, "$name did not confirm the key (HTTP ${response.code}).")
                }
            }
        } catch (_: IOException) { KeyCheckResult(KeyVerdict.UNKNOWN, "Odicto could not reach $name to test the key.") }
    }

    /**
     * Only the provider's own word for "this key is wrong" counts. The same status can mean something else: OpenAI also
     * answers 401 for an address that is not allowed, and Google answers a wrong or expired key with a bad request.
     */
    private fun refused(provider: String, response: Response): Boolean {
        return when (provider) {
            "gemini" -> googleRefusesKey(response.code, response.said())
            // OpenRouter gives no reason, and this address answers only about the key.
            "openrouter" -> response.code == 401
            else -> response.code == 401 && "invalid_api_key" in response.said()
        }
    }

    private fun request(provider: String, key: String): Request {
        val builder = Request.Builder().url(ENDPOINTS.getValue(provider)).header("Accept", "application/json").get()
        return (if (provider == "gemini") builder.header("x-goog-api-key", key) else builder.header("Authorization", "Bearer $key")).build()
    }

    companion object {
        const val WRONG_KEY = "This key does not work. Copy the whole key and paste it again."
        private val NAMES = mapOf("gemini" to "Google", "groq" to "Groq", "openrouter" to "OpenRouter", "openai" to "OpenAI")
        /** OpenRouter lists its models for any key, so its test asks for the key's own record instead. */
        private val ENDPOINTS = mapOf(
            "gemini" to "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1",
            "groq" to "https://api.groq.com/openai/v1/models",
            "openrouter" to "https://openrouter.ai/api/v1/key",
            "openai" to "https://api.openai.com/v1/models",
        )
        val PROVIDERS: Set<String> = ENDPOINTS.keys
    }
}
