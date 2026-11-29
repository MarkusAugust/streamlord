package io.github.markusaugust.streamlord.demo

import io.github.markusaugust.streamlord.core.port.driven.decode
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every signals class this service reads, read through the codec the service actually installs.
 *
 * This test exists because of a specific failure. The codec names its serializers so that the
 * service can be a native image; three classes were added with the demos and not named; the JVM
 * resolved them reflectively and said nothing; and the first sign of trouble was a container in
 * CI failing to decode a counter. The codec requires named serializers now, so a type that is
 * here, on a JVM, in a second, with the name of the class.
 *
 * A route with a new signals class belongs in this list. If that is forgotten, this fails.
 */
class SignalsTest {
    @Test
    fun `the search reads its signals`() {
        assertEquals(
            SearchSignals(query = "readSignals"),
            SIGNALS.decode("""{"query":"readSignals","total":0}"""),
        )
    }

    @Test
    fun `the counter reads its signals`() {
        assertEquals(
            CounterSignals(running = true, count = 17),
            SIGNALS.decode("""{"running":true,"count":17,"query":""}"""),
        )
    }

    @Test
    fun `the form reads its signals`() {
        assertEquals(
            MusterSignals(banner = "Oxen Vow", swords = "120"),
            SIGNALS.decode("""{"banner":"Oxen Vow","swords":"120","mustered":false}"""),
        )
    }

    @Test
    fun `the gallery reads its signals`() {
        assertEquals(
            ModeSignals(mode = "remove"),
            SIGNALS.decode("""{"mode":"remove","lastMode":"inner"}"""),
        )
    }

    @Test
    fun `the feed reads its signals`() {
        assertEquals(
            FeedSignals(heads = 13, wire = true),
            SIGNALS.decode("""{"heads":13,"wire":true,"query":""}"""),
        )
    }

    @Test
    fun `the assertion reads its signals`() {
        assertEquals(
            AssertSignals(broken = true),
            SIGNALS.decode("""{"broken":true,"heads":13,"tool":"test"}"""),
        )
    }

    @Test
    fun `the caching table reads its signals`() {
        assertEquals(TableSignals(page = "2", sort = "who"), SIGNALS.decode("""{"page":"2","sort":"who"}"""))
    }

    @Test
    fun `the caching log reads its signals`() {
        assertEquals(
            OrdersSignals(visitor = "0123456789abcdef", wire = true),
            SIGNALS.decode("""{"visitor":"0123456789abcdef","wire":true}"""),
        )
    }

    @Test
    fun `the judge reads its signals`() {
        assertEquals(
            JudgeSignals(source = "<div></div>"),
            SIGNALS.decode("""{"source":"<div></div>","heads":13}"""),
        )
    }

    @Test
    fun `the Run buttons read their signals`() {
        assertEquals(
            RunSignals(run = mapOf("escape" to buildJsonObject { put("name", "<b>Merigall</b>") })),
            SIGNALS.decode("""{"run":{"escape":{"name":"<b>Merigall</b>"}}}"""),
        )
    }
}
