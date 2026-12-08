package io.github.markusaugust.streamlord.spring

import io.github.markusaugust.streamlord.core.SignalsTooLargeException
import io.github.markusaugust.streamlord.core.application.Streamlord
import io.github.markusaugust.streamlord.core.domain.DatastarEvent
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.ElementsResponse
import io.github.markusaugust.streamlord.core.domain.ExecuteScript
import io.github.markusaugust.streamlord.core.domain.InterpolatedExpressionException
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.domain.interpolate
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.port.driving.DatastarStream
import io.github.markusaugust.streamlord.core.port.driving.patchSignals
import io.github.markusaugust.streamlord.json.jackson.JacksonSignalsCodec
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SpringAdapterTest {
    data class Search(
        val query: String = "",
        val page: Int = 1,
    )

    private val streamlord = Streamlord(codec = JacksonSignalsCodec.default())

    @Test
    fun `streaming response body writes sse with headers`() {
        val response = MockHttpServletResponse()
        val body =
            response.datastarStream(streamlord) {
                patchElements("""<div id="a">1</div>""")
                patchSignals(Search("ash", 2))
                removeElements("#b")
            }
        body.writeTo(response.outputStream)

        assertTrue(response.contentType!!.startsWith("text/event-stream"))
        assertEquals("no-cache", response.getHeader("Cache-Control"))
        // No request given and none that Spring MVC is handling, so nothing says it is HTTP/1.1.
        assertNull(response.getHeader("Connection"))
        assertEquals(
            "event: datastar-patch-elements\ndata: elements <div id=\"a\">1</div>\n\n" +
                "event: datastar-patch-signals\ndata: signals {\"query\":\"ash\",\"page\":2}\n\n" +
                "event: datastar-patch-elements\ndata: selector #b\ndata: mode remove\n\n",
            response.contentAsString,
        )
    }

    // runBlocking on the thread writing the body: the heartbeat runs beside a handler that suspends.
    @Test
    fun `a heartbeat bean writes keep-alive comments into a silent stream`() {
        val response = MockHttpServletResponse()
        response
            .datastarStream(Streamlord(heartbeat = 50.milliseconds)) { delay(300.milliseconds) }
            .writeTo(response.outputStream)

        assertTrue(": keep-alive" in response.contentAsString, response.contentAsString)
    }

    // The heartbeat runs on Dispatchers.IO, so a block that blocks its own thread does not hold it.
    @Test
    fun `a block that blocks its thread still gets its heartbeat`() {
        val response = MockHttpServletResponse()
        response
            .datastarStream(Streamlord(heartbeat = 50.milliseconds)) { Thread.sleep(300) }
            .writeTo(response.outputStream)

        assertTrue(": keep-alive" in response.contentAsString, response.contentAsString)
    }

    @Test
    fun `a heartbeat for one stream applies when the bean has none`() {
        val response = MockHttpServletResponse()
        response
            .datastarStream(Streamlord(), heartbeat = 50.milliseconds) { delay(300.milliseconds) }
            .writeTo(response.outputStream)

        assertTrue(": keep-alive" in response.contentAsString, response.contentAsString)
    }

    @Test
    fun `null for one stream silences the bean's heartbeat`() {
        val response = MockHttpServletResponse()
        response
            .datastarStream(Streamlord(heartbeat = 50.milliseconds), heartbeat = null) { delay(300.milliseconds) }
            .writeTo(response.outputStream)

        assertEquals("", response.contentAsString)
    }

    @Test
    fun `the flow variant takes a heartbeat for its stream`() {
        val response = MockHttpServletResponse()
        val events = flow<DatastarEvent> { delay(300.milliseconds) }
        response
            .datastarStream(events, Streamlord(), heartbeat = 50.milliseconds)
            .writeTo(response.outputStream)

        assertTrue(": keep-alive" in response.contentAsString, response.contentAsString)
    }

    // At the controller, while a status can still be sent, rather than once the body is running.
    @Test
    fun `a heartbeat that is not positive fails when the stream is asked for`() {
        assertFailsWith<IllegalArgumentException> {
            MockHttpServletResponse().datastarStream(heartbeat = 0.milliseconds) {}
        }
    }

    @Test
    fun `a heartbeat for one stream reaches a gzipped stream`() {
        val request = MockHttpServletRequest("GET", "/feed").apply { addHeader("Accept-Encoding", "gzip") }
        val response = MockHttpServletResponse()

        response
            .datastarStream(Streamlord(compress = true), request, heartbeat = 50.milliseconds) { delay(300.milliseconds) }
            .writeTo(response.outputStream)

        val text =
            java.util.zip
                .GZIPInputStream(response.contentAsByteArray.inputStream())
                .readBytes()
                .decodeToString()
        assertTrue(text.startsWith(": keep-alive"), text)
    }

    // The JVM entry point code compiled against 0.12 calls: it must keep the bean's heartbeat.
    @Test
    fun `the 0_12 signature still applies the bean's heartbeat`() {
        val response = MockHttpServletResponse()
        val block: suspend DatastarStream.() -> Unit = { delay(300.milliseconds) }
        val old =
            Class.forName("io.github.markusaugust.streamlord.spring.ServletKt").getMethod(
                "datastarStream\$default",
                jakarta.servlet.http.HttpServletResponse::class.java,
                Streamlord::class.java,
                jakarta.servlet.http.HttpServletRequest::class.java,
                io.github.markusaugust.streamlord.core.application.StreamAuthorisation::class.java,
                Function2::class.java,
                Int::class.javaPrimitiveType,
                Any::class.java,
            )

        // Mask 0b110: request and authorisation left to their defaults.
        val body = old.invoke(null, response, Streamlord(heartbeat = 50.milliseconds), null, null, block, 0b110, null)
        (body as org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody).writeTo(response.outputStream)

        assertTrue(": keep-alive" in response.contentAsString, response.contentAsString)
    }

    @Test
    fun `a compressing bean gzips the stream for a request that takes it`() {
        val request = MockHttpServletRequest("GET", "/feed").apply { addHeader("Accept-Encoding", "gzip, br") }
        val response = MockHttpServletResponse()

        response
            .datastarStream(Streamlord(compress = true), request) { patchSignals("n" to 1) }
            .writeTo(response.outputStream)

        assertEquals("gzip", response.getHeader("Content-Encoding"))
        assertEquals(listOf("Accept-Encoding"), response.getHeaders("Vary"))
        assertEquals(
            "event: datastar-patch-signals\ndata: signals {\"n\":1}\n\n",
            java.util.zip
                .GZIPInputStream(response.contentAsByteArray.inputStream())
                .readBytes()
                .decodeToString(),
        )
    }

    @Test
    fun `a Vary already on the response is kept`() {
        val request = MockHttpServletRequest("GET", "/feed").apply { addHeader("Accept-Encoding", "gzip") }
        val response = MockHttpServletResponse().apply { addHeader("Vary", "Origin") }

        response.datastarStream(Streamlord(compress = true), request) { patchSignals("n" to 1) }.writeTo(response.outputStream)

        assertEquals(listOf("Origin", "Accept-Encoding"), response.getHeaders("Vary"))
    }

    // A stream cut short by an exception is left unterminated, so the client sees it fail.
    @Test
    fun `a stream that throws leaves the gzip member unfinished`() {
        val request = MockHttpServletRequest("GET", "/feed").apply { addHeader("Accept-Encoding", "gzip") }
        val response = MockHttpServletResponse()
        val body =
            response.datastarStream(Streamlord(compress = true), request) {
                patchSignals("n" to 1)
                error("the handler failed")
            }

        assertFailsWith<IllegalStateException> { body.writeTo(response.outputStream) }
        assertFailsWith<java.io.EOFException> {
            java.util.zip
                .GZIPInputStream(response.contentAsByteArray.inputStream())
                .readBytes()
        }
    }

    // Its headers have gone out, with whatever content type they carried.
    @Test
    fun `a committed response cannot become a stream`() {
        val response = MockHttpServletResponse().apply { setCommitted(true) }

        assertFailsWith<IllegalStateException> { response.datastarStream { patchSignals("n" to 1) } }
    }

    @Test
    fun `without the request, or without gzip in it, the stream is plain`() {
        for (request in listOf(null, MockHttpServletRequest("GET", "/feed"))) {
            val response = MockHttpServletResponse()
            response.datastarStream(Streamlord(compress = true), request) { patchSignals("n" to 1) }.writeTo(response.outputStream)

            assertNull(response.getHeader("Content-Encoding"))
            assertEquals("event: datastar-patch-signals\ndata: signals {\"n\":1}\n\n", response.contentAsString)
            // Without the request it is never gzipped, so it does not vary; with one, it might have been.
            assertEquals(if (request == null) emptyList() else listOf("Accept-Encoding"), response.getHeaders("Vary"))
        }
    }

    @Test
    fun `flow variant`() {
        val response = MockHttpServletResponse()
        response.datastarStream(flowOf(PatchSignals("{\"a\":1}"))).writeTo(response.outputStream)
        assertEquals("event: datastar-patch-signals\ndata: signals {\"a\":1}\n\n", response.contentAsString)
    }

    @Test
    fun `a typed read of Streamlord's own JSON is the parsed body`() {
        val post =
            MockHttpServletRequest("POST", "/x").apply {
                setContent("""{"query":"fire","at":{"x":1.5}}""".toByteArray())
                contentType = "application/json"
            }
        assertEquals("""{"query":"fire","at":{"x":1.5}}""", post.readSignals<JsonObject>(streamlord)?.toJson())
    }

    @Test
    fun `reads signals from query for GET and body for POST`() {
        val get =
            MockHttpServletRequest("GET", "/x").apply {
                addParameter("datastar", """{"query":"ash","page":3}""")
                addHeader("Datastar-Request", "true")
            }
        assertEquals(Search("ash", 3), get.readSignals<Search>(streamlord))
        assertEquals(3, get.readSignals().int("page"))
        assertTrue(get.isDatastarRequest)

        val post =
            MockHttpServletRequest("POST", "/x").apply {
                setContent("""{"query":"fire"}""".toByteArray())
                contentType = "application/json"
            }
        assertEquals(Search("fire"), post.readSignals<Search>(streamlord))
        // A body read once is gone; a second read is not a request without signals.
        assertFailsWith<IllegalStateException> { post.readSignalsOr(Search(), streamlord) }

        val empty = MockHttpServletRequest("GET", "/x")
        assertNull(empty.readSignals<Search>(streamlord))
        assertEquals(Search(), empty.readSignalsOr(Search(), streamlord))

        // payload: null, as the client sends it in the query and in the body: no signals, as above.
        val nullQuery = MockHttpServletRequest("GET", "/x").apply { addParameter("datastar", "null") }
        assertTrue(nullQuery.readSignals().isEmpty())
        val nullBody =
            MockHttpServletRequest("POST", "/x").apply {
                setContent("null".toByteArray())
                contentType = "application/json"
            }
        assertEquals(Search(), nullBody.readSignalsOr(Search(), streamlord))
    }

    @Test
    fun `oversized bodies are cut off at the limit`() {
        val small = Streamlord(maxSignalsSize = 64)
        val body = ("{\"a\":\"" + "x".repeat(10_000) + "\"}").toByteArray()

        // Declared length: rejected before a byte is read.
        val declared = MockHttpServletRequest("POST", "/x").apply { setContent(body) }
        assertEquals(body.size.toLong(), assertFailsWith<SignalsTooLargeException> { declared.readSignals(small) }.actualSize)

        // Chunked (no length): reading stops one byte past the limit.
        val chunked =
            object : MockHttpServletRequest("POST", "/x") {
                override fun getContentLengthLong(): Long = -1
            }.apply { setContent(body) }
        assertEquals(65L, assertFailsWith<SignalsTooLargeException> { chunked.readSignals(small) }.actualSize)
    }

    @Test
    fun `response entities carry datastar headers`() {
        val el = datastarElements("<li>x</li>", selector = "#list", mode = ElementPatchMode.APPEND)
        assertEquals(
            "text/html;charset=utf-8",
            el.headers.contentType
                .toString()
                .replace(" ", ""),
        )
        assertEquals("#list", el.headers.getFirst("datastar-selector"))
        assertEquals("append", el.headers.getFirst("datastar-mode"))

        val built = datastarElements(interpolate("<li>%s</li>", "<b>"), selector = "#list")
        assertEquals("<li>&lt;b&gt;</li>", built.body)
        assertEquals("#list", built.headers.getFirst("datastar-selector"))

        // The bean goes last, as in datastarElements.
        val sig = datastarSignals(Search("q"), true, streamlord)
        assertEquals("""{"query":"q","page":1}""", sig.body)
        assertEquals("true", sig.headers.getFirst("datastar-only-if-missing"))

        val js = datastarScript("1", mapOf("type" to "module"))
        assertEquals("""{"type":"module"}""", js.headers.getFirst("datastar-script-attributes"))
    }

    @Test
    fun `the elements guard reaches response entities and reactive events`() =
        runTest {
            val guarded = Streamlord(guardElements = true)
            val broken = """<li id="a" data-text=""></li>"""
            val e = assertFailsWith<InterpolatedExpressionException> { datastarElements(broken, streamlord = guarded) }
            assertEquals("data-text", e.attribute)
            assertFailsWith<InterpolatedExpressionException> { flowOf(PatchElements(broken)).asServerSentEvents(guarded).toList() }
            assertFailsWith<InterpolatedExpressionException> { ElementsResponse(broken).toResponseEntity(streamlord = guarded) }
            assertFailsWith<InterpolatedExpressionException> { PatchElements(broken).toServerSentEvent(guarded) }
            assertEquals(broken, ElementsResponse(broken).toResponseEntity().body)
            assertEquals("elements $broken", PatchElements(broken).toServerSentEvent().data())
            assertEquals(broken, datastarElements(broken).body)
            assertEquals(1, flowOf(PatchElements(broken)).asServerSentEvents().toList().size)
            assertEquals(1, flowOf(PatchElements("""<li id="a" data-text="${'$'}count"></li>""")).asServerSentEvents(guarded).toList().size)
        }

    @Test
    fun `events map onto spring server-sent events`() =
        runTest {
            val events =
                flowOf(
                    PatchElements("<div>\n</div>", selector = "#a", mode = ElementPatchMode.INNER, eventId = "7", retry = 2.seconds),
                    ExecuteScript("x()"),
                ).asServerSentEvents().toList()

            assertEquals("datastar-patch-elements", events[0].event())
            assertEquals("7", events[0].id())
            assertEquals(2000L, events[0].retry()?.toMillis())
            assertEquals("selector #a\nmode inner\nelements <div>\nelements </div>", events[0].data())
            assertNull(events[1].id())
            assertEquals("selector body\nmode append\nelements <script data-effect=\"el.remove()\">x()</script>", events[1].data())
        }

    @Test
    fun `patch mode converter binds wire tokens`() {
        assertEquals(ElementPatchMode.APPEND, ElementPatchModeConverter().convert("append"))
    }

    @Test
    fun `keep-alive is an HTTP 1_1 header`() {
        val http2 = MockHttpServletResponse()
        http2
            .datastarStream(
                streamlord,
                MockHttpServletRequest("GET", "/x").apply {
                    protocol = "HTTP/2.0"
                },
            ) { comment() }
            .writeTo(http2.outputStream)
        assertEquals(null, http2.getHeader("Connection"))
        assertEquals("no-cache", http2.getHeader("Cache-Control"))

        val http11 = MockHttpServletResponse()
        http11
            .datastarStream(
                streamlord,
                MockHttpServletRequest("GET", "/x").apply {
                    protocol = "HTTP/1.1"
                },
            ) { comment() }
            .writeTo(http11.outputStream)
        assertEquals("keep-alive", http11.getHeader("Connection"))
    }

    // The body runs on another thread; a test reading the headers MockMvc hands back would race it.
    @Test
    fun `keep-alive is set before the body runs, gzip only with its first write`() {
        val request =
            MockHttpServletRequest("GET", "/x").apply {
                protocol = "HTTP/1.1"
                addHeader("Accept-Encoding", "gzip")
            }
        val response = MockHttpServletResponse()

        val body = response.datastarStream(Streamlord(compress = true), request) { comment() }

        assertEquals("keep-alive", response.getHeader("Connection"))
        assertNull(response.getHeader("Content-Encoding"))
        body.writeTo(response.outputStream)
        assertEquals("gzip", response.getHeader("Content-Encoding"))
    }

    @Test
    fun `a stream that fails before its first write leaves no Content-Encoding`() {
        val request = MockHttpServletRequest("GET", "/x").apply { addHeader("Accept-Encoding", "gzip") }
        val response = MockHttpServletResponse()
        val body = response.datastarStream(Streamlord(compress = true), request) { error("before anything was written") }

        assertFailsWith<IllegalStateException> { body.writeTo(response.outputStream) }
        assertNull(response.getHeader("Content-Encoding"))
    }

    // A bare Flow<ServerSentEvent> gets its content type from Spring and no other header.
    @Test
    fun `the reactive response carries the stream headers`() =
        runTest {
            val response = flowOf<DatastarEvent>(PatchSignals("""{"heads":13}""")).asDatastarResponse()

            assertEquals("text/event-stream", response.headers.contentType.toString())
            assertEquals("no-cache", response.headers.getFirst("Cache-Control"))
            assertEquals("no", response.headers.getFirst("X-Accel-Buffering"))
            assertEquals(
                "signals {\"heads\":13}",
                response.body!!
                    .toList()
                    .single()
                    .data(),
            )
        }

    @Test
    fun `the default retry is left off a reactive event, as it is left off the wire`() {
        assertEquals(null, PatchSignals("{}", retry = 1.seconds).toServerSentEvent().retry())
        assertEquals(2000, PatchSignals("{}", retry = 2.seconds).toServerSentEvent().retry()!!.toMillis())
    }
}
