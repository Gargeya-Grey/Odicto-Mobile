package app.odicto.mobile.network

import app.odicto.mobile.BuildConfig
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * One connection pool for every provider call. A dictation reuses the TLS connection the previous one opened instead
 * of paying DNS, TCP and TLS again, and AI mode's second call reuses its provider's connection too. Idle connections
 * close after two minutes and carry no pings, so nothing is sent while the app is idle. Built on first use.
 */
object HttpClients {
    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .followRedirects(false).followSslRedirects(false)
            .apply { if (BuildConfig.DEBUG) eventListenerFactory { PhaseTimings { runCatching { android.util.Log.i("OdictoNet", it) } } } }
            .build()
    }
    /** The Gemini or OpenRouter answer, and Groq's one whole-recording request when Groq is the speech provider. */
    val voice: OkHttpClient by lazy {
        shared.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()
    }
    /** OpenAI Live: the socket pings while it is open. */
    val live: OkHttpClient by lazy { voice.newBuilder().pingInterval(20, TimeUnit.SECONDS).build() }
    /**
     * Gemini Live: a shorter ping, so a dead link is found in seconds. Losing the socket costs nothing there, because
     * [GeminiLiveSession] opens a new one and sends the audio again.
     */
    val geminiLive: OkHttpClient by lazy { voice.newBuilder().pingInterval(8, TimeUnit.SECONDS).build() }
    /**
     * [GeminiTranscriber]'s streamed request: its body is written while the user speaks, so the call has no total
     * limit. Each write and each read still has one, and the recording itself ends at its own limit.
     */
    val transcribeStream: OkHttpClient by lazy {
        shared.newBuilder().connectTimeout(10, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
    }
    /**
     * [GeminiTranscriber]'s repeat requests. No client-wide total: the transcriber gives each call the time that its
     * recording needs on a slow link, out of one budget. A write that stalls still ends after 15 seconds.
     */
    val transcribe: OkHttpClient by lazy { voice.newBuilder().writeTimeout(15, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build() }
    /** [GroqTranscriber]'s formatting pass in Raw: a hard 5.5-second limit, so it can never stall a dictation. */
    val groqFormat: OkHttpClient by lazy { voice.newBuilder().callTimeout(GroqTranscriber.FORMAT_TIMEOUT_MS, TimeUnit.MILLISECONDS).build() }
    /**
     * [ConnectionPrewarmer] only: an empty HEAD that opens DNS, TCP and TLS in the shared pool while the user speaks.
     * Short timeouts, so a slow network gives up on the warm-up instead of holding a dispatcher slot.
     */
    val prewarm: OkHttpClient by lazy {
        voice.newBuilder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.SECONDS).callTimeout(2, TimeUnit.SECONDS).build()
    }
}

/** Debug builds only: how long each phase of one provider call took. Host, sizes and durations; never content. */
internal class PhaseTimings(private val log: (String) -> Unit) : EventListener() {
    private var start = 0L
    private var dnsAt = 0L
    private var connectAt = 0L
    private var tlsAt = 0L
    private var dns = -1L
    private var connect = -1L
    private var tls = -1L
    private var sent = -1L
    private var uploaded = 0L
    private var firstByte = -1L
    private var connected = false
    private fun now() = System.nanoTime()
    private fun since(at: Long) = (now() - at) / 1_000_000
    override fun callStart(call: Call) { start = now() }
    override fun dnsStart(call: Call, domainName: String) { dnsAt = now() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) { dns = since(dnsAt) }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { connected = true; connectAt = now() }
    override fun secureConnectStart(call: Call) { tlsAt = now() }
    override fun secureConnectEnd(call: Call, handshake: Handshake?) { tls = since(tlsAt) }
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) { connect = since(connectAt) }
    override fun requestBodyEnd(call: Call, byteCount: Long) { sent = since(start); uploaded = byteCount }
    override fun responseHeadersStart(call: Call) { firstByte = since(start) }
    override fun callEnd(call: Call) = report(call, "ok")
    override fun callFailed(call: Call, ioe: IOException) = report(call, ioe.javaClass.simpleName)
    private fun report(call: Call, outcome: String) = log(
        "${call.request().url.host} $outcome total=${since(start)}ms reused=${!connected} dns=${dns}ms connect=${connect}ms " +
            "tls=${tls}ms upload=${uploaded}B sent=${sent}ms firstByte=${firstByte}ms")
}
