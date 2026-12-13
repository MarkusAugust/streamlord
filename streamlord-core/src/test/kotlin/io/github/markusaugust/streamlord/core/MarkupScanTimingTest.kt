package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.domain.Discard
import io.github.markusaugust.streamlord.core.domain.ElementsGuard
import io.github.markusaugust.streamlord.core.domain.walkMarkup
import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test

/**
 * The walks over markup grow with the markup: each of these took from seconds to the better part of
 * a minute when a step searched to the end of the string, or rescanned what came before, every time.
 */
class MarkupScanTimingTest {
    @Test
    fun `many comments are walked once`() {
        assertGrowsLinearly("the guard over comments", 1_500, { "<!--a-->".repeat(it) }) { ElementsGuard.check(it) }
        assertGrowsLinearly("the guard over comments closed by --!>", 1_500, { "<!--a--!>".repeat(it) }) { ElementsGuard.check(it) }
    }

    @Test
    fun `an svg patch over many svg elements is guarded in time`() {
        val svg = { n: Int -> "<svg>" + "<![CDATA[x]]><g></g>".repeat(n) + "</svg>" }
        assertGrowsLinearly("the guard over CDATA sections in an svg", 300, svg) { ElementsGuard.check(it) }
    }

    @OptIn(InternalStreamlordApi::class)
    @Test
    fun `template constructs that never close in many tags are walked in time that grows with the markup`() {
        for (opener in listOf("@get(", "#if(", "{{", "{%", "{#", "<%", "<#x")) {
            assertGrowsLinearly("tags with an unclosed $opener", 1_000, { "<div $opener data-bind=\"q\"></div>\n".repeat(it) }) {
                walkMarkup(it, Discard, templates = true)
            }
        }
    }

    @OptIn(InternalStreamlordApi::class)
    @Test
    fun `many elements left open are walked in time that grows with the markup`() {
        for (tag in listOf("div", "li", "dd", "h2")) {
            assertGrowsLinearly("<$tag> left open", 1_000, { "<$tag data-bind=\"q\">\n".repeat(it) }) { walkMarkup(it, Discard) }
        }
        assertGrowsLinearly(
            "<div> left open in a button in a p",
            1_000,
            { "<p><button>" + "<div>\n".repeat(it) },
        ) { walkMarkup(it, Discard) }
        assertGrowsLinearly("<li> left open in divs", 1_000, { "<ul>" + "<li><div>\n".repeat(it) }) { walkMarkup(it, Discard) }
    }
}
