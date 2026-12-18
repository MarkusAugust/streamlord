package no.sobernetics.streamlord.core

import no.sobernetics.streamlord.core.domain.Discard
import no.sobernetics.streamlord.core.domain.ElementsGuard
import no.sobernetics.streamlord.core.domain.TreeBuilder
import no.sobernetics.streamlord.core.domain.walkMarkup
import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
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
    fun `where the browser's tree puts each element is found in time that grows with the markup`() {
        val shapes =
            mapOf(
                "<div> left open" to { n: Int -> "<div data-bind=\"q\">\n".repeat(n) },
                "<li> in a <span> left open" to { n: Int -> "<span><li></li>\n".repeat(n) },
                "<div> left open in a button in a p" to { n: Int -> "<p><button>" + "<div>\n".repeat(n) },
                "<b> left open, then text" to { n: Int -> "<b>x".repeat(n) },
                "<b> closed past a <div>" to { n: Int -> "<b><div>x</b>".repeat(n) },
                "<a> in an <a>" to { n: Int -> "<a>x".repeat(n) },
                "<i> left open, then </span>" to { n: Int -> "<span><div>" + "<i>".repeat(n) + "</span>".repeat(n) },
                "tables left open" to { n: Int -> "<div><table><tr><td>x\n".repeat(n) },
                "<div> in a table" to { n: Int -> "<table>" + "<div>x".repeat(n) },
                "</table> after many <div>" to { n: Int -> "<div>".repeat(n) + "<table></table>".repeat(n) },
                "<select> after many <div>" to { n: Int -> "<div>".repeat(n) + "<select></select>".repeat(n) },
                "<td> after many <div>" to { n: Int -> "<table><tr><td>" + "<div>".repeat(n) + "<td>".repeat(n) },
                "<dd> after many <div>" to { n: Int -> "<dl>" + "<div>".repeat(n) + "<dd>".repeat(n) },
                "</p> after many <span>" to { n: Int -> "<p>" + "<span>".repeat(n) + "</p>".repeat(n) },
                "</x> after many <span>" to { n: Int -> "<span>".repeat(n) + "</x>".repeat(n) },
                "a formatting element closed past many <span>" to { n: Int -> "<b>" + "<span>".repeat(n) + "<div></b>" },
                "a formatting element closed past many formatting elements and blocks" to
                    { n: Int -> "<b>" + "<i><div>".repeat(n) + "</b>".repeat(n) },
                "</x> in an svg after many <g>" to { n: Int -> "<svg>" + "<g>".repeat(n) + "</x>".repeat(n) },
                "formatting elements with attributes of their own" to { n: Int -> (0 until n).joinToString("") { "<b id=$it>" } },
                "</i> after formatting elements with attributes of their own" to
                    { n: Int -> (0 until n).joinToString("") { "<b id=$it>" } + "</i>".repeat(n) },
                "one tag with many attributes" to { n: Int -> "<div " + (0 until n).joinToString(" ") { "a$it" } + ">" },
            )
        for ((name, markup) in shapes) {
            assertGrowsLinearly(name, 1_000, markup) { walkMarkup(it, Discard, parents = true) }
        }
    }

    @Test
    fun `markup is told from a patch in time that grows with it`() {
        assertGrowsLinearly("<svg> that never closes", 1_000, { "<svg>".repeat(it) }) { TreeBuilder.readsAsPage(it) }
        assertGrowsLinearly("<svg x that never closes", 1_000, { "<svg x".repeat(it) }) { TreeBuilder.readsAsPage(it) }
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

    // Each engine's reading of its code, strings and blocks, that close and that never do (#517).
    @OptIn(InternalStreamlordApi::class)
    @Test
    fun `the file's engine's comments are found in time that grows with the markup`() {
        val lines =
            listOf(
                "@*" to "@{ var s = \"@*\"; } <p>@* x *@</p>\n",
                "@*" to "@if (a) { <div><p>@x.y(\"z\") \"@* x\n",
                "@*" to "@{ <p>\"x</p> // @(\"a\n",
                "{{--" to "@verbatim {{-- x\n",
                "{{--" to "@php \$x = \"{{--\"; @endphp {{-- x --}}\n",
                "#*" to "#set(\$s = \"#*\") \$a.b(\"x\") #[[ #* ]]# ## #*\n",
                "#*" to "\$a.b(\"#* x\n",
                "{{/*" to "{{ \"{{/*\" }} {{/* x */}}\n",
                "{{/*" to "{{ \"x }}\n",
            )
        for ((opener, line) in lines) {
            assertGrowsLinearly(line.trim(), 1_000, { line.repeat(it) }) {
                walkMarkup(it, Discard, templates = true, comments = setOf(opener))
            }
        }
    }
}
