package no.sobernetics.streamlord.spring

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.port.driving.patchSignals
import no.sobernetics.streamlord.wire.LOOPBACK
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.zip.Inflater
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The trailing comment from `datastarStream` on a real Tomcat: a piece of its own, a moment after
 * the event, also while the block holds its servlet thread, and through gzip.
 */
class MvcTrailingCommentTest {
    @RestController
    class Streams {
        private val streamlord = Streamlord(heartbeat = null)
        private val gzipping = Streamlord(heartbeat = null, compress = true)

        // A block that blocks its thread, as servlet code may: the comment must not wait for it.
        @GetMapping("/blocking")
        fun blocking(response: HttpServletResponse): StreamingResponseBody =
            response.datastarStream(streamlord) {
                patchSignals("n" to 1)
                Thread.sleep(1_500)
            }

        @GetMapping("/gzipped")
        fun gzipped(
            request: HttpServletRequest,
            response: HttpServletResponse,
        ): StreamingResponseBody =
            response.datastarStream(gzipping, request) {
                patchSignals("n" to 1)
                Thread.sleep(1_500)
            }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    class Mvc {
        @Bean
        fun streams() = Streams()
    }

    private lateinit var tomcat: RealTomcat

    @BeforeTest
    fun start() {
        tomcat = RealTomcat(Mvc::class.java)
    }

    @AfterTest
    fun stop() {
        tomcat.close()
    }

    /** One read of the socket, and when it came, from the connect. */
    private class Read(
        val at: Duration,
        val bytes: ByteArray,
    ) {
        val text: String get() = String(bytes, Charsets.ISO_8859_1)
    }

    /** Every read until the stream ends, with its time. */
    private fun reads(
        path: String,
        gzip: Boolean = false,
    ): List<Read> {
        val connected = TimeSource.Monotonic.markNow()
        val reads = mutableListOf<Read>()
        Socket(LOOPBACK, tomcat.port).use { socket ->
            val accept = if (gzip) "Accept-Encoding: gzip\r\n" else ""
            socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\nConnection: close\r\n$accept\r\n".toByteArray())
            socket.soTimeout = 50
            val buffer = ByteArray(8192)
            while (connected.elapsedNow() < 10.seconds) {
                val count =
                    try {
                        socket.getInputStream().read(buffer)
                    } catch (_: SocketTimeoutException) {
                        0
                    }
                if (count < 0) break
                if (count > 0) reads += Read(connected.elapsedNow(), buffer.copyOf(count))
            }
        }
        return reads
    }

    private fun report(reads: List<Read>): String =
        reads.joinToString("\n") { "${it.at}: ${it.text.replace("\r\n", "\\r\\n").replace("\n", "\\n")}" }

    @Test
    fun `the comment leaves on its own while the block holds its thread`() {
        val reads = reads("/blocking")
        val event = reads.first { "datastar-patch-signals" in it.text }
        val comments = reads.filter { ": flush" in it.text }

        assertFalse(": flush" in event.text, "the comment came with the event\n${report(reads)}")
        assertEquals(2, comments.size, "at 150 and 600 ms, before the block let go at 1.5 s\n${report(reads)}")
        assertTrue(comments.first().at - event.at >= 120.milliseconds, "the comment came too soon\n${report(reads)}")
        assertTrue(comments.last().at - event.at < 1_400.milliseconds, "the comment waited for the block\n${report(reads)}")
    }

    @Test
    fun `a gzipped stream lets the event out whole, and the comment after it`() {
        val reads = reads("/gzipped", gzip = true)
        val inflatedAt = reads.indices.map { i -> inflated(dechunked(reads.take(i + 1))) }
        val eventAt = inflatedAt.indexOfFirst { "datastar-patch-signals" in it }
        val commentAt = inflatedAt.indexOfFirst { ": flush" in it }

        assertTrue(eventAt >= 0 && ": flush" !in inflatedAt[eventAt], "the event did not inflate on its own\n$inflatedAt")
        assertTrue(commentAt > eventAt, "no comment after the event\n$inflatedAt")
        assertTrue(reads[commentAt].at - reads[eventAt].at >= 120.milliseconds, "the comment came too soon\n${report(reads)}")
    }

    /** The body of a chunked answer, as far as its chunks have arrived whole. */
    private fun dechunked(reads: List<Read>): ByteArray {
        val text = reads.joinToString("") { it.text }
        var at = text.indexOf("\r\n\r\n").takeIf { it >= 0 }?.plus(4) ?: return ByteArray(0)
        val body = StringBuilder()
        while (true) {
            val line = text.indexOf("\r\n", at).takeIf { it >= 0 } ?: break
            val size = text.substring(at, line).trim().toInt(16)
            if (size == 0 || line + 2 + size > text.length) break
            body.append(text, line + 2, line + 2 + size)
            at = line + 2 + size + 2
        }
        return body.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /** What a gzip member so far inflates to, past its ten bytes of header. */
    private fun inflated(member: ByteArray): String {
        if (member.size <= 10) return ""
        val inflater = Inflater(true)
        inflater.setInput(member, 10, member.size - 10)
        val out = StringBuilder()
        val buffer = ByteArray(4096)
        while (true) {
            val count = inflater.inflate(buffer)
            if (count == 0) break
            out.append(String(buffer, 0, count, Charsets.UTF_8))
        }
        inflater.end()
        return out.toString()
    }
}
