package no.sobernetics.streamlord.test

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.PatchSignals
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Against a real server on a real socket, which is what the class is for. */
class LiveDatastarStreamTest {
    private lateinit var server: HttpServer

    /** What the open stream writes next; an empty string ends it. */
    private val outbox = LinkedBlockingQueue<String>()
    private val readerLeft = CountDownLatch(1)

    @Volatile private var accepted: String? = null

    @Volatile private var acceptedQuery: String? = null

    @BeforeTest
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/feed") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.responseHeaders.add("X-Accel-Buffering", "no")
            exchange.sendResponseHeaders(200, 0)
            val body: OutputStream = exchange.responseBody
            try {
                while (true) {
                    val frame = outbox.poll(5, TimeUnit.SECONDS) ?: break
                    if (frame.isEmpty()) break
                    body.write(frame.toByteArray())
                    body.flush()
                }
            } catch (_: java.io.IOException) {
                readerLeft.countDown()
            } finally {
                exchange.close()
            }
        }
        server.createContext("/accept") { exchange ->
            accepted = exchange.requestHeaders.getFirst("Accept")
            acceptedQuery = exchange.requestURI.rawQuery
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.close()
        }
        server.createContext("/silent") { exchange ->
            Thread.sleep(2000)
            exchange.close()
        }
        server.createContext("/gzipped") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.responseHeaders.add("Content-Encoding", "gzip")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.createContext("/rejected") { exchange ->
            val body = "signals over the limit".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.responseHeaders.add("X-Rejected", "too large")
            exchange.responseHeaders.add("Set-Cookie", "session=secret")
            exchange.sendResponseHeaders(413, body.size.toLong())
            exchange.responseBody.write(body)
            exchange.close()
        }
        // A page that starts and never ends, as a misrouted request to a stream of HTML might.
        server.createContext("/endless") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, 0)
            try {
                exchange.responseBody.write("<p>still going".toByteArray())
                exchange.responseBody.flush()
                outbox.poll(5, TimeUnit.SECONDS)
            } catch (_: java.io.IOException) {
            } finally {
                exchange.close()
            }
        }
        // Promises a body and closes the connection before a byte of it. Not at once: a close that
        // arrives with the headers fails the open itself, on Linux, before the body is read.
        server.createContext("/broken") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(500, 100)
            exchange.responseBody.flush()
            Thread.sleep(300)
            exchange.close()
        }
        server.createContext("/page") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterTest
    fun stop() {
        outbox.put("")
        server.stop(0)
    }

    private fun feed() = LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/feed"))

    private fun signals(json: String) = "event: datastar-patch-signals\ndata: signals $json\n\n"

    @Test
    fun `a signal changed after the stream opened is seen on the same stream`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"count":0}"""))
                stream.awaitSignal("count", 0)

                outbox.put(signals("""{"count":1}"""))
                stream.awaitSignal("count", 1)
            }
        }

    @Test
    fun `an element patch is awaited past the ones that do not match`() =
        runTest {
            feed().use { stream ->
                outbox.put("event: datastar-patch-elements\ndata: elements <div id=\"a\">1</div>\n\n")
                outbox.put(": keep-alive\n\n")
                outbox.put("event: datastar-patch-elements\ndata: selector #feed\ndata: mode append\ndata: elements <li>2</li>\n\n")

                val patch = stream.awaitPatchElements(selector = "#feed", mode = ElementPatchMode.APPEND)

                assertEquals("<li>2</li>", patch.elements)
                assertEquals(listOf("keep-alive"), stream.received.messages.flatMap { it.comments })
            }
        }

    @Test
    fun `an element patch is awaited by its view transition and event id`() =
        runTest {
            feed().use { stream ->
                outbox.put("event: datastar-patch-elements\ndata: elements <div id=\"a\">1</div>\n\n")
                outbox.put("event: datastar-patch-elements\nid: 9\ndata: selector #a\ndata: mode remove\ndata: useViewTransition true\n\n")

                val patch = stream.awaitPatchElements(useViewTransition = true, eventId = "9")

                assertEquals(ElementPatchMode.REMOVE, patch.mode)
            }
        }

    @Test
    fun `an await does not count an event an earlier await moved past`() =
        runTest {
            feed().use { stream ->
                outbox.put("event: datastar-patch-elements\ndata: elements <div id=\"a\">1</div>\n\n")
                stream.awaitPatchElements(containing = "1")

                val failure =
                    assertFailsWith<AssertionError> { stream.awaitPatchElements(containing = "1", timeout = 300.milliseconds) }

                assertTrue("Waited 300ms" in failure.message!!, failure.message)
            }
        }

    @Test
    fun `a wait that comes up empty prints what the stream carried`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"count":0}"""))

                val failure = assertFailsWith<AssertionError> { stream.awaitSignal("count", 1, timeout = 300.milliseconds) }

                assertTrue("Signal 'count' is 0, expected 1" in failure.message!!, failure.message)
                assertTrue("data: signals {\"count\":0}" in failure.message!!, failure.message)
            }
        }

    @Test
    fun `a stream that ends first fails at once, and next says so with null`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"count":0}"""))
                outbox.put("")

                assertEquals(PatchSignals("""{"count":0}"""), stream.next())
                assertNull(stream.next())
                val failure = assertFailsWith<AssertionError> { stream.awaitSignal("count", 1) }
                assertTrue("The stream ended first" in failure.message!!, failure.message)
            }
        }

    @Test
    fun `closing lets the server see the reader leave`() =
        runTest {
            val stream = feed()
            outbox.put(signals("""{"count":0}"""))
            stream.awaitSignal("count", 0)

            stream.close()
            // A write fails only once the socket has noticed, so keep writing until it does.
            var noticed = false
            repeat(100) {
                if (noticed) return@repeat
                outbox.put(": keep-alive\n\n")
                noticed = readerLeft.await(50, TimeUnit.MILLISECONDS)
            }

            assertTrue(noticed, "the server never saw the reader go")
        }

    @Test
    fun `a gzipped stream fails the open and says why`() {
        val failure =
            assertFailsWith<AssertionError> { LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/gzipped")) }

        assertTrue("Content-Encoding 'gzip'" in failure.message!!, failure.message)
    }

    @Test
    fun `an infinite timeout opens like any other`() =
        runTest {
            LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/feed"), timeout = Duration.INFINITE).use { stream ->
                outbox.put(signals("""{"n":1}"""))
                stream.awaitSignal("n", 1)
            }
        }

    @Test
    fun `a response that is not a stream fails the open`() {
        val failure =
            assertFailsWith<AssertionError> { LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/page")) }

        assertTrue("text/event-stream" in failure.message!!, failure.message)
        assertTrue("The body was empty." in failure.message!!, failure.message)
    }

    @Test
    fun `the headers the server answered with are kept, whatever their case`() =
        runTest {
            feed().use { stream ->
                assertEquals(listOf("no"), stream.responseHeaders["x-accel-buffering"])
                assertEquals(listOf("text/event-stream"), stream.responseHeaders["Content-Type"])
            }
            assertEquals(emptyMap(), LiveDatastarStream.of("".reader()).responseHeaders)
        }

    @Test
    fun `an answer that is not a stream prints its headers and body, a cookie held back`() {
        val failure =
            assertFailsWith<AssertionError> { LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/rejected")) }
        val message = failure.message!!

        assertTrue("got 413 'text/plain'" in message, message)
        assertTrue("x-rejected: too large" in message.lowercase(), message)
        assertTrue("(held back)" in message, message)
        assertTrue("secret" !in message, message)
        assertTrue("The body began:\n  signals over the limit" in message, message)
    }

    @Test
    fun `an answer whose connection fails before its body says so`() {
        val failure =
            assertFailsWith<AssertionError> { LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/broken")) }

        assertTrue("The connection failed before the body started." in failure.message!!, failure.message)
    }

    @Test
    fun `an answer that never ends shows what came and does not wait for the rest`() {
        val started = System.nanoTime()
        val failure =
            assertFailsWith<AssertionError> { LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/endless")) }

        assertTrue("<p>still going" in failure.message!!, failure.message)
        assertTrue(System.nanoTime() - started < 4_000_000_000L, "the open waited for a body that never ends")
    }

    // History said 1, the stream has since said 2: the answer is what the stream says now.
    @Test
    fun `a value the stream has since changed is not taken for the answer`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"count":1}"""))
                outbox.put(signals("""{"count":2}"""))
                stream.awaitSignal("count", 2)

                assertFailsWith<AssertionError> { stream.awaitSignal("count", 1, timeout = 300.milliseconds) }
            }
        }

    @Test
    fun `a frame Streamlord's rules refuse fails with the stream`() =
        runTest {
            feed().use { stream ->
                outbox.put("event: datastar-patch-elements\ndata: mode sideways\ndata: elements <p/>\n\n")

                val failure = assertFailsWith<AssertionError> { stream.next() }

                assertTrue("rules refuse" in failure.message!!, failure.message)
            }
        }

    // As datastarEvents judges the end of a text: the client takes the line as it ends.
    @Test
    fun `a stream that ends on a line Streamlord's rules refuse fails`() =
        runTest {
            val wire = "event: datastar-patch-signals\ndata: signals {\"a\":1}\n\nretry: soon\n"
            LiveDatastarStream.of(java.io.StringReader(wire)).use { stream ->
                assertEquals(PatchSignals("{\"a\":1}"), stream.next())

                val failure = assertFailsWith<AssertionError> { stream.next() }

                assertTrue("rules refuse" in failure.message!!, failure.message)
            }
        }

    @Test
    fun `a connection that fails says how it ended`() =
        runTest {
            val broken =
                object : java.io.Reader() {
                    override fun read(
                        cbuf: CharArray,
                        off: Int,
                        len: Int,
                    ): Int = throw java.io.IOException("Connection reset")

                    override fun close() = Unit
                }

            val failure = assertFailsWith<AssertionError> { LiveDatastarStream.of(broken).awaitSignal("count", 1) }

            assertTrue("IOException: Connection reset" in failure.message!!, failure.message)
        }

    @Test
    fun `an await after close says the stream was closed`() =
        runTest {
            val stream = feed()
            stream.close()
            stream.use { }

            val failure = assertFailsWith<AssertionError> { stream.awaitSignal("count", 1) }

            assertTrue("closed first" in failure.message!!, failure.message)
        }

    @Test
    fun `a server that never answers fails the open within its timeout`() {
        val failure =
            assertFailsWith<AssertionError> {
                LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/silent"), timeout = 300.milliseconds)
            }

        assertTrue("No answer" in failure.message!!, failure.message)
    }

    // One write, two frames: the patch after the signal is left for the next await.
    @Test
    fun `the events after a signal's value are left for the next await`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"count":1}""") + "event: datastar-patch-elements\ndata: elements <b id=\"c\">1</b>\n\n")
                Thread.sleep(100)

                stream.awaitSignal("count", 1)
                stream.awaitPatchElements(containing = "<b id=\"c\">1</b>", timeout = 1.seconds)
            }
        }

    @Test
    fun `the events before a rejected frame are kept`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"count":1}""") + "event: datastar-patch-elements\ndata: mode sideways\ndata: elements <p/>\n\n")
                Thread.sleep(100)

                assertFailsWith<AssertionError> { stream.next() }
                assertEquals(PatchSignals("""{"count":1}"""), stream.received.single())
            }
        }

    @Test
    fun `a timeout from the caller stays a cancellation`() =
        runTest {
            feed().use { stream ->
                assertFailsWith<TimeoutCancellationException> {
                    withContext(Dispatchers.Default) { withTimeout(200.milliseconds) { stream.awaitSignal("count", 1) } }
                }
            }
        }

    // The wait that gave up took nothing with it: the next wait reads what arrived after.
    @Test
    fun `a wait that runs out loses nothing`() =
        runTest {
            feed().use { stream ->
                repeat(5) {
                    assertFailsWith<AssertionError> { stream.awaitSignal("count", 9, timeout = 20.milliseconds) }
                }
                outbox.put(signals("""{"count":1}"""))
                outbox.put(signals("""{"count":2}"""))

                stream.awaitSignal("count", 2)
                assertEquals(2, stream.received.size)
            }
        }

    // One frame sets two signals and a patch follows: neither signal wait takes the patch.
    @Test
    fun `waiting for signals never moves past a patch`() =
        runTest {
            feed().use { stream ->
                outbox.put(signals("""{"a":1,"b":2}""") + "event: datastar-patch-elements\ndata: elements <b id=\"c\">1</b>\n\n")
                Thread.sleep(100)

                stream.awaitSignal("a", 1)
                stream.awaitSignal("b", 2)
                stream.awaitPatchElements(containing = "<b id=\"c\">1</b>", timeout = 1.seconds)
            }
        }

    @Test
    fun `a patch wait that comes up empty shows every event and says how many it skipped`() =
        runTest {
            feed().use { stream ->
                outbox.put("event: datastar-patch-elements\ndata: elements <div id=\"a\">1</div>\n\n")
                stream.awaitPatchElements(containing = "1")

                val failure = assertFailsWith<AssertionError> { stream.awaitPatchElements(containing = "2", timeout = 200.milliseconds) }

                assertTrue("past the first 1 events, which an earlier wait had seen" in failure.message!!, failure.message)
                assertTrue("The stream carried 1 event" in failure.message!!, failure.message)
            }
        }

    @Test
    fun `it asks with the Accept Datastar's client sends`() =
        runTest {
            LiveDatastarStream.open(URI("http://127.0.0.1:${server.address.port}/accept")).use { }

            assertEquals("text/event-stream, text/html, application/json", accepted)
        }

    /** The client sets `datastar` on the query through URLSearchParams, `{}` for a page with no signals. */
    @Test
    fun `it sends the signals as the client does`() =
        runTest {
            val accept = "http://127.0.0.1:${server.address.port}/accept"
            LiveDatastarStream.open(URI(accept)).use { }
            assertEquals("datastar=%7B%7D", acceptedQuery)

            // Second, after the URI, as with MockMvcTester.datastar.
            LiveDatastarStream.open(URI("$accept?page=2"), """{"q":"a b"}""").use { }
            assertEquals("page=2&datastar=%7B%22q%22%3A%22a+b%22%7D", acceptedQuery)

            // One the URI carries is replaced where it stands, as URLSearchParams.set replaces it.
            LiveDatastarStream.open(URI("$accept?datastar=%7B%22old%22%3A1%7D&page=3"), signals = "{}").use { }
            assertEquals("datastar=%7B%7D&page=3", acceptedQuery)
        }
}
