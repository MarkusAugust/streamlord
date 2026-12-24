package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The replay of the Stream Inspector, which both editors show: the store after each event, and the steps between them. */
class SignalHistoryTest {
    private fun patch(
        signals: String,
        onlyIfMissing: String? = null,
    ) = DatastarFrame(
        "datastar-patch-signals",
        null,
        null,
        listOfNotNull(
            "signals" to signals,
            onlyIfMissing?.let {
                "onlyIfMissing" to it
            },
        ).toMap(),
        "",
        0L,
    )

    private val elements = DatastarFrame("datastar-patch-elements", null, null, mapOf("elements" to "<p>x</p>"), "", 0L)

    private fun SignalHistory.json() = store.toJson()

    @Test
    fun `the store at each event is the events up to it, folded as the client folds them`() {
        val h = SignalHistory()
        h.add(patch("""{"a":1,"user":{"name":"x","age":3}}"""))
        h.add(elements)
        // A null removes a key, as JSON merge patch has it; onlyIfMissing keeps what is there.
        h.add(patch("""{"user":{"age":null},"b":2}"""))
        h.add(patch("""{"a":9,"c":3}""", "true"))
        assertEquals(4, h.newest)
        assertEquals(
            listOf(
                """{"a":1,"user":{"name":"x","age":3}}""",
                """{"a":1,"user":{"name":"x","age":3}}""",
                """{"a":1,"user":{"name":"x"},"b":2}""",
                """{"a":1,"user":{"name":"x"},"b":2,"c":3}""",
            ),
            (1..4).map { h.storeAt(it).toJson() },
        )
        assertEquals(h.storeAt(4), h.current)
    }

    @Test
    fun `back steps from live to the newest event and on to the oldest, forward goes back to live`() {
        val h = SignalHistory()
        assertFalse(h.canBack, "no event to step back to")
        h.add(patch("""{"n":1}"""))
        h.add(patch("""{"n":2}"""))
        h.add(patch("""{"n":3}"""))
        assertTrue(h.isLive)
        assertEquals("Live", h.label)
        assertFalse(h.canForward)
        h.back()
        assertEquals(3, h.at)
        assertEquals("""{"n":3}""", h.json())
        assertEquals("At event #3, the newest", h.label)
        h.back()
        h.back()
        assertEquals(1, h.at)
        assertEquals("""{"n":1}""", h.json())
        assertEquals("At event #1, 2 newer", h.label)
        assertFalse(h.canBack)
        h.back()
        assertEquals(1, h.at, "the oldest is as far back as it goes")
        assertTrue(h.canForward)
        h.forward()
        assertEquals("At event #2, 1 newer", h.label)
        h.forward()
        h.forward()
        assertTrue(h.isLive)
        assertNull(h.at)
        assertFalse(h.canForward)
        h.back()
        h.back()
        h.toLive()
        assertTrue(h.isLive)
        assertEquals("""{"n":3}""", h.json())
    }

    // An event that arrives while an earlier one is shown is kept, and said, and the store shown stays.
    @Test
    fun `a new event while stepped back leaves the store shown where it is, and says it is newer`() {
        val h = SignalHistory()
        h.add(patch("""{"n":1}"""))
        h.add(patch("""{"n":2}"""))
        h.back()
        h.back()
        h.add(patch("""{"n":3}"""))
        h.add(elements)
        assertEquals(1, h.at)
        assertEquals("""{"n":1}""", h.json())
        assertEquals("At event #1, 3 newer", h.label)
        assertEquals("""{"n":3}""", h.current.toJson())
        h.toLive()
        assertEquals("""{"n":3}""", h.json())
    }

    @Test
    fun `reset empties the store now and leaves the events before it as they were`() {
        val h = SignalHistory()
        h.add(patch("""{"a":1}"""))
        h.back()
        h.reset()
        assertTrue(h.isLive, "the store reset is the one shown")
        assertEquals("{}", h.json())
        h.add(patch("""{"b":2}"""))
        assertEquals("""{"b":2}""", h.json())
        assertEquals("""{"a":1}""", h.storeAt(1).toJson())
    }

    // Clear empties the event list, and the numbers start again with it; the store stays as it is.
    @Test
    fun `clear forgets the events and keeps the store`() {
        val h = SignalHistory()
        h.add(patch("""{"a":1}"""))
        h.add(patch("""{"b":2}"""))
        h.back()
        h.clear()
        assertTrue(h.isLive)
        assertEquals(0, h.newest)
        assertFalse(h.canBack)
        assertEquals("""{"a":1,"b":2}""", h.json())
        h.add(patch("""{"c":3}"""))
        assertEquals(1, h.newest)
        h.back()
        assertEquals("""{"a":1,"b":2,"c":3}""", h.json())
    }

    // As many as the event list keeps: an older event is no longer there to step back to.
    @Test
    fun `it keeps the newest events up to its limit, and an older one shown moves to the oldest kept`() {
        val h = SignalHistory(limit = 3)
        h.add(patch("""{"n":1}"""))
        h.back()
        for (n in 2..5) h.add(patch("""{"n":$n}"""))
        assertEquals(3, h.oldest)
        assertEquals(5, h.newest)
        assertEquals(3, h.at)
        assertEquals("""{"n":3}""", h.json())
        assertFalse(h.canBack)
        assertEquals(500, SignalHistory().limit)
    }

    // A patch the client throws on, or that Streamlord refuses, keeps the keys before it, live and in replay.
    @Test
    fun `a patch that fails partway is kept as the client keeps it, and said once, as it arrives`() {
        val h = SignalHistory()
        h.add(patch("""{"a":[1,2]}"""))
        val said = h.add(patch("""{"b":1,"a":{"0":7,"length":-1},"c":2}"""))
        assertTrue(said.orEmpty().startsWith("The signal store cannot take this patch: "), said)
        assertNull(h.add(patch("""{"d":3}""")))
        assertNull(h.add(patch("not json")), "a patch that is no JSON is shown raw in its frame")
        assertEquals("""{"a":[7,2],"b":1}""", h.storeAt(2).toJson())
        assertEquals("""{"a":[7,2],"b":1,"d":3}""", h.storeAt(4).toJson())
        assertEquals(JsonObject.EMPTY, SignalHistory().store)
    }
}
