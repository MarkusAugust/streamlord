package no.sobernetics.streamlord.core

import kotlinx.coroutines.test.runTest
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.application.readSignals
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.ElementsResponse
import no.sobernetics.streamlord.core.domain.ScriptResponse
import no.sobernetics.streamlord.core.domain.SignalsResponse
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.core.json.JsonValue
import no.sobernetics.streamlord.core.port.driven.BuiltInSignalsCodec
import no.sobernetics.streamlord.core.port.driven.IncomingRequest
import no.sobernetics.streamlord.core.port.driven.SignalsCodec
import no.sobernetics.streamlord.core.port.driven.isDatastarRequest
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadSignalsTest {
    private class FakeRequest(
        override val method: String,
        private val query: Map<String, String> = emptyMap(),
        // What Datastar's client sends with every body.
        private val headers: Map<String, String> = mapOf("Content-Type" to "application/json"),
        private val body: String = "",
    ) : IncomingRequest {
        var bodyReads = 0
        var lastLimit = -1

        override fun queryParameter(name: String): String? = query[name]

        override fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value

        override suspend fun bodyText(maxBytes: Int): String {
            bodyReads++
            lastLimit = maxBytes
            return body
        }
    }

    @Test
    fun `GET and DELETE read the datastar query parameter`() =
        runTest {
            for (method in listOf("GET", "delete")) {
                val req = FakeRequest(method, query = mapOf("datastar" to """{"q":"ash"}"""), body = """{"q":"body"}""")
                assertEquals("ash", Streamlord.Default.readSignals(req).string("q"))
                assertEquals(0, req.bodyReads)
            }
        }

    @Test
    fun `POST PUT PATCH and QUERY read the body`() =
        runTest {
            for (method in listOf("POST", "PUT", "PATCH", "QUERY")) {
                val req = FakeRequest(method, query = mapOf("datastar" to """{"q":"query"}"""), body = """{"q":"body"}""")
                assertEquals("body", Streamlord.Default.readSignals(req).string("q"))
            }
        }

    @Test
    fun `absent signals yield the empty object and null for typed reads`() =
        runTest {
            val req = FakeRequest("GET")
            assertEquals(JsonObject.EMPTY, Streamlord.Default.readSignals(req))
            assertNull(Streamlord.Default.readSignalsJson(req))
            assertNull(Streamlord.Default.readSignals<Map<String, Any?>>(req))
        }

    // payload: null in a backend action's options: the client sends JSON.stringify(null), in the body or the query.
    @Test
    fun `a null payload is read as no signals, as an absent one is`() =
        runTest {
            for (req in listOf(FakeRequest("POST", body = "null"), FakeRequest("GET", query = mapOf("datastar" to " null ")))) {
                assertEquals(JsonObject.EMPTY, Streamlord.Default.readSignals(req))
                assertNull(Streamlord.Default.readSignalsJson(req))
                assertNull(Streamlord.Default.readSignals<Map<String, Any?>>(req))
            }
        }

    @Test
    fun `typed reads through the built-in codec`() =
        runTest {
            val req = FakeRequest("POST", body = """{"count":2,"name":"x"}""")
            assertEquals(mapOf("count" to 2L, "name" to "x"), Streamlord.Default.readSignals<Map<String, Any?>>(req))
            assertEquals("""{"count":2,"name":"x"}""", Streamlord.Default.readSignals<String>(req))
            // A type the codec is not set up for is the server's to fix, whatever the request sent.
            val unsupported = assertFailsWith<SignalsCodecException> { Streamlord.Default.readSignals<ReadSignalsTest>(req) }
            assertFalse(unsupported is SignalsDecodeException, "$unsupported")
        }

    // Streamlord's own JSON is the parsed body, whichever codec is configured and whatever it knows.
    @Test
    fun `a typed read of Streamlord's own JSON does not ask the codec`() =
        runTest {
            val knowsNothing =
                object : SignalsCodec {
                    override fun encode(
                        value: Any?,
                        type: KType,
                    ): String = "{}"

                    override fun <T : Any> decode(
                        json: String,
                        type: KType,
                    ): T = throw SignalsCodecException("no serializer for $type")
                }
            val streamlord = Streamlord(codec = knowsNothing)
            val body = """{"count":2,"at":{"x":1.5}}"""

            assertEquals(JsonParser.parseObject(body), streamlord.readSignals<JsonObject>(FakeRequest("POST", body = body)))
            assertEquals(JsonParser.parse(body), streamlord.readSignals<JsonValue>(FakeRequest("POST", body = body)))
            assertNull(streamlord.readSignals<JsonObject>(FakeRequest("GET")))
            // A body that is not JSON fails as the untyped read fails.
            val typed = assertFailsWith<SignalsDecodeException> { streamlord.readSignals<JsonObject>(FakeRequest("POST", body = "{oops}")) }
            assertIs<JsonParseException>(typed.cause)
        }

    @Test
    fun `a codec failure that is not ours is the request's`() =
        runTest {
            val failing =
                object : SignalsCodec {
                    override fun encode(
                        value: Any?,
                        type: KType,
                    ): String = "{}"

                    override fun <T : Any> decode(
                        json: String,
                        type: KType,
                    ): T = error("no such field")
                }
            val req = FakeRequest("POST", body = """{"count":2}""")

            assertFailsWith<SignalsDecodeException> { Streamlord(codec = failing).readSignals<Map<String, Any?>>(req) }
        }

    @Test
    fun `oversized payloads are rejected before parsing and the limit reaches the adapter`() =
        runTest {
            val small = Streamlord(maxSignalsSize = 10)
            val req = FakeRequest("POST", body = """{"a":"${"x".repeat(20)}"}""")
            assertFailsWith<SignalsTooLargeException> { small.readSignals(req) }
            assertEquals(10, req.lastLimit)
            val query = FakeRequest("GET", query = mapOf("datastar" to """{"a":"${"x".repeat(20)}"}"""))
            assertFailsWith<SignalsTooLargeException> { small.readSignals(query) }
        }

    @Test
    fun `the built-in codec takes text that is no JSON as the request's fault`() {
        for (type in listOf(typeOf<JsonValue>(), typeOf<JsonObject>(), typeOf<Map<String, Any?>>())) {
            val failure = assertFailsWith<SignalsDecodeException>("$type") { BuiltInSignalsCodec.decode<Any>("{oops}", type) }
            assertIs<JsonParseException>(failure.cause)
        }
    }

    @Test
    fun `invalid JSON is the request's fault, as a field of the wrong kind is`() =
        runTest {
            val req = FakeRequest("POST", body = "{oops}")
            val failure = assertFailsWith<SignalsDecodeException> { Streamlord.Default.readSignals(req) }
            assertIs<JsonParseException>(failure.cause)
        }

    @Test
    fun `datastar request header is detected case-insensitively`() {
        assertTrue(FakeRequest("GET", headers = mapOf("datastar-request" to "TRUE")).isDatastarRequest)
        assertFalse(FakeRequest("GET").isDatastarRequest)
    }

    @Test
    fun `non-sse responses carry their options as headers`() {
        val el = ElementsResponse("<li>x</li>", selector = "#list", mode = ElementPatchMode.APPEND, useViewTransition = true)
        assertEquals(
            mapOf("datastar-selector" to "#list", "datastar-mode" to "append", "datastar-use-view-transition" to "true"),
            el.headers,
        )
        assertEquals(emptyMap(), ElementsResponse("""<div id="a"></div>""").headers)
        assertEquals(mapOf("datastar-only-if-missing" to "true"), SignalsResponse("{}", onlyIfMissing = true).headers)
        assertEquals(mapOf("datastar-script-attributes" to """{"type":"module"}"""), ScriptResponse("1", mapOf("type" to "module")).headers)
        assertFailsWith<DatastarEventValidationException> { ElementsResponse("<li>x</li>", mode = ElementPatchMode.APPEND) }
        assertFailsWith<DatastarEventValidationException> { ScriptResponse("1", mapOf("nonce" to "a\nb")) }
    }
}
