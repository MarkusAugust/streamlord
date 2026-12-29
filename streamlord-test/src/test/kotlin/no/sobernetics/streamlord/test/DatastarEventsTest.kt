package no.sobernetics.streamlord.test

import no.sobernetics.streamlord.core.domain.DatastarEvent
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.ExecuteScript
import no.sobernetics.streamlord.core.domain.PatchElements
import no.sobernetics.streamlord.core.domain.PatchSignals
import no.sobernetics.streamlord.core.protocol.SseEncoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DatastarEventsTest {
    /** A handler that patches markup, sets two signals, and keeps the connection awake. */
    private val stream =
        SseEncoder.encode(PatchElements("<li>A new head</li>", selector = "#feed", mode = ElementPatchMode.APPEND)) +
            SseEncoder.comment("keep-alive") +
            SseEncoder.encode(PatchSignals("""{"heads":12,"open":true}""")) +
            SseEncoder.encode(PatchSignals("""{"heads":13}"""))

    private val events = datastarEvents(stream)

    @Test
    fun `the events come back as themselves`() {
        assertEquals(3, events.size)
        assertEquals(PatchElements::class, events[0]::class)
    }

    @Test
    fun `it is a list, so your own assertions work on it`() {
        assertEquals(2, events.filterIsInstance<PatchSignals>().size)
        assertTrue(events.any { it is PatchElements })
    }

    @Test
    fun `it equals a list of the same events, whichever side of the assertion it stands on`() {
        val same = events.toList()
        assertEquals(same, events)
        assertEquals<List<DatastarEvent>>(events, same)
        assertEquals(same.hashCode(), events.hashCode())
        assertEquals(datastarEvents(stream), events)
        assertNotEquals<List<DatastarEvent>>(events, same.drop(1))
    }

    @Test
    fun `an element patch is found by any part of its shape`() {
        events.assertPatchElements(selector = "#feed")
        events.assertPatchElements(mode = ElementPatchMode.APPEND)
        events.assertPatchElements(containing = "A new head")
        events.assertPatchElements(elements = "<li>A new head</li>")
        assertEquals("#feed", events.assertPatchElements(containing = "head").selector)
    }

    // The point of the loose default: a test about markup survives a handler gaining a signal.
    @Test
    fun `other events in the stream are ignored`() {
        val busier = stream + SseEncoder.encode(PatchSignals("""{"unrelated":1}"""))

        datastarEvents(busier).assertPatchElements(selector = "#feed")
    }

    @Test
    fun `a signal reads as what the whole stream left it as`() {
        events.assertSignal("heads", 13)
        events.assertSignal("open", true)
        events.assertNoSignal("never-set")
    }

    @Test
    fun `a removed signal is gone rather than null`() {
        val removing = stream + SseEncoder.encode(PatchSignals("""{"open":null}"""))

        datastarEvents(removing).assertNoSignal("open")
    }

    @Test
    fun `onlyIfMissing does not overwrite what is already there`() {
        val wire =
            SseEncoder.encode(PatchSignals("""{"query":"ash"}""")) +
                SseEncoder.encode(PatchSignals("""{"query":"other","page":1}""", onlyIfMissing = true))

        val read = datastarEvents(wire)

        read.assertSignal("query", "ash")
        read.assertSignal("page", 1)
    }

    @Test
    fun `a nested signal is reached with dots`() {
        val wire = SseEncoder.encode(PatchSignals("""{"address":{"city":"Thurn"}}"""))

        datastarEvents(wire).assertSignal("address.city", "Thurn")
    }

    // A stream and an answer that is no stream are read by the same name, as a call may write it.
    @Test
    fun `the text read is named body in both forms`() {
        val wire = SseEncoder.encode(PatchSignals("""{"a":1}"""))

        datastarEvents(body = wire).assertSignal("a", 1)
        datastarEvents(body = wire, header = { null }).assertSignal("a", 1)
    }

    @Test
    fun `assertExactly pins the whole stream`() {
        val one = SseEncoder.encode(PatchSignals("""{"a":1}"""))

        datastarEvents(one).assertExactly(PatchSignals("""{"a":1}"""))
        assertFailsWith<AssertionError> { events.assertExactly(PatchSignals("""{"a":1}""")) }
    }

    @Test
    fun `assertNoPatchElements fails on a patch matching every argument given`() {
        events.assertNoPatchElements(selector = "#missing")
        events.assertNoPatchElements(selector = "#feed", mode = ElementPatchMode.INNER)
        events.assertNoPatchElements(containing = "An old head")
        datastarEvents(SseEncoder.encode(PatchSignals("""{"a":1}"""))).assertNoPatchElements()

        val failure = assertFailsWith<AssertionError> { events.assertNoPatchElements(selector = "#feed", containing = "head") }
        val message = failure.message!!
        assertTrue(message.contains("Expected no element patch with selector #feed, elements containing head"), message)
        assertTrue(message.contains("The stream carried 3 events"), message)
    }

    @Test
    fun `a script comes back as the element patch it is sent as`() {
        val script = datastarEvents(SseEncoder.encode(ExecuteScript("console.log(1)")))

        assertFailsWith<AssertionError> { script.assertNoPatchElements() }
        script.assertEventTypes(PatchElements::class)
        assertFailsWith<IllegalArgumentException> { script.assertEventTypes(ExecuteScript::class) }
        assertFailsWith<IllegalArgumentException> { script.assertEventTypes(DatastarEvent::class) }
    }

    @Test
    fun `assertEventTypes pins the kinds of event and their order`() {
        events.assertEventTypes(PatchElements::class, PatchSignals::class, PatchSignals::class)
        datastarEvents(SseEncoder.comment("alone")).assertEventTypes()

        val failure = assertFailsWith<AssertionError> { events.assertEventTypes(PatchSignals::class, PatchElements::class) }
        val message = failure.message!!
        assertTrue(
            message.contains(
                "Expected exactly these event types: PatchSignals, PatchElements; found PatchElements, PatchSignals, PatchSignals",
            ),
            message,
        )
        assertTrue(message.contains("The stream carried 3 events"), message)
        assertFailsWith<AssertionError> { events.assertEventTypes(PatchElements::class, PatchSignals::class) }
        assertFailsWith<AssertionError> { events.assertEventTypes() }
    }

    @Test
    fun `a comment is carried but is not an event`() {
        assertEquals(4, events.messages.size)
        assertEquals(listOf("keep-alive"), events.messages[1].comments)
        datastarEvents(SseEncoder.comment("alone")).assertNoEvents()
    }

    /**
     * The failure message is most of the value. A test that says only "expected true, was false"
     * sends you back to the handler to print the stream by hand, which is the moment people
     * decide the test was not worth writing.
     */
    @Test
    fun `a failure says what was wanted and what the stream actually carried`() {
        val failure = assertFailsWith<AssertionError> { events.assertPatchElements(selector = "#missing") }
        val message = failure.message!!

        assertTrue(message.contains("selector #missing"), message)
        assertTrue(message.contains("The stream carried 3 events"), message)
        assertTrue(message.contains("datastar-patch-elements"), message)
        assertTrue(message.contains("A new head"), message)
    }

    @Test
    fun `a failing signal assertion names the value it found`() {
        val failure = assertFailsWith<AssertionError> { events.assertSignal("heads", 99) }

        assertTrue(failure.message!!.contains("'heads' is 13, expected 99"), failure.message!!)
    }

    @Test
    fun `a failure on an empty stream says so rather than printing nothing`() {
        val failure = assertFailsWith<AssertionError> { datastarEvents("").assertPatchElements() }

        assertTrue(failure.message!!.contains("no Datastar events"), failure.message!!)
    }

    @Test
    fun `a patch sent without a mode matches the default the client will use`() {
        val wire = SseEncoder.encode(PatchElements("<p>x</p>", selector = "#a"))

        datastarEvents(wire).assertPatchElements(mode = ElementPatchMode.OUTER)
    }
}
