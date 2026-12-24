package no.sobernetics.streamlord.core

import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.ElementsResponse
import no.sobernetics.streamlord.core.domain.ExecuteScript
import no.sobernetics.streamlord.core.domain.PatchElements
import no.sobernetics.streamlord.core.domain.PatchSignals
import no.sobernetics.streamlord.core.domain.ScriptResponse
import no.sobernetics.streamlord.core.domain.SignalsResponse
import no.sobernetics.streamlord.core.json.JsonBoolean
import no.sobernetics.streamlord.core.json.JsonNumber
import no.sobernetics.streamlord.core.json.JsonString
import no.sobernetics.streamlord.core.protocol.SseFrame
import no.sobernetics.streamlord.core.protocol.SseMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.milliseconds

/** Events, responses and frames are values: checked when made, equal when made alike, and never changed after. */
class ValuesTest {
    @Test
    fun `an attribute added to the map after the event was made never reaches the wire`() {
        val attributes = mutableMapOf("type" to "module")
        val event = ExecuteScript("go()", attributes = attributes)
        attributes["onerror=alert(1) x"] = "y"

        assertEquals(ExecuteScript("go()", attributes = mapOf("type" to "module")).scriptTag, event.scriptTag)
        assertEquals(mapOf("type" to "module"), event.attributes)
    }

    @Test
    fun `an attribute added to the map after the response was made never reaches the headers`() {
        val attributes = mutableMapOf("type" to "module")
        val response = ScriptResponse("go()", attributes)
        attributes["onerror=alert(1) x"] = "y"

        assertEquals(mapOf("type" to "module"), response.attributes)
        assertEquals(ScriptResponse("go()", mapOf("type" to "module")).headers, response.headers)
    }

    @Test
    fun `a data line added after the frame was made never reaches the wire`() {
        val lines = mutableListOf("a")
        val frame = SseFrame("e", dataLines = lines)
        lines += "b\nevent: forged"

        assertEquals("event: e\ndata: a\n\n", frame.render())
        assertEquals(listOf("a"), frame.dataLines)
    }

    @Test
    fun `a message keeps the lines it was read with`() {
        val data = mutableListOf("elements <p id=\"a\"></p>")
        val comments = mutableListOf("ping")
        val message = SseMessage("datastar-patch-elements", null, null, data, comments)
        data.clear()
        comments.clear()

        assertEquals(listOf("elements <p id=\"a\"></p>"), message.data)
        assertEquals(listOf("ping"), message.comments)
    }

    @Test
    fun `values made alike are equal and hash alike, and differ by any field`() {
        val pairs =
            listOf(
                PatchElements("<p id=\"a\"></p>", eventId = "1") to PatchElements("<p id=\"a\"></p>", eventId = "2"),
                PatchSignals("{\"a\":1}") to PatchSignals("{\"a\":1}", onlyIfMissing = true),
                ExecuteScript("go()", attributes = mapOf("type" to "module")) to ExecuteScript("go()", retry = 5.milliseconds),
                ElementsResponse("<p id=\"a\"></p>") to ElementsResponse("<p>a</p>", "#a", ElementPatchMode.INNER),
                SignalsResponse("{\"a\":1}") to SignalsResponse("{\"a\":2}"),
                ScriptResponse("go()", mapOf("type" to "module")) to ScriptResponse("go()"),
                SseFrame("e", "1", 5.milliseconds, listOf("a")) to SseFrame("e", "1", 5.milliseconds, listOf("b")),
                SseMessage("e", "1", "5", listOf("a"), listOf("c")) to SseMessage("e", "1", "5", listOf("a"), listOf("d")),
                JsonString("a") to JsonString("b"),
                // The text is the value, as it came: 1.0 is another number than 1.
                JsonNumber("1") to JsonNumber("1.0"),
                JsonBoolean(true) to JsonBoolean(false),
            )
        for ((value, other) in pairs) {
            val twin = rebuilt(value)
            assertEquals(value, twin)
            assertEquals(value.hashCode(), twin.hashCode())
            assertEquals(value.toString(), twin.toString())
            assertNotEquals(value, other)
            assertNotEquals<Any>(value, "not a value")
        }
    }

    @Test
    fun `a value prints its name and every field`() {
        assertEquals(
            "PatchSignals(signals={\"a\":1}, onlyIfMissing=true, eventId=7, retry=5ms)",
            PatchSignals("{\"a\":1}", onlyIfMissing = true, eventId = "7", retry = 5.milliseconds).toString(),
        )
        assertEquals("SseFrame(event=e, id=null, retry=null, dataLines=[a, b])", SseFrame("e", dataLines = listOf("a", "b")).toString())
        assertEquals("JsonString(value=a)", JsonString("a").toString())
        assertEquals("JsonNumber(text=1e3)", JsonNumber("1e3").toString())
        assertEquals("JsonBoolean(value=true)", JsonBoolean.TRUE.toString())
    }

    /** The same value made a second time from its fields, so nothing is shared but what is equal. */
    private fun rebuilt(value: Any): Any =
        when (value) {
            is PatchElements -> {
                PatchElements(
                    value.elements,
                    value.selector,
                    value.mode,
                    value.namespace,
                    value.useViewTransition,
                    value.viewTransitionSelector,
                    value.eventId,
                    value.retry,
                )
            }

            is PatchSignals -> {
                PatchSignals(value.signals, value.onlyIfMissing, value.eventId, value.retry)
            }

            is ExecuteScript -> {
                ExecuteScript(value.script, value.autoRemove, value.attributes.toMap(), value.eventId, value.retry)
            }

            is ElementsResponse -> {
                ElementsResponse(
                    value.elements,
                    value.selector,
                    value.mode,
                    value.namespace,
                    value.useViewTransition,
                    value.viewTransitionSelector,
                )
            }

            is SignalsResponse -> {
                SignalsResponse(value.signals, value.onlyIfMissing)
            }

            is ScriptResponse -> {
                ScriptResponse(value.script, value.attributes.toMap())
            }

            is SseFrame -> {
                SseFrame(value.event, value.id, value.retry, value.dataLines.toList())
            }

            is SseMessage -> {
                SseMessage(value.event, value.id, value.retry, value.data.toList(), value.comments.toList())
            }

            is JsonString -> {
                JsonString(value.value)
            }

            is JsonNumber -> {
                JsonNumber(value.text)
            }

            is JsonBoolean -> {
                JsonBoolean(value.value)
            }

            else -> {
                error("no rebuild for $value")
            }
        }
}
