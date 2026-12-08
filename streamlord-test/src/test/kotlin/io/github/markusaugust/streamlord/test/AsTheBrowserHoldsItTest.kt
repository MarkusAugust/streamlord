package io.github.markusaugust.streamlord.test

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.domain.DatastarEvent
import io.github.markusaugust.streamlord.core.domain.ElementNamespace
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.ExecuteScript
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.protocol.SseEncoder
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The assertions against what the Datastar 1.0.5 client ends up holding for the same stream. */
class AsTheBrowserHoldsItTest {
    private fun stream(vararg events: DatastarEvent) = datastarEvents(events.joinToString("") { SseEncoder.encode(it) })

    @Test
    fun `onlyIfMissing is honoured leaf by leaf`() {
        val events = stream(PatchSignals("""{"a":{"b":1}}"""), PatchSignals("""{"a":{"b":2,"c":3}}""", onlyIfMissing = true))

        events.assertSignal("a.b", 1)
        events.assertSignal("a.c", 3)
    }

    @Test
    fun `numbers are compared by value`() {
        val events = stream(PatchSignals("""{"heads":13,"ratio":0.50,"big":1e2}"""))

        events.assertSignal("heads", 13.0)
        events.assertSignal("ratio", 0.5)
        events.assertSignal("big", 100)
        assertFailsWith<AssertionError> { events.assertSignal("heads", 14) }
    }

    @Test
    fun `null means the signal is not there`() {
        val events = stream(PatchSignals("""{"a":1,"b":2}"""), PatchSignals("""{"a":null}"""))

        events.assertSignal("a", null)
        events.assertSignal("never", null)
        assertFailsWith<AssertionError> { events.assertSignal("b", null) }
    }

    @Test
    fun `a key the client cannot hold fails where it is read`() {
        // Streamlord can no longer send one; another server can, and the client would lose it.
        for (key in listOf("a.b", "__proto__", "constructor")) {
            val failure =
                assertFailsWith<DatastarEventValidationException>(key) {
                    datastarEvents("event: datastar-patch-signals\ndata: signals {\"c\":{\"$key\":{}}}\n\n")
                }
            assertTrue("'$key'" in failure.message.orEmpty(), failure.message)
        }
        stream(PatchSignals("""{"c":{"d":{"e":2}}}""")).assertSignal("c.d.e", 2)
    }

    @Test
    fun `an object patched onto an array sets its indices`() {
        stream(PatchSignals("""{"items":[1,2]}"""), PatchSignals("""{"items":{"0":9}}""")).assertSignal("items", listOf(9, 2))
    }

    @Test
    fun `signals written as an object literal are read as the client reads them`() {
        // The reference writes them so, as a data-signals value; the client runs what JSON.parse refuses.
        val events = datastarEvents("event: datastar-patch-signals\ndata: signals {count: 1, user: {name: 'Gorvek'}}\n\n")
        events.assertSignal("count", 1)
        events.assertSignal("user.name", "Gorvek")
    }

