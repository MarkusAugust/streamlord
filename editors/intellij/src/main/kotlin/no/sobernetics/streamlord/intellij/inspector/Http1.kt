package no.sobernetics.streamlord.intellij.inspector

import no.sobernetics.streamlord.analysis.Requests
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket

/*
 * HTTP/1.1 on a socket of its own, as a browser speaks it to a server: the request line, Host, the
 * request's headers one byte a character, a body with its length, and then the response's head and
 * its body, framed by its length, by chunks or by the close.
 *
 * The inspector speaks it itself because Java's HTTP client cannot send what a browser sends: it
 * writes a header byte beyond ASCII as `?`, offers HTTP/2 on every http:// request, tries a GET a
 * second time when the server closes without answering, stops after five redirects and drops the
 * reason phrase.
 */

/** The head of a response: its status, the reason phrase as the server wrote it, and each header as it came. */
internal class Head(
    val status: Int,
    val reason: String,
    val headers: List<Pair<String, String>>,
) {
    fun values(name: String): List<String> = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    /** Every value of [name] joined as fetch's Headers.get joins them, or null when there is none. */
    fun value(name: String): String? = values(name).takeIf { it.isNotEmpty() }?.joinToString(", ")
}

/** A line of a head, without its line end, one character a byte. */
internal fun readLine(input: InputStream): String {
    val line = StringBuilder()
    while (true) {
        val b = input.read()
        if (b < 0) throw EOFException("The connection ended inside a line of the head")
        if (b == '\n'.code) return line.removeSuffix("\r").toString()
        if (line.length == HEAD_LINE_LIMIT) throw NotHttp(line.toString())
        line.append(b.toChar())
    }
}

/** As long as a line of a head may be, so something that is not HTTP does not land in memory whole. */
private const val HEAD_LINE_LIMIT = 64 * 1024

/** The head of the response that counts, after any interim one such as 100 Continue or 103 Early Hints. */
internal fun readHead(input: InputStream): Head {
    while (true) {
        val statusLine = readLine(input)
        val parts = statusLine.split(' ', limit = 3)
        val status = parts.getOrNull(1)?.takeIf { it.length == 3 && it.all(Char::isDigit) }?.toInt()
        if (!parts[0].startsWith("HTTP/") || status == null) throw NotHttp(statusLine)
        val headers = mutableListOf<Pair<String, String>>()
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            // A line that starts with white space goes on with the value above it (obs-fold).
            if (line[0] == ' ' || line[0] == '\t') {
                headers.lastOrNull()?.let { (name, value) -> headers[headers.lastIndex] = name to "$value ${line.trim()}" }
            } else {
                headers += line.substringBefore(':').trim() to line.substringAfter(':', "").trim()
            }
        }
        if (status !in 100..199 || status == 101) return Head(status, parts.getOrElse(2) { "" }, headers)
    }
}

/** A server's answer that does not start as HTTP does. */
internal class NotHttp(
    line: String,
) : IOException("The server answered with something that is not HTTP: ${line.take(80)}")

/**
 * The body after [head] in answer to [method], as its framing says: none for a HEAD, a 204 or a
 * 304, chunks when the last transfer coding is chunked, so many bytes as Content-Length says, or
 * everything until the server closes. A body that ends before its framing does is an EOFException.
 */
internal fun framedBody(
    head: Head,
    method: String,
    input: InputStream,
): InputStream {
    val chunked =
        head
            .value("transfer-encoding")
            ?.substringAfterLast(',')
            ?.trim()
            .equals("chunked", ignoreCase = true)
    return when {
        method == "HEAD" || head.status == 204 || head.status == 304 -> InputStream.nullInputStream()
        chunked -> Chunked(input)
        else -> contentLength(head)?.let { Sized(input, it) } ?: input
    }
}

/** The body's length, or null when the head gives none; lengths that differ, or one that is no number, are no HTTP. */
private fun contentLength(head: Head): Long? {
    val lengths =
        head
            .values("content-length")
            .flatMap { it.split(',') }
            .map { it.trim() }
            .distinct()
    if (lengths.isEmpty()) return null
    return lengths.singleOrNull()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
        ?: throw NotHttp("Content-Length: ${lengths.joinToString(", ")}")
}

/** A body of [left] bytes. */
private class Sized(
    private val input: InputStream,
    private var left: Long,
) : InputStream() {
    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (left == 0L) return -1
        if (len == 0) return 0
        val n = input.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) throw EOFException("The body ended $left bytes before its length")
        left -= n
        return n
    }

    override fun close() = input.close()
}

/** A chunked body: each chunk's data in turn, until the last chunk, whose trailers are read and dropped. */
private class Chunked(
    private val input: InputStream,
) : InputStream() {
    private var left = 0L
    private var started = false
    private var done = false

    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (done) return -1
        if (len == 0) return 0
        if (left == 0L) {
            // The line end after a chunk's data is read with the next chunk, so the data is handed on as it comes.
            if (started) readLine(input)
            started = true
            val size = readLine(input).substringBefore(';').trim()
            left = size.toLongOrNull(16)?.takeIf { it >= 0 } ?: throw IOException("A chunk's size is not a number: ${size.take(20)}")
            if (left == 0L) {
                while (readLine(input).isNotEmpty()) continue
                done = true
                return -1
            }
        }
        val n = input.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) throw EOFException("The body ended inside a chunk")
        left -= n
        return n
    }

    override fun close() = input.close()
}

/**
 * Whether [host], as the URL writes it without brackets, is the machine itself: localhost and the
 * names under it, or an address in 127.0.0.0/8 or ::1, however written. A browser sends none of
 * them through a proxy, and neither does the VS Code inspector.
 */
internal fun isLoopback(host: String): Boolean {
    val name = host.lowercase().removeSuffix(".")
    if (name == "localhost" || name.endsWith(".localhost")) return true
    // An address written out is read as one, without a lookup; any other name is the proxy's to resolve.
    val written = ':' in name || name.all { it.isDigit() || it == '.' }
    return written && runCatching { InetAddress.getByName(name).isLoopbackAddress }.getOrDefault(false)
}

/** The decoders the IntelliJ inspector has: the JDK's. It has none for br, and the platform ships none. */
internal val DECODES = listOf("gzip", "deflate")

/** The request line's target and the head before the request's own headers. */
internal fun requestHead(
    sent: Requests.StreamRequest.Sent,
    uri: java.net.URI,
    hostHeader: String,
    absolute: Boolean,
    bodyLength: Int?,
): ByteArray {
    val path = uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
    // A proxy that carries plain HTTP is asked for the whole URL.
    val target = if (absolute) "${uri.scheme.lowercase()}://$hostHeader$path" else path
    val head = StringBuilder("${sent.method} $target HTTP/1.1\r\nHost: $hostHeader\r\n")
    for ((name, value) in sent.headers) {
        head
            .append(name)
            .append(": ")
            .append(value)
            .append("\r\n")
    }
    bodyLength?.let { head.append("Content-Length: ").append(it).append("\r\n") }
    // The analysis let through only values of ISO-8859-1, which goes out one byte a character.
    return head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1)
}

internal fun Socket.closeQuietly() {
    runCatching { close() }
}
