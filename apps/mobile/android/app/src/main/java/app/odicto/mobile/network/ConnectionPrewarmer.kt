package app.odicto.mobile.network

import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Opens a provider's connection while the user is still speaking, so the request after release skips DNS, TCP and
 * TLS: the answer provider's in AI, and Groq's when Groq is the speech provider. Gemini speech needs none: its
 * streamed request opens that connection when the recording starts.
 *
 * Privacy: [DirectVoiceTransport.open] is the only caller, so a warm-up happens only after the user starts a recording,
 * never while the app is idle. The request is a bare HEAD to the provider's root: no API key, no custom header, no
 * body, no query, no user content. The response is discarded and every failure is ignored: the real request that
 * follows opens its own connection if the warm-up did not.
 *
 * Each origin warms at most once per [MIN_INTERVAL_MS], measured on a monotonic clock. A pooled connection that is
 * already warm stays warm without help.
 */
class ConnectionPrewarmer internal constructor(
    private val client: () -> OkHttpClient,
    private val nowMs: () -> Long,
    private val intervalMs: Long = MIN_INTERVAL_MS,
) {
    constructor() : this({ HttpClients.prewarm }, { System.nanoTime() / 1_000_000L })

    private val lastWarm = HashMap<String, Long>()

    /** Starts one HEAD to the origin of [url] unless it warmed recently. Never blocks or throws. True when sent. */
    fun warm(url: String): Boolean {
        return try {
            val origin = originOf(url) ?: return false
            val key = origin.toString()
            synchronized(lastWarm) {
                val now = nowMs()
                val last = lastWarm[key]
                if (last != null && now - last < intervalMs) return false
                lastWarm[key] = now
            }
            client().newCall(Request.Builder().url(origin).head().build()).enqueue(DISCARD)
            true
        } catch (_: Exception) { false }
    }

    /** Warms each origin in parallel: OkHttp runs each HEAD on its own dispatcher thread. */
    fun warmAll(urls: List<String>) { for (url in urls) warm(url) }

    companion object {
        const val MIN_INTERVAL_MS = 20_000L
        const val GROQ = "https://api.groq.com/"
        const val GEMINI = "https://generativelanguage.googleapis.com/"
        const val OPENROUTER = "https://openrouter.ai/"
        val shared: ConnectionPrewarmer by lazy { ConnectionPrewarmer() }

        /** Scheme, host and port only: any path, query, fragment or user info in [url] is dropped. HTTPS only. */
        internal fun originOf(url: String): HttpUrl? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps) return null
            return HttpUrl.Builder().scheme(parsed.scheme).host(parsed.host).port(parsed.port).build()
        }

        private val DISCARD = object : Callback {
            override fun onFailure(call: Call, e: IOException) {}
            override fun onResponse(call: Call, response: Response) { response.close() }
        }
    }
}
