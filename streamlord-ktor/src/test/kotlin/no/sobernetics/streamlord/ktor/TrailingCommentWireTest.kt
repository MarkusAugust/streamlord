package no.sobernetics.streamlord.ktor

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.ApplicationEngineFactory
import io.ktor.server.netty.Netty
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.awaitCancellation
import no.sobernetics.streamlord.core.port.driving.patchSignals
import no.sobernetics.streamlord.wire.LOOPBACK
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.zip.Inflater
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The trailing comment on the wire, on real engines over real sockets: it must leave as a piece of
 * its own, a moment after the event, since a piece that travels with the event releases nothing
 * Safari holds.
 */
class TrailingCommentWireTest {
    /** One read of the socket, and when it came, from the connect. */
    private class Read(
        val at: Duration,
        val bytes: ByteArray,
    ) {
        val text: String get() = String(bytes, Charsets.ISO_8859_1)
    }

    /** Every read in [window], with its time. */
    private fun reads(
        port: Int,
        window: Duration,
        gzip: Boolean = false,
    ): List<Read> {
        val connected = TimeSource.Monotonic.markNow()
        val reads = mutableListOf<Read>()
        Socket(LOOPBACK, port).use { socket ->
            val accept = if (gzip) "Accept-Encoding: gzip\r\n" else ""
            socket.getOutputStream().write("GET /feed HTTP/1.1\r\nHost: x\r\n$accept\r\n".toByteArray())
            socket.soTimeout = 50
            val buffer = ByteArray(8192)
            while (connected.elapsedNow() < window) {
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

    private fun feed(plugin: StreamlordPluginConfig.() -> Unit = {}): Application.() -> Unit =
        {
            install(StreamlordPlugin) {
                heartbeat = null
                plugin()
            }
            routing {
                get("/feed") {
                    call.respondDatastar {
                        patchSignals("n" to 1)
                        awaitCancellation()
                    }
                }
            }
        }

    private fun report(reads: List<Read>): String =
        reads.joinToString("\n") { "${it.at}: ${it.text.replace("\r\n", "\\r\\n").replace("\n", "\\n")}" }

    private fun <E : ApplicationEngine, C : ApplicationEngine.Configuration> assertOwnPiece(engine: ApplicationEngineFactory<E, C>) {
        val reads = serving(engine, feed()) { reads(it, 1.seconds) }
        val event = reads.first { "datastar-patch-signals" in it.text }
        val comments = reads.filter { ": flush" in it.text }

        assertFalse(": flush" in event.text, "the comment came with the event\n${report(reads)}")
        assertTrue(comments.first().at - event.at >= 120.milliseconds, "the comment came too soon after the event\n${report(reads)}")
        assertEquals(2, comments.size, "at 150 and 600 ms, each a read of its own\n${report(reads)}")
    }

    @Test
    fun `on CIO the comment leaves on its own, a moment after the event`() = assertOwnPiece(CIO)

    @Test
    fun `on Netty the comment leaves on its own, a moment after the event`() = assertOwnPiece(Netty)

    // Through the compressor too: the event inflates whole before the comment comes, and the
    // comment is a sync-flushed block of its own after it.
    @Test
    fun `a gzipped stream lets the event out whole, and the comment after it`() {
        val reads = serving(CIO, feed { compress = true }) { reads(it, 1.seconds, gzip = true) }
        val inflatedAt = reads.indices.map { i -> inflated(dechunked(reads.take(i + 1))) }
        val eventAt = inflatedAt.indexOfFirst { "datastar-patch-signals" in it }
        val commentAt = inflatedAt.indexOfFirst { ": flush" in it }

        assertTrue(eventAt >= 0 && ": flush" !in inflatedAt[eventAt], "the event did not inflate on its own\n$inflatedAt")
        assertTrue(commentAt > eventAt, "no comment after the event\n$inflatedAt")
        assertTrue(reads[commentAt].at - reads[eventAt].at >= 120.milliseconds, "the comment came too soon\n${report(reads)}")
    }

    @Test
    fun `the plugin turns the comment off with null`() {
        val reads = serving(CIO, feed { trailingComment = null }) { reads(it, 1.seconds) }

        assertTrue(reads.any { "datastar-patch-signals" in it.text }, report(reads))
        assertTrue(reads.none { ": flush" in it.text }, report(reads))
    }

    @Test
    fun `the plugin takes a wait of its own`() {
        val reads = serving(CIO, feed { trailingComment = 400.milliseconds }) { reads(it, 1.seconds) }
        val event = reads.first { "datastar-patch-signals" in it.text }
        val comments = reads.filter { ": flush" in it.text }

        assertEquals(1, comments.size, report(reads))
        assertTrue(comments.single().at - event.at >= 350.milliseconds, report(reads))
    }

    /** The body of a chunked answer, as far as its chunks have arrived whole. */
    private fun dechunked(reads: List<Read>): ByteArray {
        val text = reads.joinToString("") { it.text }
        var at = text.indexOf("\r\n\r\n").takeIf { it >= 0 }?.plus(4) ?: return ByteArray(0)
        val body = StringBuilder()
        while (true) {
            val line = text.indexOf("\r\n", at).takeIf { it >= 0 } ?: break
            val size = text.substring(at, line).toInt(16)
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
