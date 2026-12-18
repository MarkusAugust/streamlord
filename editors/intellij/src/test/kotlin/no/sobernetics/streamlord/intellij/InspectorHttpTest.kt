package no.sobernetics.streamlord.intellij

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.net.ProxyConfiguration
import com.intellij.util.net.ProxySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import no.sobernetics.streamlord.analysis.DatastarFrame
import no.sobernetics.streamlord.intellij.inspector.StreamClient
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * What the inspector's HTTP client sends and how it reads the answer, held to what a browser's fetch does: the
 * bytes of a header, redirects, a compressed body, the status line, a proxy, and one attempt per request.
 */
class InspectorHttpTest : BasePlatformTestCase() {
    private val background = CoroutineScope(SupervisorJob())

    override fun tearDown() {
        try {
            background.cancel()
        } finally {
            super.tearDown()
        }
    }

    /** A request as a server heard it: its head as the bytes came, one character a byte, and its body. */
    private class Heard(
        val head: String,
        val body: ByteArray,
    ) {
        val requestLine: String get() = head.substringBefore("\r\n")

        /** The path asked for, without the query that a GET's signals go in. */
        val path: String get() = requestLine.split(' ')[1].substringBefore('?')

        fun header(name: String): List<String> =
            head
                .split("\r\n")
                .drop(1)
                .filter { it.substringBefore(':').trim().equals(name, ignoreCase = true) }
                .map { it.substringAfter(':').trim() }
    }

