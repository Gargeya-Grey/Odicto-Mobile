package app.odicto.mobile.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.UnknownHostException
import java.util.Collections
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What a fake provider does with one request. */
/** Google's answer to a made-up key, asked on 23 Dec 2026: HTTP 400, and a Live socket closed with 1007 and the same first sentence. */
internal const val GOOGLE_WRONG_KEY = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT",""" +
    """"details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID","domain":"googleapis.com"}]}}"""
internal const val GOOGLE_LIVE_WRONG_KEY = "API key not valid. Please pass a valid API key."

internal sealed interface Reply {
    class Http(val code: Int, val body: String = "{}") : Reply
    class Fail(val error: IOException = IOException("network down")) : Reply
    /** Holds the call until it is cancelled, then fails the way OkHttp does. */
    object Hang : Reply
    /** The phone has no network: the call fails before a byte of it is sent. */
    object Offline : Reply
}

/** One request a fake provider received, with the body as it was written. */
internal class Seen(val request: Request) {
    @Volatile var body: String = ""
    /** What `RequestBody.contentLength()` said before the body was written; -2 when there was no body. */
    @Volatile var declaredLength: Long = -2
    /** The number of UTF-8 bytes the body really had when it was written. */
    @Volatile var writtenBytes: Long = -1
    private val written = CountDownLatch(1)

    fun finished() = written.countDown()
    fun awaitBody(): Seen { check(written.await(5, TimeUnit.SECONDS)) { "the request body was never completed" }; return this }

    val json: JSONObject get() = JSONObject(awaitBody().body)
    val header: String get() = request.header("x-goog-api-key").orEmpty()

    /** The FLAC bytes inside `contents[0].parts[0].inlineData.data`. */
    fun flac(): ByteArray = java.util.Base64.getDecoder().decode(base64())
    fun base64(): String = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
        .getJSONObject("inlineData").getString("data")
    fun transcription(): JSONObject = json.getJSONObject("generationConfig").getJSONObject("audioTranscriptionConfig")
}

/**
 * An OkHttp client with no network. Every request is recorded, its body is written into memory inside the
 * interceptor (a streamed body therefore returns only when the transcriber has queued its end), and [reply] decides
 * the answer from the request's position.
 */
internal class FakeApi(private val offline: (index: Int) -> Boolean = { false }, private val reply: (index: Int, seen: Seen) -> Reply) {
    constructor(vararg replies: Reply) : this({ replies[minOf(it, replies.size - 1)] === Reply.Offline }, { index, _ -> replies[minOf(index, replies.size - 1)] })

    val seen: MutableList<Seen> = Collections.synchronizedList(mutableListOf())
    /** Counted down when a request meets [Reply.Hang]. */
    val hung = CountDownLatch(1)
    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val entry = Seen(request)
        val index = synchronized(seen) { seen.add(entry); seen.size - 1 }
        if (offline(index)) { entry.finished(); throw UnknownHostException("no network") }
        entry.declaredLength = request.body?.contentLength() ?: -2
        val sink = Buffer()
        try { request.body?.writeTo(sink) } finally {
            entry.writtenBytes = sink.size
            entry.body = sink.readUtf8()
            entry.finished()
        }
        when (val answer = reply(index, entry)) {
            is Reply.Http -> Response.Builder().request(request).protocol(Protocol.HTTP_2).code(answer.code).message("fake")
                .body(answer.body.toResponseBody("application/json".toMediaType())).build()
            is Reply.Fail -> throw answer.error
            Reply.Offline -> error("decided before the body")
            Reply.Hang -> {
                hung.countDown()
                val deadline = System.currentTimeMillis() + 5_000
                while (!chain.call().isCanceled() && System.currentTimeMillis() < deadline) Thread.sleep(2)
                throw IOException(if (chain.call().isCanceled()) "Canceled" else "the fake call was never cancelled")
            }
        }
    }.build()

    val count: Int get() = seen.size
    /** Waits until [n] requests have arrived. */
    fun awaitCount(n: Int): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (seen.size < n && System.currentTimeMillis() < deadline) Thread.sleep(2)
        return seen.size >= n
    }
}

