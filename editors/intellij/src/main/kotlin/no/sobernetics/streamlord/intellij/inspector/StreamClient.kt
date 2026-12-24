package no.sobernetics.streamlord.intellij.inspector

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import no.sobernetics.streamlord.analysis.DatastarFrame
import no.sobernetics.streamlord.analysis.Requests
import no.sobernetics.streamlord.analysis.SseMessage
import no.sobernetics.streamlord.analysis.SseParser
import no.sobernetics.streamlord.analysis.decodeDatastar
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

/**
 * The network half of the Stream Inspector, free of any editor API so it can be tested against a
 * real server. Opens a Datastar request exactly as the browser client would (signals in the
 * query string for GET and DELETE, in the body otherwise, `Datastar-Request: true`) and reports
 * what comes back. The URL and the signals are the ones the curl export writes. It speaks HTTP/1.1
 * itself (Http1.kt says why) and follows redirects by the analysis's rules, as the VS Code inspector does.
 */
class StreamClient(
    /** Where a request runs; cancelling it ends every request under way. */
    private val scope: CoroutineScope,
    /** How long a connection may take to open, the TLS handshake included; once it is open, nothing but Stop ends a request. */
    private val connectTimeout: Duration = CONNECT_TIMEOUT,
    /** The TLS context to trust servers by; null for the JVM's default, which IntelliJ makes its own, asking about a certificate it does not know. */
    private val tls: SSLContext? = null,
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
        private val held: Held,
    ) : AutoCloseable {
        override fun close() {
            aborted.set(true)
            held.close()
            job.cancel()
        }
    }

    /** The socket a request has open. A socket lets go of a blocked connect or read only when it is closed, so closing this ends the request. */
    internal class Held : Closeable {
        @Volatile private var open: Closeable? = null

        @Volatile private var closed = false

        fun hold(socket: Closeable) {
            open = socket
            if (closed) socket.close()
        }

        override fun close() {
            closed = true
            runCatching { open?.close() }
        }
    }

    /** Open the stream and pump events to the handlers until it closes, errors or is aborted. [signals] is JSON as the user wrote it. */
    fun open(
        url: String,
        method: String,
        signals: String,
        headers: Map<String, String>,
        handlers: Handlers,
    ): Connection {
        val aborted = AtomicBoolean(false)
        val held = Held()
        val job = scope.launch { run(url, method, signals, headers, handlers, aborted, held) }
        return Connection(job, aborted, held)
    }

    /** A response: its head and its body as framed, on [socket]. */
    private class Answer(
        val head: Head,
        val body: InputStream,
        val socket: Socket,
    )

    private suspend fun run(
        url: String,
        method: String,
        signals: String,
        headers: Map<String, String>,
        handlers: Handlers,
        aborted: AtomicBoolean,
        held: Held,
    ) {
        var sent =
            when (val r = Requests.streamRequest(url, method, signals, headers)) {
                is Requests.StreamRequest.Refused -> return handlers.onError(r.error)
                is Requests.StreamRequest.Sent -> r
            }
        handlers.onStatus(Status.CONNECTING)
        try {
            var answer = blocking(held) { exchange(sent, held) }
            var followed = 0
            while (true) {
                val location = answer.head.values("location").firstOrNull()
                val r = Requests.redirect(sent, answer.head.status, location, location?.let { resolve(sent.url, it) }, followed)
                val next =
                    when (r) {
                        null -> break
                        is Requests.StreamRequest.Refused -> throw Redirect(r.error)
                        is Requests.StreamRequest.Sent -> r
                    }
                answer.socket.closeQuietly()
                sent = next
                followed++
                answer = blocking(held) { exchange(next, held) }
            }
            read(answer, sent, handlers, aborted, held)
            handlers.onStatus(Status.CLOSED)
        } catch (e: Exception) {
            held.close()
            // A request that was closed, or whose scope ended, has not failed, however the read under way put it.
            val failed = !aborted.get() && e !is CancellationException && currentCoroutineContext().isActive
            if (failed) handlers.onError(describe(e))
            handlers.onStatus(Status.CLOSED)
            currentCoroutineContext().ensureActive()
        }
    }

    /** Show [answer] to [sent]: the status, and then its body as a stream of events or as a response without one. */
    private suspend fun read(
        answer: Answer,
        sent: Requests.StreamRequest.Sent,
        handlers: Handlers,
        aborted: AtomicBoolean,
        held: Held,
    ) {
        answer.socket.use {
            // A close that came while the request was in flight is honoured here, and the response is never reported open.
            if (aborted.get()) return
            val head = answer.head
            val contentType = head.values("content-type").joinToString(", ")
            val http = "${head.status} ${head.reason}".trim()
            handlers.onStatus(Status.OPEN, http, contentType)
            val unread = Requests.unreadBody(head.status, contentType)
            val body =
                if (unread != null) {
                    InputStream.nullInputStream()
                } else {
                    val decoding = Requests.contentDecoding(head.value("content-encoding"), DECODES)
                    decoding.error?.let { throw Failed(null, sent.url, IOException(it)) }
                    blocking(held) { step(sent.url, ::bodyFailure) { decoded(answer.body, decoding.undo) } }
                }
            if (!Requests.readsAsStream(head.status, contentType)) {
                val text =
                    unread ?: run {
                        // Up to the limit, so a large response does not land in memory whole.
                        val bytes = blocking(held) { step(sent.url, ::bodyFailure) { body.readNBytes(Requests.NON_STREAM_LIMIT + 1) } }
                        val read = String(bytes, 0, minOf(bytes.size, Requests.NON_STREAM_LIMIT), Charsets.UTF_8)
                        if (bytes.size > Requests.NON_STREAM_LIMIT) read + Requests.NON_STREAM_CUT else read
                    }
                val datastarHeaders = LinkedHashMap<String, String>()
                for ((name, _) in head.headers) {
                    val key = name.lowercase()
                    if (key.startsWith("datastar-")) datastarHeaders[key] = head.value(key)!!
                }
                handlers.onNonSse(NonSseResponse(http, contentType, text, datastarHeaders))
                return
            }
            try {
                pump(body, handlers, aborted)
            } catch (e: IOException) {
                throw Failed(bodyFailure(e), sent.url, e)
            }
        }
    }

    /** The response to [sent] on a connection of its own, its head read; its socket is in [held] from the moment it exists. */
    private fun exchange(
        sent: Requests.StreamRequest.Sent,
        held: Held,
    ): Answer {
        val uri = URI(sent.url)
        val https = uri.scheme.equals("https", ignoreCase = true)
        val name = uri.host.removePrefix("[").removeSuffix("]")
        val defaultPort = if (https) 443 else 80
        val port = uri.port.takeIf { it >= 0 } ?: defaultPort
        val hostHeader = if (port == defaultPort) uri.host else "${uri.host}:$port"
        val deadline = System.nanoTime() + connectTimeout.toNanos()
        val proxy = proxyFor(uri, name)
        var socket = connect(name, port, proxy, held, sent.url)
        if (https) {
            if (proxy.type() == Proxy.Type.HTTP) tunnel(socket, hostHeader, proxy, deadline)
            socket = handshake(socket, name, port, deadline, sent.url).also(held::hold)
        }
        val body = sent.body?.toByteArray(Charsets.UTF_8)
        val head = requestHead(sent, uri, hostHeader, absolute = !https && proxy.type() == Proxy.Type.HTTP, bodyLength = body?.size)
        step(sent.url, ::sendFailure) {
            socket.getOutputStream().apply {
                write(head)
                body?.let(::write)
                flush()
            }
        }
        val input = BufferedInputStream(socket.getInputStream())
        return step(sent.url, ::headFailure) { readHead(input).let { Answer(it, framedBody(it, sent.method, input), socket) } }
    }

    /** The proxy the IDE's settings name for [uri], or none for the machine itself, which a browser never sends through a proxy. */
    private fun proxyFor(
        uri: URI,
        host: String,
    ): Proxy {
        if (isLoopback(host)) return Proxy.NO_PROXY
        // IntelliJ makes its selector, which reads the IDE's proxy settings, the JVM's default.
        return runCatching { ProxySelector.getDefault()?.select(uri)?.firstOrNull() }.getOrNull() ?: Proxy.NO_PROXY
    }

    /** A socket connected to [host] at [port], directly or through [proxy]. */
    private fun connect(
        host: String,
        port: Int,
        proxy: Proxy,
        held: Held,
        url: String,
    ): Socket {
        val timeout = connectTimeout.toMillis().toInt()
        if (proxy.type() != Proxy.Type.DIRECT) {
            val address = proxy.address() as InetSocketAddress
            val socks = proxy.type() == Proxy.Type.SOCKS
            val socket = (if (socks) Socket(proxy) else Socket()).also(held::hold)
            // A SOCKS proxy is handed the name to resolve; an HTTP proxy is connected to.
            val target = if (socks) InetSocketAddress.createUnresolved(host, port) else InetSocketAddress(address.hostString, address.port)
            step(proxyUrl(proxy), { e -> connectFailure(e)?.let { Requests.Failure.PROXY } }) {
                socket.connect(target, timeout)
            }
            return socket
        }
        val addresses = step(url, ::connectFailure) { InetAddress.getAllByName(host) }
        var refused: Failed? = null
        for (address in addresses) {
            val socket = Socket().also(held::hold)
            try {
                socket.connect(InetSocketAddress(address, port), timeout)
                return socket
            } catch (e: IOException) {
                socket.closeQuietly()
                val failed = connectFailed(e, url)
                // localhost is 127.0.0.1 and ::1, and a server may listen on one of them alone, as a browser finds.
                if (failed.kind == Requests.Failure.REFUSED) {
                    refused = refused ?: failed
                    continue
                }
                // A machine without IPv6 fails ::1 in words of its own; the refusal before it is the news then.
                throw if (failed.kind == null && refused != null) refused else failed
            }
        }
        throw refused ?: Failed(Requests.Failure.UNRESOLVED, url, UnknownHostException(host))
    }

    /** Through an HTTP proxy, https goes in a tunnel the proxy opens to [authority]. */
    private fun tunnel(
        socket: Socket,
        authority: String,
        proxy: Proxy,
        deadline: Long,
    ) {
        val proxyUrl = proxyUrl(proxy)
        // Read a byte at a time, so nothing of what comes after the proxy's head is taken from the tunnel.
        val head =
            step(proxyUrl, ::headFailure) {
                socket.soTimeout = remaining(deadline)
                socket.getOutputStream().apply {
                    write("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    flush()
                }
                readHead(socket.getInputStream()).also { socket.soTimeout = 0 }
            }
        // A browser fails the request, and shows nothing of the proxy's answer as the server's.
        if (head.status !in 200..299) {
            val (host, port) = proxyUrl.removePrefix("http://").let { it.substringBeforeLast(':') to it.substringAfterLast(':') }
            throw Failed(
                null,
                proxyUrl,
                IOException(
                    "The proxy at $host:$port did not open a tunnel to $authority: it answered ${head.status} ${head.reason}".trim() + ".",
                ),
            )
        }
    }

    /** The URL of [proxy]'s address, an IPv6 one in brackets, for the failures that name it. */
    private fun proxyUrl(proxy: Proxy): String =
        (proxy.address() as InetSocketAddress).let { a -> "http://${a.hostString.let { if (':' in it) "[$it]" else it }}:${a.port}" }

    /** [socket] with TLS over it, the handshake done within the connect timeout and the certificate checked for [host]. */
    private fun handshake(
        socket: Socket,
        host: String,
        port: Int,
        deadline: Long,
        url: String,
    ): SSLSocket {
        val secure = (tls ?: SSLContext.getDefault()).socketFactory.createSocket(socket, host, port, true) as SSLSocket
        secure.sslParameters =
            secure.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                applicationProtocols = arrayOf("http/1.1")
            }
        step(url, ::tlsFailure) {
            secure.soTimeout = remaining(deadline)
            secure.startHandshake()
            secure.soTimeout = 0
        }
        return secure
    }

    private fun decoded(
        body: InputStream,
        undo: List<String>,
    ): InputStream {
        if (undo.isEmpty()) return body
        // An empty body has no coding to undo, as a browser has it; the JDK's decoders would call it cut.
        val peek = PushbackInputStream(body, 1)
        val first = peek.read()
        if (first < 0) return InputStream.nullInputStream()
        peek.unread(first)
        return undo.fold<String, InputStream>(peek) { input, coding ->
            when (coding) {
                "gzip" -> GZIPInputStream(input)
                else -> InflaterInputStream(input)
            }
        }
    }

    /** A redirect the analysis refused, said in its words. */
    private class Redirect(
        message: String,
    ) : IOException(message)

    /** A step that failed, read once where it failed: the failure the analysis has words for, if any, and the URL it names. */
    internal class Failed(
        val kind: Requests.Failure?,
        val url: String,
        cause: IOException,
    ) : IOException(cause.message, cause)

    companion object {
        /** As long as the VS Code inspector waits for a connection. */
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)

        /**
         * Read an event stream from [body] and hand each message to [handlers], until it ends or [aborted] is set.
         *
         * The reader keeps a character split between two reads for the next one and turns a byte that is not
         * UTF-8 into U+FFFD, as the browser's decoder does. It is not closed here: [Connection.close] ends a
         * read under way by closing the socket under it.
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
                val n = blocking(body) { reader.read(buffer) }
                if (n < 0) {
                    parser.finish()?.let(::show)
                    break
                }
                parser.feed(String(buffer, 0, n)).forEach(::show)
            }
        }

        /**
         * Network I/O, which blocks its thread: on the IO dispatcher for as long as it lasts, and ended by
         * closing [held] when the request is cancelled, since a socket does not let go for an interrupt.
         */
        private suspend fun <T> blocking(
            held: Closeable,
            io: () -> T,
        ): T =
            coroutineScope {
                val work = async(Dispatchers.IO) { io() }
                try {
                    work.await()
                } catch (e: CancellationException) {
                    runCatching { held.close() }
                    throw e
                }
            }

        /** The milliseconds left until [deadline], at least one; a deadline that has passed is a timeout. */
        private fun remaining(deadline: Long): Int {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException("The connect timeout passed")
            return left.toInt()
        }

        /** [io], whose IOException is read as [kind] reads it, naming [url]. */
        private inline fun <T> step(
            url: String,
            kind: (IOException) -> Requests.Failure?,
            io: () -> T,
        ): T =
            try {
                io()
            } catch (e: Failed) {
                throw e
            } catch (e: IOException) {
                throw Failed(kind(e), url, e)
            }

        /** What the inspector says about [e], which ended a request. */
        fun describe(e: Throwable): String =
            (e as? Failed)?.let { f -> f.kind?.let { Requests.failure(it, f.url) } ?: f.cause?.message }
                ?: e.message
                ?: e.javaClass.simpleName

        private fun Throwable.chain() = generateSequence(this) { it.cause }

        private val NOT_TLS = setOf("Unsupported or unrecognized SSL message", "Unrecognized SSL message, plaintext connection?")

        /** The connect to [url] that failed with [e], read as [connectFailure] reads it. */
        internal fun connectFailed(
            e: IOException,
            url: String,
        ): Failed = Failed(connectFailure(e), url, e)

        /** A connection that did not open: nothing listens, nothing answers in time, no such host, or something there turned it away. */
        private fun connectFailure(e: IOException): Requests.Failure? =
            when {
                e is UnknownHostException -> Requests.Failure.UNRESOLVED

                e is SocketTimeoutException -> Requests.Failure.TIMEOUT

                e is ConnectException -> Requests.Failure.REFUSED

                // The system's own error, which Java names only in words.
                e is SocketException && e.message?.startsWith("Connection reset") == true -> Requests.Failure.RESET

                else -> null
            }

        private fun tlsFailure(e: IOException): Requests.Failure? =
            when {
                e.chain().any { it is SSLHandshakeException } && e.chain().any { it is CertificateException } -> {
                    Requests.Failure.UNTRUSTED
                }

                // The JDK has no type of its own for a record that is not TLS, only these words, which its socket and its engine each have.
                e.chain().any { it is SSLException && it.message in NOT_TLS } -> {
                    Requests.Failure.PLAINTEXT
                }

                e is SocketTimeoutException -> {
                    Requests.Failure.TIMEOUT
                }

                e.chain().any { it is EOFException || it is SocketException } -> {
                    Requests.Failure.UNANSWERED
                }

                else -> {
                    null
                }
            }

        /** The request could not be written: the server closed the connection before it read it. */
        private fun sendFailure(e: IOException): Requests.Failure? = if (e is SocketException) Requests.Failure.UNANSWERED else null

        private fun headFailure(e: IOException): Requests.Failure? =
            when (e) {
                is NotHttp -> Requests.Failure.NOT_HTTP
                is EOFException, is SocketException -> Requests.Failure.UNANSWERED
                else -> null
            }

        /** A body that broke off; one that is no gzip or deflate is said in the JDK's words. */
        private fun bodyFailure(e: IOException): Requests.Failure? = if (e is ZipException) null else Requests.Failure.CUT

        /**
         * [location] read against [base] by RFC 3986's algorithm (5.2.2), which a browser's URL parser follows for
         * every Location java.net.URI can read; `URI.resolve` follows RFC 2396 and reads `?q` and `../` otherwise.
         * Null when java.net.URI cannot read [location]; the analysis judges the rest. The fragment is never sent.
         */
        private fun resolve(
            base: String,
            location: String,
        ): String? {
            val r = runCatching { URI(URI(location).toASCIIString()) }.getOrNull() ?: return null
            val b = URI(base)
            val query = { q: String? -> q?.let { "?$it" } ?: "" }
            return when {
                r.scheme != null -> {
                    "${r.scheme}://${r.rawAuthority ?: ""}${withoutDots(r.rawPath ?: "")}${query(r.rawQuery)}"
                }

                r.rawAuthority != null -> {
                    "${b.scheme}://${r.rawAuthority}${withoutDots(r.rawPath)}${query(r.rawQuery)}"
                }

                r.rawPath.isEmpty() -> {
                    "${b.scheme}://${b.rawAuthority}${b.rawPath}${query(r.rawQuery ?: b.rawQuery)}"
                }

                r.rawPath.startsWith("/") -> {
                    "${b.scheme}://${b.rawAuthority}${withoutDots(r.rawPath)}${query(r.rawQuery)}"
                }

                else -> {
                    val merged = b.rawPath.ifEmpty { "/" }.substringBeforeLast('/') + "/" + r.rawPath
                    "${b.scheme}://${b.rawAuthority}${withoutDots(merged)}${query(r.rawQuery)}"
                }
            }
        }

        /** [path] without its `.` and `..` segments, as RFC 3986 removes them (5.2.4); a `..` at the root stays there. */
        private fun withoutDots(path: String): String {
            val segments = path.split('/')
            val out = ArrayList<String>()
            for ((i, segment) in segments.withIndex()) {
                when (segment) {
                    "." -> {}

                    ".." -> {
                        if (out.size > 1) out.removeAt(out.lastIndex)
                    }

                    else -> {
                        out += segment
                    }
                }
                // A path that ends in a dot segment ends in a slash.
                if (i == segments.lastIndex && (segment == "." || segment == "..")) out += ""
            }
            return out.joinToString("/")
        }
    }
}
