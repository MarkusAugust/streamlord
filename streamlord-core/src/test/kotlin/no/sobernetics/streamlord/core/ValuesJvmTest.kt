package no.sobernetics.streamlord.core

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
import kotlin.test.assertFailsWith

/**
 * A value checks the copy it keeps, not the map or list it was given, which another thread can
 * change between the two. JVM only: the collections below count passes the way the JVM's copy
 * makes them.
 */
class ValuesJvmTest {
    @Test
    fun `an event checks the attributes it keeps`() {
        assertFailsWith<DatastarEventValidationException> { ExecuteScript("go()", attributes = badOnFirstPass()) }
    }

    @Test
    fun `a response checks the attributes it keeps`() {
        assertFailsWith<DatastarEventValidationException> { ScriptResponse("go()", badOnFirstPass()) }
    }

    @Test
    fun `a frame checks the lines it keeps`() {
        val lines =
            object : AbstractList<String>() {
                var passes = 0
                val bad = listOf("a", "b\nevent: forged")
                val clean = listOf("a", "b")
                override val size = 2

                override fun get(index: Int) = clean[index]

                override fun iterator(): Iterator<String> = (if (passes++ == 0) bad else clean).iterator()
            }
        assertFailsWith<DatastarEventValidationException> { SseFrame("e", dataLines = lines) }
    }

    // Plain classes, no data classes: a field added in a minor release then changes no copy and no componentN that
    // code built against the last one calls. JVM only: it asks the class files.
    @Test
    fun `no value carries a copy or a componentN`() {
        val values =
            listOf(
                PatchElements::class,
                PatchSignals::class,
                ExecuteScript::class,
                ElementsResponse::class,
                SignalsResponse::class,
                ScriptResponse::class,
                SseFrame::class,
                SseMessage::class,
                JsonString::class,
                JsonNumber::class,
                JsonBoolean::class,
            )
        val generated =
            values.flatMap { type ->
                val made = type.java.methods.filter { it.name == "copy" || it.name.startsWith("component") }
                made.map { "${type.simpleName}.${it.name}" }
            }
        assertEquals(emptyList(), generated)
    }

    /** A map whose first pass, the copy, holds an attribute name no tag can carry, and whose later passes do not. */
    private fun badOnFirstPass(): Map<String, String> =
        object : AbstractMap<String, String>() {
            var passes = 0
            val bad = mapOf("type" to "module", "onerror=alert(1) x" to "y").entries
            val clean = mapOf("type" to "module", "id" to "y").entries
            override val entries: Set<Map.Entry<String, String>> =
                object : AbstractSet<Map.Entry<String, String>>() {
                    override val size = 2

                    override fun iterator(): Iterator<Map.Entry<String, String>> = (if (passes++ == 0) bad else clean).iterator()
                }
        }
}
