package no.sobernetics.streamlord.intellij.inspector

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import no.sobernetics.streamlord.analysis.DatastarFrame
import no.sobernetics.streamlord.analysis.Requests
import no.sobernetics.streamlord.analysis.SseMessage
import no.sobernetics.streamlord.analysis.SseParser
import no.sobernetics.streamlord.analysis.decodeDatastar
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.SocketException
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.UnresolvedAddressException
import java.security.cert.CertificateException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/**
 * The network half of the Stream Inspector, free of any editor API so it can be tested against a
 * real server. Opens a Datastar request exactly as the browser client would (signals in the
 * query string for GET and DELETE, in the body otherwise, `Datastar-Request: true`) and reports
 * what comes back. The URL and the signals are the ones the curl export writes.
 */
class StreamClient(
    /** Where a request runs; cancelling it ends every request under way. */
    private val scope: CoroutineScope,
    /** How long a connection may take to open, the TLS handshake included; once it is open, nothing but Stop ends a request. */
    connectTimeout: Duration = CONNECT_TIMEOUT,
) {
    enum class Status { CONNECTING, OPEN, CLOSED }

    data class NonSseResponse(
        val http: String,
        val contentType: String,
        val body: String,
        val headers: Map<String, String>,
    )

    interface Handlers {
        fun onStatus(
            status: Status,
            http: String? = null,
            contentType: String? = null,
        ) {}

        fun onFrame(frame: DatastarFrame) {}

        /** A message the page applies nothing of, such as a keep-alive comment or an id alone, as it was written; see [SseMessage.quiet]. */
        fun onQuiet(text: String) {}

        fun onNonSse(response: NonSseResponse) {}

        fun onError(message: String) {}
    }

    /** A running request; [close] aborts it. */
    class Connection internal constructor(
        private val job: Job,
        private val aborted: AtomicBoolean,
        private val stream: AtomicReferenceStream,
    ) : AutoCloseable {
        override fun close() {
            aborted.set(true)
            stream.close()
            job.cancel()
        }
    }

    internal class AtomicReferenceStream {
        @Volatile
        var stream: InputStream? = null

        fun close() {
            runCatching { stream?.close() }
        }
    }

    private val client: HttpClient =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(connectTimeout)
            .build()

    /** Open the stream and pump events to the handlers until it closes, errors or is aborted. [signals] is JSON as the user wrote it. */
    fun open(
        url: String,
        method: String,
        signals: String,
        headers: Map<String, String>,
        handlers: Handlers,
    ): Connection {
        val aborted = AtomicBoolean(false)
        val holder = AtomicReferenceStream()
        val job = scope.launch { run(url, method, signals, headers, handlers, aborted, holder) }
        return Connection(job, aborted, holder)
    }

    private suspend fun run(
        url: String,
        method: String,
        signals: String,
        headers: Map<String, String>,
        handlers: Handlers,
        aborted: AtomicBoolean,
        holder: AtomicReferenceStream,
    ) {
        val sent =
            when (val r = Requests.streamRequest(url, method, signals, headers)) {
                is Requests.StreamRequest.Refused -> return handlers.onError(r.error)
                is Requests.StreamRequest.Sent -> r
            }
        val request =
            try {
                build(sent.url, sent)
            } catch (e: Exception) {
                // A header the HTTP client will not set, such as Host, or a port that is not a number.
                handlers.onError("Cannot send the request: ${e.message ?: e.javaClass.simpleName}")
                return
            }
        handlers.onStatus(Status.CONNECTING)
        var answered = false
        try {
            val response =
                blocking {
                    try {
                        // Held on the thread that got it: a cancellation as it arrives drops the answer, and the body with it.
                        client.send(request, HttpResponse.BodyHandlers.ofInputStream()).also { holder.stream = it.body() }
                    } catch (e: ConnectException) {
                        /*
                         * localhost is 127.0.0.1 first, and Java's client tries no other address. A
                         * server listening on ::1 alone is reached by curl and the browser, and by the
                         * VS Code inspector, so it is tried here before the refusal is reported.
                         */
                        val v6 = ipv6Loopback(sent.url) ?: throw e
                        try {
                            client
                                .send(build(v6, sent), HttpResponse.BodyHandlers.ofInputStream())
                                .also { holder.stream = it.body() }
                        } catch (v6Failed: IOException) {
                            // A machine without IPv6 fails ::1 in words of its own; the refusal on 127.0.0.1 is the news then.
                            if (failure(v6Failed, false) != null) throw v6Failed
                            throw e.apply { addSuppressed(v6Failed) }
                        }
                    }
                }
            answered = true
            response.body().use { body ->
                // A close that came while the request was in flight is honoured here, and the response is never reported open.
                if (aborted.get()) {
                    handlers.onStatus(Status.CLOSED)
                    return
                }
                // Every value, joined as fetch's Headers.get joins them, so a second type is seen.
                val contentType = response.headers().allValues("content-type").joinToString(", ")
                val http = "${response.statusCode()} ${reason(response.statusCode())}".trim()
                handlers.onStatus(Status.OPEN, http, contentType)
                if (!Requests.readsAsStream(response.statusCode(), contentType)) {
                    val text =
                        Requests.unreadBody(response.statusCode(), contentType) ?: run {
                            // Up to the limit, so a large response does not land in memory whole.
                            val bytes = blocking { body.readNBytes(Requests.NON_STREAM_LIMIT + 1) }
                            val read = String(bytes, 0, minOf(bytes.size, Requests.NON_STREAM_LIMIT), Charsets.UTF_8)
                            if (bytes.size > Requests.NON_STREAM_LIMIT) read + Requests.NON_STREAM_CUT else read
                        }
                    val datastarHeaders = LinkedHashMap<String, String>()
                    for ((k, v) in response.headers().map()) {
                        if (k.lowercase().startsWith("datastar-")) {
                            datastarHeaders[k.lowercase()] =
                                v.joinToString(", ")
                        }
                    }
                    handlers.onNonSse(NonSseResponse(http, contentType, text, datastarHeaders))
                    handlers.onStatus(Status.CLOSED)
                    return
                }
                pump(body, handlers, aborted)
            }
            handlers.onStatus(Status.CLOSED)
        } catch (e: Exception) {
            holder.close()
            // A request that was closed, or whose scope ended, has not failed, however the read under way put it.
            val failed = !aborted.get() && e !is CancellationException && currentCoroutineContext().isActive
            if (failed) handlers.onError(describe(e, sent.url, answered))
            handlers.onStatus(Status.CLOSED)
            currentCoroutineContext().ensureActive()
        }
    }

    private fun build(
        url: String,
        sent: Requests.StreamRequest.Sent,
    ): HttpRequest {
        val builder = HttpRequest.newBuilder(URI(url))
        // The user's headers replace the client's own, Content-Type included, as they do in the client.
        for ((k, v) in sent.headers) builder.setHeader(k, v)
        val body = sent.body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        builder.method(sent.method, body)
        return builder.build()
    }

    companion object {
        /**
         * Read an event stream from [body] and hand each message to [handlers], until it ends or [aborted] is set.
         *
         * The reader keeps a character split between two reads for the next one and turns a byte that is not
         * UTF-8 into U+FFFD, as the browser's decoder does. It is not closed here: closing it waits for a read
         * under way, and [Connection.close] ends one by closing [body] itself.
         */
        internal suspend fun pump(
            body: InputStream,
            handlers: Handlers,
            aborted: AtomicBoolean,
        ) {
            val reader = InputStreamReader(body, Charsets.UTF_8)
            val parser = SseParser()
            val buffer = CharArray(8192)

            fun show(msg: SseMessage) {
                val quiet = msg.quiet
                if (quiet != null) handlers.onQuiet(quiet) else handlers.onFrame(decodeDatastar(msg))
            }
            // A byte order mark is the parser's to drop, before each field as the client drops it.
            while (!aborted.get()) {
                val n = blocking { reader.read(buffer) }
                if (n < 0) {
                    parser.finish()?.let(::show)
                    break
                }
                parser.feed(String(buffer, 0, n)).forEach(::show)
            }
        }

        /**
         * Network I/O, which blocks its thread: on the IO dispatcher for as long as it lasts and no longer, and
         * interrupted when the request is cancelled, which is how a blocked read lets go.
         */
        private suspend fun <T> blocking(io: () -> T): T = runInterruptible(Dispatchers.IO) { io() }

        private val LOCALHOST = Regex("""^(https?://(?:[^@/?#]*@)?)localhost(?=[:/?#]|$)""", RegexOption.IGNORE_CASE)

        /** [url] with its host `localhost` written as `[::1]`, or null when the host is something else. */
        fun ipv6Loopback(url: String): String? = LOCALHOST.find(url)?.let { url.replaceRange(it.range, "${it.groupValues[1]}[::1]") }

        /** As long as the VS Code inspector waits for a connection. */
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)

        /** What the inspector says about [e], which ended the request to [url] before its response came, or while it was read when [answered]. */
        fun describe(
            e: Throwable,
            url: String,
            answered: Boolean = false,
        ): String = failure(e, answered)?.let { Requests.failure(it, url) } ?: e.message ?: e.javaClass.simpleName

        /** The failure the analysis has words for, read from what Java's client throws, or null for any other. */
        private fun failure(
            e: Throwable,
            answered: Boolean,
        ): Requests.Failure? {
            val chain = generateSequence(e) { it.cause }.toList()
            // The system's own error, which Java names only in words; a refusal comes as a ConnectException alone.
            val system = chain.firstOrNull { it is SocketException && it !is ConnectException }
            return when {
                answered -> {
                    if (e is IOException) Requests.Failure.CUT else null
                }

                // Before the ConnectException it holds as its cause.
                chain.any { it is HttpConnectTimeoutException } -> {
                    Requests.Failure.TIMEOUT
                }

                // Java's client wraps a host without an address in a ConnectException too.
                chain.any { it is UnknownHostException || it is UnresolvedAddressException } -> {
                    Requests.Failure.UNRESOLVED
                }

                chain.any { it is SSLHandshakeException } && chain.any { it is CertificateException } -> {
                    Requests.Failure.UNTRUSTED
                }

                // The JDK has no type of its own for a record that is not TLS, only these words.
                chain.any { it is SSLException && it.message == "Unrecognized SSL message, plaintext connection?" } -> {
                    Requests.Failure.PLAINTEXT
                }

                chain.any { it is ConnectException } -> {
                    when {
                        system == null -> Requests.Failure.REFUSED
                        system.message?.startsWith("Connection reset") == true -> Requests.Failure.RESET
                        else -> null
                    }
                }

                chain.any { it is EOFException } || system != null -> {
                    Requests.Failure.UNANSWERED
                }

                else -> {
                    null
                }
            }
        }

        fun reason(status: Int): String =
            when (status) {
                200 -> "OK"
                201 -> "Created"
                204 -> "No Content"
                301 -> "Moved Permanently"
                302 -> "Found"
                304 -> "Not Modified"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                404 -> "Not Found"
                405 -> "Method Not Allowed"
                409 -> "Conflict"
                422 -> "Unprocessable Content"
                429 -> "Too Many Requests"
                500 -> "Internal Server Error"
                502 -> "Bad Gateway"
                503 -> "Service Unavailable"
                else -> ""
            }
    }
}
