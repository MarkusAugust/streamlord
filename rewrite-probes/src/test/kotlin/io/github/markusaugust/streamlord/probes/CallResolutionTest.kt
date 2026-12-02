package io.github.markusaugust.streamlord.probes

import kotlin.test.Test
import kotlin.test.assertEquals

/** What call-resolution.json says each call means against the function Kotlin calls, run. */
class CallResolutionTest {
    @Test
    fun `each call means the function Kotlin calls`() {
        val wrong = CALL_RESOLUTION.filter { it.said != it.ran }.map { "${it.ran}: ${it.source}" }
        assertEquals(emptyList(), wrong, "Kotlin calls another function than the table says")
    }
}
