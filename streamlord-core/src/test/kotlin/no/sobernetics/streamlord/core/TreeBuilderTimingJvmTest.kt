package no.sobernetics.streamlord.core

import no.sobernetics.streamlord.core.domain.Discard
import no.sobernetics.streamlord.core.domain.walkMarkup
import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test

/**
 * The numbers that keep the stack of open elements and the list of active formatting elements in order, where the
 * adoption agency puts copies in at one place again and again (#550). Each shape makes many elements of each tag, so
 * these run on the JVM alone, at sizes its test heap holds; the square they took showed only past some 80,000 tags.
 */
@OptIn(InternalStreamlordApi::class)
class TreeBuilderTimingJvmTest {
    @Test
    fun `copies of two formatting elements carried past the same blocks in turn are put in order in time that grows with the markup`() {
        assertGrowsLinearly("copies of two formatting elements carried past the same blocks in turn", 500, { n ->
            (0 until n).joinToString("") { "<b id=$it><i id=$it>" } + "<div>".repeat(9) + "</b></i>" + "</b></b></i></i>".repeat(n - 1)
        }) { walkMarkup(it, Discard, parents = true) }
    }

    @Test
    fun `a formatting element carried past many blocks before many others is put in order in time that grows with the markup`() {
        assertGrowsLinearly("a formatting element carried past many blocks before many others", 2_000, { n ->
            "<b>" + "<div>".repeat(n) + (0 until n).joinToString("") { "<i id=$it>" } + "</b>".repeat(n)
        }) { walkMarkup(it, Discard, parents = true) }
    }
}