    /** The head of a request or response, up to and with its empty line, one character a byte; null when the connection ends first. */
    private fun readHead(input: InputStream): String? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0) return null
            head.append(b.toChar())
        }
        return head.toString()
    }

    /** A port on [address] that hears one request a connection, keeps it in [heard], and answers it with the bytes [answer] makes. */
    private fun FailingServers.answering(
        heard: MutableList<Heard> = CopyOnWriteArrayList(),
        address: InetAddress = loopback,
        answer: (Heard) -> ByteArray,
    ): Int =
        serve(address) { socket ->
            val input = socket.getInputStream().buffered()
            val head = readHead(input) ?: return@serve
            val length = Heard(head, ByteArray(0)).header("content-length").firstOrNull()?.toInt() ?: 0
            val request = Heard(head, input.readNBytes(length)).also { heard += it }
            socket.getOutputStream().apply {
                write(answer(request))
                flush()
            }
        }

    private fun response(
        status: String,
        headers: List<String> = emptyList(),
        body: ByteArray = ByteArray(0),
    ): ByteArray =
        // The server closes each connection after one answer, and says so.
        ("HTTP/1.1 $status\r\n" + (headers + "Content-Length: ${body.size}" + "Connection: close").joinToString("") { "$it\r\n" } + "\r\n")
            .toByteArray(Charsets.ISO_8859_1) + body

    private fun redirect(
        status: Int,
        location: String,
    ) = response("$status Moved", listOf("Location: $location"))

    /** What the inspector shows for a request: the status line, a body that is no stream, the frames and the errors. */
    private data class Seen(
        val http: String?,
        val body: String?,
        val frames: List<String>,
        val errors: List<String>,
    )

    private fun seen(
        url: String,
        method: String = "GET",
        signals: String = "{}",
        headers: Map<String, String> = emptyMap(),
        client: StreamClient = StreamClient(background),
    ): Seen {
        var shown: String? = null
        var body: String? = null
        val frames = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        val closed = CountDownLatch(1)
        client.open(
            url,
            method,
            signals,
            headers,
            object : StreamClient.Handlers {
                override fun onStatus(
                    status: StreamClient.Status,
                    http: String?,
                    contentType: String?,
                ) {
                    if (status == StreamClient.Status.OPEN) shown = http
                    if (status == StreamClient.Status.CLOSED) closed.countDown()
                }

                override fun onNonSse(response: StreamClient.NonSseResponse) {
                    body = response.body
                }

                override fun onFrame(frame: DatastarFrame) {
                    frames += frame.args["signals"] ?: frame.event
                }

                // A request refused before it is sent ends with its error alone.
                override fun onError(message: String) {
                    errors += message
                    closed.countDown()
                }
            },
        )
        assertTrue("$url did not close", closed.await(30, TimeUnit.SECONDS))
        return Seen(shown, body, frames, errors)
    }

    private val json = "{\"compressed\":true,\"text\":\"${"hello ".repeat(50)}\"}"
    private val oneEvent = "event: datastar-patch-signals\ndata: signals {\"n\":1}\n\n"

    /**
     * A header value goes out in the bytes a browser sends, ISO-8859-1, and one a browser refuses is
     * refused before anything is sent, in the words both editors share.
     */
    fun `test a header goes out as the browser sends it, or is refused as the browser refuses it`() {
        FailingServers().use { servers ->
            val heard = CopyOnWriteArrayList<Heard>()
            val port = servers.answering(heard) { response("204 No Content") }
            val url = "http://127.0.0.1:$port/x"
            assertEquals(emptyList<String>(), seen(url, headers = mapOf("X-Name" to "Grüße")).errors)
            assertEquals(listOf("Grüße"), heard.single().header("X-Name"))
            assertEquals(
                listOf(
                    "The header X-Name holds ☃, which a header cannot carry: " +
                        "a header value is ISO-8859-1 (Latin-1) only, as the browser requires.",
                ),
                seen(url, headers = mapOf("X-Name" to "snow ☃")).errors,
            )
            assertEquals(
                listOf("X Bad is not a header name: a name holds only letters, digits and !#$%&'*+-.^_`|~."),
                seen(url, headers = mapOf("X Bad" to "v")).errors,
            )
            assertEquals(1, heard.size)
        }
    }

    /** A request goes out as a browser sends it over HTTP/1.1: no offer to switch to HTTP/2, and no body length without a body. */
    fun `test a request carries no upgrade offer, and a GET no body length`() {
        FailingServers().use { servers ->
            val heard = CopyOnWriteArrayList<Heard>()
            val port = servers.answering(heard) { response("204 No Content") }
            seen("http://127.0.0.1:$port/x")
            seen("http://127.0.0.1:$port/x", method = "POST")
            val (get, post) = heard
            assertEquals(
                listOf("GET", null, null, null, null),
                listOf(
                    get.requestLine.substringBefore(' '),
                    get.header("Upgrade").firstOrNull(),
                    get.header("HTTP2-Settings").firstOrNull(),
                    get.header("Connection").firstOrNull(),
                    get.header("Content-Length").firstOrNull(),
                ),
            )
            assertEquals(listOf("2"), post.header("Content-Length"))
            assertEquals("{}", String(post.body))
        }
    }

    /** A server that takes the connection and closes it without answering gets the request once, as from a browser. */
    fun `test a request the server does not answer is sent once`() {
        FailingServers().use { servers ->
            val heard = CopyOnWriteArrayList<Heard>()
            val port =
                servers.serve { socket ->
                    readHead(socket.getInputStream())?.let { heard += Heard(it, ByteArray(0)) }
                }
            assertEquals(
                listOf("The server at 127.0.0.1:$port closed the connection without answering."),
                seen("http://127.0.0.1:$port/x").errors,
            )
            assertEquals(1, heard.size)
        }
    }

    /** The status line shows the server's own reason phrase, or none when it sends none, as the browser's statusText does. */
    fun `test the status shows the server's own reason phrase`() {
        FailingServers().use { servers ->
            val port =
                servers.answering { heard ->
                    val status = heard.path.removePrefix("/s/").replace("%20", " ")
                    response(status, listOf("Content-Type: application/json"), "{}".toByteArray())
                }
            assertEquals(
                listOf("418 I'm a Teapot", "299 Fine Thanks", "202", "200 OK"),
                listOf("418%20I'm%20a%20Teapot", "299%20Fine%20Thanks", "202%20", "200%20OK").map {
                    seen("http://127.0.0.1:$port/s/$it").http
                },
            )
        }
    }

    private fun gzip(
        text: String,
        flushEach: List<String>? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out, true).use { z -> (flushEach ?: listOf(text)).forEach { z.write(it.toByteArray()) } }
        return out.toByteArray()
    }

    /**
     * A body the server compressed is shown as the browser shows it, decoded, and a compressed stream
     * gives its events. An encoding the inspector cannot decode is said, not shown as bytes.
     */
    fun `test a compressed body is shown decoded, and a compressed stream gives its events`() {
        FailingServers().use { servers ->
            val events = listOf(oneEvent, oneEvent.replace("1", "2"), oneEvent.replace("1", "3"))
            val port =
                servers.answering { heard ->
                    val path = heard.path
                    val deflated = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(json.toByteArray()) } }
                    when (path) {
                        "/gzip" -> {
                            response("200 OK", listOf("Content-Type: application/json", "Content-Encoding: gzip"), gzip(json))
                        }

                        "/x-gzip" -> {
                            response("200 OK", listOf("Content-Type: application/json", "Content-Encoding: x-gzip"), gzip(json))
                        }

                        "/deflate" -> {
                            response(
                                "200 OK",
                                listOf("Content-Type: application/json", "Content-Encoding: deflate"),
                                deflated.toByteArray(),
                            )
                        }

                        "/sse" -> {
                            response("200 OK", listOf("Content-Type: text/event-stream", "Content-Encoding: gzip"), gzip("", events))
                        }

                        "/empty" -> {
                            response("200 OK", listOf("Content-Type: application/json", "Content-Encoding: gzip"))
                        }

                        else -> {
                            response("200 OK", listOf("Content-Type: application/json", "Content-Encoding: br"), byteArrayOf(1, 2, 3))
                        }
                    }
                }
            val base = "http://127.0.0.1:$port"
            for (coding in listOf("gzip", "x-gzip", "deflate")) {
                assertEquals(coding, Seen("200 OK", json, emptyList(), emptyList()), seen("$base/$coding"))
            }
            // An empty body has no coding to undo, whatever its Content-Encoding says.
            assertEquals(Seen("200 OK", "", emptyList(), emptyList()), seen("$base/empty"))
            assertEquals(Seen("200 OK", null, listOf("{\"n\":1}", "{\"n\":2}", "{\"n\":3}"), emptyList()), seen("$base/sse"))
            assertEquals(
                listOf("The response is encoded as br, which this inspector cannot decode. It decodes gzip and deflate."),
                seen("$base/br").errors,
            )
        }
    }

    /** A response's length that cannot be read is no HTTP, as Node's parser and the browser's have it, not a body read to the close. */
    fun `test a Content-Length that cannot be read says the answer is not HTTP`() {
        FailingServers().use { servers ->
            val port =
                servers.serve { socket ->
                    val head = readHead(socket.getInputStream()) ?: return@serve
                    val length = if ("/negative" in head) "-5" else "2\r\nContent-Length: 3"
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: $length\r\n\r\n{}".toByteArray())
                        flush()
                    }
                }
            for (path in listOf("negative", "two")) {
                assertEquals(
                    listOf("The server at 127.0.0.1:$port answered with something that is not HTTP."),
                    seen("http://127.0.0.1:$port/$path").errors,
                )
            }
        }
    }

    /**
     * A server that redirects as the path says: `/chain/n` n times, `/loop` for ever, `/to/<status>/<location>`
     * and `/back/<location>/...` to it; `/echo/...`, and anything asked for with `?z=2`, answers with its target.
     */
    private fun FailingServers.redirecting(heard: MutableList<Heard> = CopyOnWriteArrayList()): Int =
        answering(heard) { request ->
            val target = request.path
            when {
                target.startsWith("/chain/") -> {
                    val n = target.removePrefix("/chain/").toInt()
                    if (n ==
                        0
                    ) {
                        response("200 OK", listOf("Content-Type: application/json"), "{\"end\":true}".toByteArray())
                    } else {
                        redirect(302, "/chain/${n - 1}")
                    }
                }

                target == "/loop" -> {
                    redirect(302, "/loop")
                }

                target.startsWith("/echo/") || "?z=2" in request.requestLine -> {
                    response("200 OK", listOf("Content-Type: application/json"), request.requestLine.split(' ')[1].toByteArray())
                }

                target.startsWith("/back/") -> {
                    val location = target.removePrefix("/back/").substringBefore('/')
                    redirect(302, java.net.URLDecoder.decode(location, Charsets.UTF_8))
                }

                target.startsWith("/to/") -> {
                    val (status, location) = target.removePrefix("/to/").split('/', limit = 2)
                    redirect(status.toInt(), java.net.URLDecoder.decode(location, Charsets.UTF_8))
                }

                else -> {
                    response("200 OK", listOf("Content-Type: application/json"), "{}".toByteArray())
                }
            }
        }

    /**
     * Redirects are followed as fetch follows them: up to 20, then the request fails, as it fails for a
     * Location that is no http or https URL; a 303, and a 301 or 302 after a POST, go on as a GET
     * without the body and the headers that describe it.
     */
    fun `test redirects are followed as fetch follows them`() {
        FailingServers().use { servers ->
            val heard = CopyOnWriteArrayList<Heard>()
            val port = servers.redirecting(heard)
            val base = "http://127.0.0.1:$port"
            val where = "127.0.0.1:$port"
            val tooMany = "The request was redirected 20 times, and the server at $where redirects it again. A browser follows no more."
            assertEquals(Seen("200 OK", "{\"end\":true}", emptyList(), emptyList()), seen("$base/chain/20"))
            assertEquals(listOf(tooMany), seen("$base/chain/21").errors)
            assertEquals(listOf(tooMany), seen("$base/loop").errors)
            for (location in listOf("http://[::1", "ftp://127.0.0.1/x", "http://127.0.0.1:99999/x")) {
                val encoded = java.net.URLEncoder.encode(location, Charsets.UTF_8)
                assertEquals(
                    location,
                    listOf("The server at $where redirects to $location, which is not a valid http:// or https:// URL."),
                    seen("$base/to/302/$encoded").errors,
                )
            }

            // A relative Location is read as a browser reads it (the WHATWG URL parser, as Node's URL gives it).
            assertEquals(
                listOf("/back/%3Fz%3D2/a/b?z=2", "/echo/x", "/back/.%2Fy%2F..%2Fz%3Fz%3D2/a/z?z=2"),
                listOf(
                    "%3Fz%3D2",
                    "..%2F..%2F..%2F..%2F..%2F..%2Fecho%2Fx",
                    ".%2Fy%2F..%2Fz%3Fz%3D2",
                ).map { seen("$base/back/$it/a/b").body },
            )

            fun hops(
                method: String,
                status: Int,
            ): List<String> {
                heard.clear()
                seen(
                    "$base/to/$status/%2Fend",
                    method = method,
                    signals = "{\"a\":1}",
                    headers = mapOf("Content-Type" to "application/json"),
                )
                return heard.map { "${it.requestLine.substringBefore(" HTTP/")} ${it.header("Content-Type")} ${String(it.body)}" }
            }
            assertEquals(
                listOf(
                    listOf("POST /to/302/%2Fend [application/json] {\"a\":1}", "GET /end [] "),
                    listOf("POST /to/301/%2Fend [application/json] {\"a\":1}", "GET /end [] "),
                    listOf("PUT /to/303/%2Fend [application/json] {\"a\":1}", "GET /end [] "),
                    listOf("PUT /to/302/%2Fend [application/json] {\"a\":1}", "PUT /end [application/json] {\"a\":1}"),
                    listOf("POST /to/307/%2Fend [application/json] {\"a\":1}", "POST /end [application/json] {\"a\":1}"),
                ),
                listOf("POST" to 302, "POST" to 301, "PUT" to 303, "PUT" to 302, "POST" to 307).map { (m, s) -> hops(m, s) },
            )
        }
    }

    /** A self-signed certificate for 127.0.0.1, with a context that serves it and one that trusts it. */
    private fun selfSigned(): Pair<SSLContext, SSLContext> {
        val dir =
            java.nio.file.Files
                .createTempDirectory("streamlord-tls")
        try {
            val store = dir.resolve("self-signed.p12").toString()
            val keytool =
                java.nio.file.Path
                    .of(System.getProperty("java.home"), "bin", "keytool")
                    .toString()
            val made =
                ProcessBuilder(
                    listOf(keytool, "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-dname", "CN=127.0.0.1", "-validity", "2") +
                        listOf("-ext", "san=ip:127.0.0.1", "-storetype", "PKCS12", "-keystore", store, "-storepass", "changeit"),
                ).redirectErrorStream(true).start()
            assertEquals(made.inputStream.bufferedReader().readText(), 0, made.waitFor())
            val password = "changeit".toCharArray()
            val keys =
                java.security.KeyStore
                    .getInstance("PKCS12")
                    .apply {
                        java.io
                            .File(store)
                            .inputStream()
                            .use { load(it, password) }
                    }
            val serving =
                SSLContext.getInstance("TLS").apply {
                    init(
                        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }.keyManagers,
                        null,
                        null,
                    )
                }
            val trusting =
                SSLContext.getInstance("TLS").apply {
                    init(
                        null,
                        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }.trustManagers,
                        null,
                    )
                }
            return serving to trusting
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    /** A redirect from https to http is followed, as fetch follows it; only a page decides what may load over http. */
    fun `test a redirect from https to http is followed`() {
        FailingServers().use { servers ->
            val plain = servers.redirecting()
            val (serving, trusting) = selfSigned()
            val tls = serving.serverSocketFactory.createServerSocket(0, 50, servers.loopback).also { servers.hold(it) }
            Thread {
                runCatching {
                    tls.accept().use { socket ->
                        readHead(socket.getInputStream())
                        socket.getOutputStream().apply {
                            write(redirect(302, "http://127.0.0.1:$plain/end"))
                            flush()
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val client = StreamClient(background, tls = trusting)
            assertEquals(Seen("200 OK", "{}", emptyList(), emptyList()), seen("https://127.0.0.1:${tls.localPort}/x", client = client))
        }
    }

    /** Set the IDE's proxy to [port] on 127.0.0.1 for [run], and back after. */
    private fun withProxy(
        port: Int,
        run: () -> Unit,
    ) {
        val settings = ProxySettings.getInstance()
        val before = settings.getProxyConfiguration()
        settings.setProxyConfiguration(ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.HTTP, "127.0.0.1", port, ""))
        try {
            run()
        } finally {
            settings.setProxyConfiguration(before)
        }
    }

    /**
     * A request to the machine itself never goes through a proxy, as a browser and the VS Code
     * inspector send it: a proxy elsewhere would get the request, its Authorization header and body
     * included, and could not reach the user's own server. Any other host goes through the proxy.
     */
    fun `test a request to a loopback address goes direct, whatever the IDE's proxy`() {
        FailingServers().use { servers ->
            val proxied = CopyOnWriteArrayList<Heard>()
            val proxy = servers.answering(proxied) { response("502 Bad Gateway") }
            val v6 =
                try {
                    InetAddress.getByName("::1").also { Socket().use { s -> s.bind(java.net.InetSocketAddress(it, 0)) } }
                } catch (_: java.io.IOException) {
                    null
                }
            val heard = CopyOnWriteArrayList<Heard>()
            val v4Port = servers.answering(heard) { response("200 OK", listOf("Content-Type: application/json"), "{}".toByteArray()) }
            val v6Port =
                v6?.let {
                    servers.answering(
                        heard,
                        it,
                    ) { response("200 OK", listOf("Content-Type: application/json"), "{}".toByteArray()) }
                }
            withProxy(proxy) {
                val urls =
                    listOf("http://127.0.0.1:$v4Port/x", "http://localhost:$v4Port/x") +
                        (
                            v6Port?.let {
                                listOf("http://[::1]:$it/x", "http://[0:0:0:0:0:0:0:1]:$it/x", "http://localhost:$it/x")
                            } ?: emptyList()
                        )
                for (url in urls) {
                    assertEquals(
                        url,
                        Seen("200 OK", "{}", emptyList(), emptyList()),
                        seen(
                            url,
                            method = "POST",
                            headers =
                                mapOf("Authorization" to "Bearer local"),
                        ),
                    )
                }
                assertEquals(urls.size, heard.size)
                assertEquals(emptyList<String>(), proxied.map { it.requestLine })
                assertEquals("502 Bad Gateway", seen("http://remote.invalid:8080/x").http)
                // A proxy that will not open a tunnel for https gives no answer from the server, as a browser has it.
                assertEquals(
                    listOf("The proxy at 127.0.0.1:$proxy did not open a tunnel to remote.invalid:8443: it answered 502 Bad Gateway."),
                    seen("https://remote.invalid:8443/x").errors,
                )
                assertEquals(
                    listOf("GET http://remote.invalid:8080/x?datastar=%7B%7D HTTP/1.1", "CONNECT remote.invalid:8443 HTTP/1.1"),
                    proxied.map { it.requestLine },
                )
            }
        }
    }

    /** A proxy that cannot be reached is named, not the server the request was for, which was never tried. */
    fun `test a proxy that cannot be reached is named as the proxy`() {
        val dead = java.net.ServerSocket(0).use { it.localPort }
        withProxy(dead) {
            assertEquals(
                listOf("The proxy at 127.0.0.1:$dead, which the editor's proxy settings name, cannot be reached."),
                seen("http://remote.invalid:8080/x").errors,
            )
        }
    }
}
