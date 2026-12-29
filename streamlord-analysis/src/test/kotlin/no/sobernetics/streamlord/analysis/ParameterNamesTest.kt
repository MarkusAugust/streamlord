package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The promised calls by the names of their parameters, which a call may write and 1.x keeps: the text
 * an issue is found in is `source` in each.
 */
class ParameterNamesTest {
    @Test
    fun `the text is named source where it is read and where an issue is written out`() {
        val html = """<div data-on:click=""></div>"""
        val issue = Analyzer().analyzeHtml(source = html, prefix = "data-").first()

        assertTrue(issue.format(file = "a.html", source = html).startsWith("a.html:1:"))
        assertEquals(emptyList(), Analyzer().analyzeKotlin(source = "val x = 1", prefix = "data-"))
    }
}
