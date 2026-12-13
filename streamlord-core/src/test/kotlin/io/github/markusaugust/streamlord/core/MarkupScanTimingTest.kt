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
        for (opener in listOf("@get(", "#if(", "{{", "{%", "{#", "<%", "<?", "\${", "[#", "{*", "@*", "#*")) {
            assertGrowsLinearly("tags with an unclosed $opener", 1_000, { "<div $opener data-bind=\"q\"></div>\n".repeat(it) }) {
                walkMarkup(it, Discard, templates = true)
            }
        }
    }

    @OptIn(InternalStreamlordApi::class)
    @Test
    fun `many elements left open are walked in time that grows with the markup`() {
        val shapes =
            mapOf(
                "<div> left open" to "<div data-bind=\"q\">\n",
                "<li> in a <span> left open" to "<span><li></li>\n",
                "<dd> in a <span> left open" to "<span><dd></dd>\n",
            )
        for ((name, line) in shapes) assertGrowsLinearly(name, 1_000, { line.repeat(it) }) { walkMarkup(it, Discard) }
        assertGrowsLinearly("<div> left open in a button in a p", 1_000, { "<p><button>" + "<div>\n".repeat(it) }) {
            walkMarkup(it, Discard)
        }
    }

    @OptIn(InternalStreamlordApi::class)
    @Test
    fun `end tags a special element blocks, over many elements left open, are walked in time that grows with the markup`() {
        assertGrowsLinearly("</span> blocked by a <div>", 1_000, { "<span><div>" + "<i>".repeat(it) + "</span>".repeat(it) }) {
            walkMarkup(it, Discard)
        }
        assertGrowsLinearly(
            "</span> in an <svg> blocked by a <div>",
            1_000,
            { "<span><div><svg>" + "<g>".repeat(it) + "</span>".repeat(it) },
        ) {
            walkMarkup(it, Discard)
        }
    }

    @OptIn(InternalStreamlordApi::class)
    @Test
    fun `template comments that never close in text are walked in time that grows with the markup`() {
        val lines =
            listOf(
                "<p>{{#if x}}y{{/if}}</p>\n",
                "<p>{# x</p>\n",
                "<p>{{! x</p>\n",
                "<p>@* x</p>\n",
                "<p>#* x</p>\n",
                "<p>{* x</p>\n",
                "<p>{{/* x</p>\n",
                "<p>{{-- x</p>\n",
                "<p><%# x</p>\n",
                "<p>{{ x</p>\n",
                "<p>\${ x</p>\n",
                "<p>{{ \"<textarea>\" }}</p>\n",
                "<p>@* <!-- *@</p>\n",
                // One line, as a minified page is: what is searched to the line's end is searched once.
                "<p>{{ \"<title>\" }}</p>",
            )
        for (line in lines) {
            assertGrowsLinearly(line.trim(), 1_000, { line.repeat(it) }) { walkMarkup(it, Discard, templates = true) }
        }
    }
}
