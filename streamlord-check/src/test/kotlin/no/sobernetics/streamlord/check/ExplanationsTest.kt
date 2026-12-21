package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.analysis.IssueCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `explain` has for each code: the entry of the page of editor messages, which the jar carries, with a wrong and a right form. */
class ExplanationsTest {
    /** Hints for what is right where the page has Datastar Pro: their form is the one that needs the bundle, and nothing is wrong in it. */
    private val needsPro = setOf("pro-action", "pro-attribute")

    @Test
    fun `every code is explained with a wrong and a right form`() {
        for (code in needsPro) assertEquals(true, Explanations.of(code)?.contains("<!-- needs the Pro bundle -->"), code)
        val without =
            IssueCode.entries.map { it.id }.filter { it !in needsPro }.filter { code ->
                val text = Explanations.of(code)
                text == null || listOf("// wrong", "<!-- wrong -->").none { it in text } ||
                    listOf("// right", "<!-- right -->").none { it in text }
            }
        assertEquals(emptyList(), without, "codes whose entry in docs/src/content/docs/messages.md has no wrong and right form")
    }

    @Test
    fun `an entry ends where the next begins`() {
        val text = Explanations.of("kotlin-interpolation")!!
        assertEquals(false, "### " in text || "unsafe-interpolation`" in text.lines().first(), text)
        assertEquals("kotlin-interpolation", text.lines().first())
    }
}