    @Test
    fun `signals that are code and no plain value fail where they are read`() {
        // Another server can send them, and the client would run them.
        val failure =
            assertFailsWith<DatastarEventValidationException> {
                datastarEvents("event: datastar-patch-signals\ndata: signals {count: count + 1}\n\n")
            }
        assertTrue("runs as JavaScript" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `assertExactly takes the event that was sent`() {
        stream(ExecuteScript("console.log(1)")).assertExactly(ExecuteScript("console.log(1)"))
        stream(PatchSignals("""{"total": 3}""", retry = 1.seconds)).assertExactly(PatchSignals("""{"total":3}"""))
        stream(PatchElements("<p id=\"a\">one\r\ntwo</p>")).assertExactly(PatchElements("<p id=\"a\">one\r\ntwo</p>"))
        assertFailsWith<AssertionError> { stream(PatchSignals("""{"total":3}""")).assertExactly(PatchSignals("""{"total":4}""")) }
    }

    @Test
    fun `an element patch is matched by its namespace, view transition, id and retry`() {
        val events =
            stream(
                PatchElements("<circle id=\"c\" r=\"1\"/>", namespace = ElementNamespace.SVG),
                PatchElements.remove("#gone", useViewTransition = true, viewTransitionSelector = "#list", eventId = "7", retry = 2.seconds),
            )
        events.assertPatchElements(namespace = ElementNamespace.SVG, containing = "circle")
        events.assertPatchElements(useViewTransition = true, viewTransitionSelector = "#list", eventId = "7", retry = 2.seconds)
        events.assertPatchElements(mode = ElementPatchMode.REMOVE, useViewTransition = true)
        assertFailsWith<AssertionError> { events.assertPatchElements(namespace = ElementNamespace.MATHML) }
        assertFailsWith<AssertionError> { events.assertPatchElements(namespace = ElementNamespace.SVG, useViewTransition = true) }
        assertFailsWith<AssertionError> { events.assertPatchElements(viewTransitionSelector = "#other") }
        assertFailsWith<AssertionError> { events.assertPatchElements(eventId = "8") }
        assertFailsWith<AssertionError> { events.assertPatchElements(retry = 3.seconds) }
        events.assertNoPatchElements(namespace = ElementNamespace.MATHML)
        assertFailsWith<AssertionError> { events.assertNoPatchElements(eventId = "7") }
        val failure = assertFailsWith<AssertionError> { events.assertPatchElements(eventId = "8", retry = 3.seconds) }
        assertTrue("event id 8, retry 3s" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `markup is compared as the wire carries it`() {
        stream(PatchElements("<p id=\"a\">one\r\ntwo</p>")).assertPatchElements(elements = "<p id=\"a\">one\r\ntwo</p>")
    }

    @Test
    fun `a fragment of markup is compared as the wire carries it`() {
        stream(PatchElements("<p id=\"a\">one\r\ntwo</p>")).assertPatchElements(containing = "one\r\ntwo")
    }

    @Test
    fun `signals are compared as the wire carries them`() {
        val signals = "{\r\n\"a\": 1\r\n}"
        stream(PatchSignals(signals)).assertPatchSignals(signals = signals)
        stream(PatchSignals(signals)).assertPatchSignals(containing = "{\r\n\"a\"")
    }

    // signals.ts getPath: each part of a path is an own key of what the part before it gave, an array's index too.
    @Test
    fun `a value in an array is reached by its index, as the client reaches it`() {
        val events = stream(PatchSignals("""{"list":["a",{"name":"b"},null]}"""))
        events.assertSignal("list.0", "a")
        events.assertSignal("list.1.name", "b")
        assertFailsWith<AssertionError> { events.assertNoSignal("list.0") }
        // A null in an array is no removal: getPath("list.2") is "" in the client.
        events.assertSignal("list.2", "")
        assertFailsWith<AssertionError> { events.assertNoSignal("list.2") }
        events.assertNoSignal("list.3")
        events.assertNoSignal("list.00")
        events.assertNoSignal("list.-1")
    }

    // signals.ts mergeInner: an index past the end extends the array, and null leaves an empty slot.
    // The client reads an empty slot, and a null it holds, as an empty string: that is what `$list[1]` gives and what `@post` sends.
    @Test
    fun `a patch onto an array extends it, and an empty slot reads as an empty string as it does in the client`() {
        val events =
            stream(
                PatchSignals("""{"list":["a","b","c"]}"""),
                PatchSignals("""{"list":{"5":"x"}}"""),
                PatchSignals("""{"list":{"1":null,"01":"never","name":"never"}}"""),
            )

        events.assertSignal("list", listOf("a", "", "c", "", "", "x"))
    }

    @Test
    fun `an index far past the end fails rather than fill memory`() {
        val events = stream(PatchSignals("""{"list":["a"]}"""), PatchSignals("""{"list":{"100000000":"x"}}"""))

        assertFailsWith<AssertionError> { events.assertSignal("list", listOf("a")) }
    }
}
