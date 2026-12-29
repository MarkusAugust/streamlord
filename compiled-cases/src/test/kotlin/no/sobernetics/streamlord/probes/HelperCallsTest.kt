package no.sobernetics.streamlord.probes

import kotlin.test.Test
import kotlin.test.assertEquals

/** What helper-calls.json says each call reaches against the function Kotlin calls, run. */
class HelperCallsTest {
    @Test
    fun `each call reaches the function Kotlin calls`() {
        val wrong = HELPER_CALLS.filter { it.said != it.called }.map { "${it.called}: ${it.source}" }
        assertEquals(emptyList(), wrong, "Kotlin calls another function than the table says")
    }
}