/** `{"candidates":[{"content":{"parts":[{"text":...}]}}]}` for [parts]. */
internal fun candidates(vararg parts: String): String = JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("content", JSONObject().put("parts", JSONArray().apply { parts.forEach { put(JSONObject().put("text", it)) } })))).toString()

internal fun speech(text: String) = Reply.Http(200, candidates(text))

/** Deterministic 16 kHz 16-bit mono PCM that a FLAC encoder cannot collapse to a constant. */
internal fun noisePcm(bytes: Int, seed: Long = 5): ByteArray {
    val random = Random(seed)
    val out = ByteArray(bytes)
    var i = 0
    while (i + 1 < bytes) {
        val s = random.nextInt(2_000) - 1_000
        out[i] = s.toByte(); out[i + 1] = (s shr 8).toByte(); i += 2
    }
    return out
}

internal fun flacOf(pcm: ByteArray, count: Int = pcm.size): ByteArray = FlacEncoder().apply { append(pcm, 0, count) }.finish()

/** STREAMINFO fields of a FLAC file: (min frame, max frame, total samples). All zero means "unknown". */
internal fun streamInfo(flac: ByteArray): Triple<Int, Int, Long> {
    fun u(from: Int, count: Int): Long { var v = 0L; for (i in from until from + count) v = (v shl 8) or (flac[i].toLong() and 0xFF); return v }
    return Triple(u(12, 3).toInt(), u(15, 3).toInt(), u(21, 5) and 0xFFFFFFFFFL)
}

internal fun upgrade(request: Request, code: Int = 101): Response =
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake").build()

internal class FakeSocket(private val original: Request) : WebSocket {
    val sent: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val closes: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    @Volatile var cancels = 0
    /** False makes every send fail, the way a closing socket does. */
    @Volatile var accepting = true
    @Volatile var queued = 0L
    override fun request() = original
    override fun queueSize() = queued
    override fun send(text: String): Boolean { if (!accepting) return false; sent.add(text); return true }
    override fun send(bytes: ByteString) = accepting
    override fun close(code: Int, reason: String?): Boolean { closes.add(code); return true }
    override fun cancel() { cancels++ }

    fun sentJson(): List<JSONObject> = sent.map { JSONObject(it) }
    /** The PCM bytes of every audio frame sent on this socket, in order. */
    fun audio(): ByteArray = audioFrames().fold(ByteArray(0)) { acc, frame -> acc + frame }
    fun audioFrames(): List<ByteArray> = sentJson().filter { it.has("realtimeInput") && it.getJSONObject("realtimeInput").has("audio") }.map {
        val audio = it.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEqualsText("audio/pcm;rate=16000", audio.getString("mimeType"))
        java.util.Base64.getDecoder().decode(audio.getString("data"))
    }
    /** The frames that are not audio: setup, activityStart, activityEnd. */
    fun controlNames(): List<String> = sentJson().filter { !(it.has("realtimeInput") && it.getJSONObject("realtimeInput").has("audio")) }.map {
        if (it.has("setup")) "setup" else it.getJSONObject("realtimeInput").keys().next()
    }
    private fun assertEqualsText(expected: String, actual: String) { if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>") }
}

internal class FakeSockets : WebSocket.Factory {
    val sockets: MutableList<FakeSocket> = Collections.synchronizedList(mutableListOf())
    val listeners: MutableList<WebSocketListener> = Collections.synchronizedList(mutableListOf())
    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
        val socket = FakeSocket(request)
        sockets.add(socket); listeners.add(listener)
        return socket
    }

    val last: Int get() = sockets.size - 1
    fun open(i: Int = last) = listeners[i].onOpen(sockets[i], upgrade(sockets[i].request()))
    fun say(json: String, i: Int = last) = listeners[i].onMessage(sockets[i], json)
    fun setupComplete(i: Int = last) = say("{\"setupComplete\":{}}", i)
    /** Handshake and setup acknowledgement, the way a healthy server answers. */
    fun ready(i: Int = last) { open(i); setupComplete(i) }
    fun fail(i: Int = last, error: Throwable = IOException("connection reset"), http: Int? = null) =
        listeners[i].onFailure(sockets[i], error, http?.let { upgrade(sockets[i].request(), it) })
    fun closing(code: Int, i: Int = last, reason: String = "server") = listeners[i].onClosing(sockets[i], code, reason)
    fun interim(text: String, i: Int = last) = say(JSONObject().put("serverContent", JSONObject().put("interimInputTranscription", JSONObject().put("text", text))).toString(), i)
    fun finalText(text: String, turnDone: Boolean = false, i: Int = last) = say(JSONObject().put("serverContent", JSONObject()
        .put("inputTranscription", JSONObject().put("text", text)).apply { if (turnDone) put("generationComplete", true) }).toString(), i)
}

internal fun hasDevanagari(text: String) = text.any { it.code in 0x0900..0x097F }

/** An HTTP/1.1 server that reads chunked and fixed-length bodies, replies from [replies] in order, and keeps what it read. */
internal class WireServer(private val replies: List<Pair<Int, String>>, private val answerBeforeBody: Set<Int> = emptySet()) : AutoCloseable {
    private val claimed = java.util.concurrent.atomic.AtomicInteger()
    private val server = java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
    class Got(val headers: Map<String, String>, val body: ByteArray)
    val requests: MutableList<Got> = Collections.synchronizedList(mutableListOf())
    val connections = java.util.concurrent.atomic.AtomicInteger()
    val url get() = "http://127.0.0.1:${server.localPort}/v1beta/models/gemini-transcribe-1:generateContent"

    init {
        Thread {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: IOException) { break }
                connections.incrementAndGet()
                Thread { serve(socket) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun serve(socket: java.net.Socket) = socket.use {
        val input = it.getInputStream().buffered()
        val output = it.getOutputStream()
        try {
            while (true) {
                val head = readLines(input) ?: return
                val headers = head.drop(1).associate { line -> line.substringBefore(':').lowercase() to line.substringAfter(':').trim() }
                val claim = claimed.getAndIncrement()
                if (claim in answerBeforeBody) {
                    // A load balancer that refuses the request before it has read the body, then hangs up.
                    requests.add(Got(headers, ByteArray(0)))
                    val early = replies[minOf(claim, replies.size - 1)].let { (code, text) -> "HTTP/1.1 $code X\r\nContent-Length: ${text.toByteArray().size}\r\nConnection: close\r\n\r\n$text" }
                    output.write(early.toByteArray()); output.flush()
                    return
                }
                val body = if (headers["transfer-encoding"] == "chunked") readChunked(input)
                    else ByteArray(headers["content-length"]?.toInt() ?: 0).also { buffer -> var n = 0; while (n < buffer.size) { val c = input.read(buffer, n, buffer.size - n); if (c < 0) return; n += c } }
                val index = claim
                requests.add(Got(headers, body))
                val (code, text) = replies[minOf(index, replies.size - 1)]
                val bytes = text.toByteArray()
                output.write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray() + bytes)
                output.flush()
            }
        } catch (_: IOException) {}
    }

    private fun readLines(input: java.io.InputStream): List<String>? {
        val lines = mutableListOf<String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) return lines
            lines += line
        }
    }

    private fun readLine(input: java.io.InputStream): String? {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) return out.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            out.write(b)
        }
    }

    private fun readChunked(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val size = readLine(input)!!.trim().substringBefore(';').toInt(16)
            if (size == 0) { readLine(input); return out.toByteArray() }
            val chunk = ByteArray(size)
            var n = 0
            while (n < size) { val c = input.read(chunk, n, size - n); if (c < 0) throw IOException("short chunk"); n += c }
            out.write(chunk)
            readLine(input)
        }
    }

    override fun close() = server.close()
}
