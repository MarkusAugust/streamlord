package no.sobernetics.streamlord.core

import no.sobernetics.streamlord.core.domain.MarkupVisitor
import no.sobernetics.streamlord.core.domain.TreeBuilder
import no.sobernetics.streamlord.core.domain.walkMarkup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Where the walk says the browser's tree puts each element (#411). Each tag is named by its `id`, and each answer is
 * the one Brave 159's DOMParser gives, which is parse5's but for a select and a CDATA section at an integration point,
 * where parse5 8.1.1 reads markup as the standard did before; treeBuilder.test.ts in the VS Code tests holds the
 * analysis to parse5 over generated markup.
 */
@OptIn(InternalStreamlordApi::class)
class TreeBuilderTest {
    // Each tag with an id, by its id, to the id of the nearest element with one it stands in, or "-" for none; where
    // its copies stand after a "+", and where what stands in a copy stands as the id and a "'".
    private fun tree(html: String): Map<String, String> {
        val ids = HashMap<Int, String>()
        val placed = HashMap<Pair<Int, Int>, Pair<Int, Int>>()
        var id: String? = null
        walkMarkup(
            html,
            object : MarkupVisitor {
                override fun attribute(
                    tag: String,
                    name: String,
                    nameStart: Int,
                    valueStart: Int,
                    valueEnd: Int,
                    quoted: Boolean,
                ) {
                    if (name == "id") id = html.substring(valueStart, valueEnd)
                }

                override fun startTag(
                    name: String,
                    start: Int,
                    end: Int,
                    selfClosing: Boolean,
                    rawText: Boolean,
                ) {
                    id?.let { ids[start] = it }
                    id = null
                }

                override fun parent(
                    start: Int,
                    copy: Int,
                    parent: Int,
                    parentCopy: Int,
                ) {
                    placed[start to copy] = parent to parentCopy
                }
            },
            parents = true,
        )

        fun named(element: Pair<Int, Int>): String {
            var at = element
            while (at.first >= 0 && at.first !in ids) at = placed.getValue(at)
            return if (at.first < 0) "-" else ids.getValue(at.first) + "'".repeat(at.second)
        }
        return ids.entries.sortedBy { it.key }.associate { (start, name) ->
            name to
                generateSequence(
                    0,
                ) { it + 1 }.takeWhile { (start to it) in placed }.joinToString("+") { named(placed.getValue(start to it)) }
        }
    }

    // The tree as the walk reports it, each element and copy by its tag's name and `#id`, as `name(children)` with the
    // children sorted, since the reports carry no order among them; the form the expected trees were printed in from
    // parse5. A tag the tree builder drops is reported where it would have stood, so it shows here as an element.
    private fun elements(html: String): String {
        val names = HashMap<Int, String>()
        val children = HashMap<Pair<Int, Int>, MutableList<Pair<Int, Int>>>()
        var id: String? = null
        walkMarkup(
            html,
            object : MarkupVisitor {
                override fun attribute(
                    tag: String,
                    name: String,
                    nameStart: Int,
                    valueStart: Int,
                    valueEnd: Int,
                    quoted: Boolean,
                ) {
                    if (name == "id") id = html.substring(valueStart, valueEnd)
                }

                override fun startTag(
                    name: String,
                    start: Int,
                    end: Int,
                    selfClosing: Boolean,
                    rawText: Boolean,
                ) {
                    names[start] = name + (id?.let { "#$it" } ?: "")
                    id = null
                }

                override fun parent(
                    start: Int,
                    copy: Int,
                    parent: Int,
                    parentCopy: Int,
                ) {
                    children.getOrPut(parent to parentCopy) { ArrayList() } += start to copy
                }
            },
            parents = true,
        )

        fun inside(element: Pair<Int, Int>): String =
            children[element]
                ?.map { names.getValue(it.first) + inside(it).let { s -> if (s.isEmpty()) s else "($s)" } }
                ?.sorted()
                ?.joinToString(",") ?: ""
        return inside(-1 to 0)
    }

    // The ids of the tags the walk reports the browser's tree holds no element of, and gives the attributes of to none.
    private fun dropped(html: String): String {
        val ids = HashMap<Int, String>()
        val out = ArrayList<String>()
        var id: String? = null
        walkMarkup(
            html,
            object : MarkupVisitor {
                override fun attribute(
                    tag: String,
                    name: String,
                    nameStart: Int,
                    valueStart: Int,
                    valueEnd: Int,
                    quoted: Boolean,
                ) {
                    if (name == "id") id = html.substring(valueStart, valueEnd)
                }

                override fun startTag(
                    name: String,
                    start: Int,
                    end: Int,
                    selfClosing: Boolean,
                    rawText: Boolean,
                ) {
                    id?.let { ids[start] = it }
                    id = null
                }

                override fun dropped(start: Int) {
                    out += ids[start] ?: "?"
                }
            },
            parents = true,
        )
        return out.sorted().joinToString(",")
    }

    @Test
    fun `what a table cannot hold stands before it, and what a cell holds stands in the cell`() {
        assertEquals(mapOf("t" to "-", "d" to "-"), tree("""<table id=t><div id=d></div></table>"""))
        assertEquals(mapOf("s" to "-", "t" to "s", "d" to "s"), tree("""<section id=s><table id=t><tr><div id=d>"""))
        assertEquals(mapOf("t" to "-", "c" to "t", "d" to "c"), tree("""<table id=t><tr><td id=c><div id=d>"""))
        assertEquals(mapOf("t" to "-", "i" to "t"), tree("""<table id=t><input type=hidden id=i></table>"""))
        assertEquals(mapOf("t" to "-", "i" to "-"), tree("""<table id=t><input type=" hidden" id=i></table>"""))
    }

    @Test
    fun `a form in a table holds nothing, and a second form is none`() {
        assertEquals(mapOf("t" to "-", "f" to "t", "d" to "-"), tree("""<table id=t><form id=f><div id=d>"""))
        assertEquals(mapOf("a" to "-", "b" to "a", "d" to "a"), tree("""<!DOCTYPE html><form id=a><form id=b><div id=d></body>"""))
    }

    @Test
    fun `an end tag of a form closes the form alone`() {
        assertEquals(mapOf("f" to "-", "s" to "f", "d" to "s"), tree("""<!DOCTYPE html><form id=f><span id=s></form><div id=d></body>"""))
    }

    @Test
    fun `a template bounds the form an end tag closes`() {
        assertEquals(
            mapOf("f" to "-", "t" to "f", "d" to "f"),
            tree("""<!DOCTYPE html><form id=f><template id=t></form></template><div id=d></body>"""),
        )
    }

    @Test
    fun `a block closes the paragraph it stands in`() {
        assertEquals(mapOf("p" to "-", "f" to "-", "d" to "-"), tree("""<p id=p>x<form id=f>y</form><div id=d>"""))
    }

    @Test
    fun `a formatting element left open is opened again as a copy, and what follows stands in the copy`() {
        assertEquals(mapOf("p" to "-", "b" to "p+-", "d" to "b'"), tree("""<p id=p><b id=b></p><span id=d>"""))
        // A block opens no copy.
        assertEquals(mapOf("p" to "-", "b" to "p", "d" to "-"), tree("""<p id=p><b id=b></p><div id=d>"""))
    }

    @Test
    fun `a patch that opens with a row keeps it, one that opens with anything else drops it where it stands`() {
        assertEquals(mapOf("r" to "-", "c" to "r"), tree("""<tr id=r><td id=c>"""))
        assertEquals(mapOf("p" to "-", "r" to "-", "d" to "-"), tree("""<p id=p></p><tr id=r><div id=d>"""))
    }

    @Test
    fun `a tag the tree builder drops is reported as dropped, and one whose attributes go to the page's own element is not`() {
        // A table part outside a table, in a patch and on a page; a patch that opens with one keeps it.
        assertEquals(
            "c,d,g,h,k,r,t",
            dropped("<p id=p>x</p><tr id=r><td id=d><caption id=c><col id=k><colgroup id=g><tbody id=t><th id=h>"),
        )
        assertEquals("d", dropped("<!DOCTYPE html><body><td id=d></body>"))
        assertEquals("", dropped("<tr id=r><td id=d>"))
        // A second form on a page, a second head, a frame outside a frameset.
        assertEquals("b", dropped("<!DOCTYPE html><form id=a><form id=b></body>"))
        assertEquals("x", dropped("<!DOCTYPE html><head id=a></head><head id=x></body>"))
        assertEquals("a", dropped("<div id=d><frame id=a>"))
        // What a frameset takes out with the body.
        assertEquals("p", dropped("<p id=p><frameset id=f></frameset></html>"))
        // A second <html> or <body> gives its attributes to the page's own; in a patch a template stands on the stack.
        assertEquals("", dropped("<!DOCTYPE html><body id=o><html id=h><body id=b></body>"))
        assertEquals("b,h,x", dropped("<div id=d><body id=b><html id=h><head id=x>"))
        // What a selectedcontent held of its own, where the copy of the selected option takes its place.
        val after =
            "<select id=s><option id=o><b id=b>x</b></option>" +
                "<button id=t><selectedcontent id=c><i id=i>y</i></selectedcontent></button></select>"
        assertEquals("i", dropped(after))
        assertEquals("", dropped("<!DOCTYPE html><body>$after</body>"))
    }

    @Test
    fun `a tag the markup ends inside reads on into the end of Datastar's template, and on a page is dropped`() {
        // In a patch the tokenizer reads `</template></body>` next. Cut in its name, a <td> takes the `<` into it and is
        // a td< to the browser, which it keeps; cut anywhere else but a quoted value, it is a <td>, which it drops.
        assertEquals("", dropped("<p id=p>x</p><td"))
        assertEquals("d", dropped("<p id=p>x</p><td id=d "))
        assertEquals("d", dropped("<p id=p>x</p><td id=\"d\"/"))
        // Cut in a quoted value, the tag never ends.
        assertEquals("d", dropped("<div id=d title=\"x"))
        assertEquals("d", dropped("<div id=d title='x"))
        assertEquals("", dropped("<div id=d title=x"))
        // On a page the end of the file comes in the tag.
        assertEquals("d", dropped("<!DOCTYPE html><body></body><div id=d"))
        // An end tag cut after its name is an end tag in a patch, here one that runs the adoption agency.
        assertEquals("a#a,div#d(a#a)", elements("<a id=a><div id=d>x</a "))
        assertEquals("a#a(div#d)", elements("<a id=a><div id=d>x</a"))
        assertEquals("body(a#a(div#d))", elements("<!DOCTYPE html><body></body><a id=a><div id=d>x</a "))
    }

    @Test
    fun `an end tag of a template a patch did not open ends Datastar's, and what follows is no element of the patch`() {
        // Datastar takes the content of the template it parses the patch in; what follows the end goes into the body.
        assertEquals("b,c", dropped("<div id=a></div></template><div id=b><span id=c></span></div>"))
        assertEquals("a,d,u", dropped("</template><template id=u><div id=a></div></template><div id=d>"))
        // It ends the template from wherever the patch stands: in an element, a table, an svg or a math.
        assertEquals("s", dropped("<div id=d><p id=p></template><span id=s>"))
        assertEquals("x", dropped("<table id=t><tr id=r><td id=c></template><div id=x>"))
        assertEquals("c", dropped("<table id=t><tr id=r></template><td id=c>"))
        assertEquals("c", dropped("<svg id=v><g id=g></template><circle id=c>"))
        assertEquals("b", dropped("<math id=m><mi id=i></template><b id=b>"))
        // A formatting element left open is not opened again after it.
        assertEquals("i", dropped("<b id=b></template><i id=i>"))
        // One that ends a template the patch opened ends that one alone.
        assertEquals("c", dropped("<template id=t><div id=a></div></template><div id=b></div></template><div id=c>"))
        // In raw text it is text.
        assertEquals("", dropped("<textarea id=x></template></textarea><div id=d>"))
        assertEquals("", dropped("<script id=x>\"</template>\"</script><div id=d>"))
        // On a page no template is open, so it is ignored.
        assertEquals("", dropped("<!DOCTYPE html><body><div id=a></div></template><div id=b></div></body>"))
        assertEquals("", dropped("<!DOCTYPE html><body><template id=t></template></template><div id=b></div></body>"))
    }

    // Where each end tag starts that the walk reports as the end of the template Datastar parses a patch in.
    private fun patchEnds(
        html: String,
        parents: Boolean = true,
    ): List<Int> {
        val out = ArrayList<Int>()
        walkMarkup(
            html,
            object : MarkupVisitor {
                override fun attribute(
                    tag: String,
                    name: String,
                    nameStart: Int,
                    valueStart: Int,
                    valueEnd: Int,
                    quoted: Boolean,
                ) = Unit

                override fun patchEnded(start: Int) {
                    out += start
                }
            },
            parents = parents,
        )
        return out
    }

    @Test
    fun `the end tag that ends Datastar's template is reported where it starts, the first alone`() {
        fun first(html: String) = listOf(html.indexOf("</template"))

        fun last(html: String) = listOf(html.lastIndexOf("</template"))
        for (html in listOf(
            "<div id=a></div></template><div id=b>",
            "</template>",
            "<div><p></template><span>",
            "<table><tr><td></template><div>",
            "<table><tr></template><td>",
            "<svg><g></template><circle>",
            "<math><mi></template><b>",
            // Cut after its name, it ends at the `</template>` Datastar closes the patch with.
            "<div></template ",
        )) {
            assertEquals(first(html), patchEnds(html), html)
        }
        // A second ends nothing: the body has no template open.
        assertEquals(first("</template></template>"), patchEnds("</template></template>"))
        // One that ends a template the patch opened is none; the next is.
        assertEquals(last("<template><p></p></template></template>"), patchEnds("<template><p></p></template></template>"))
        assertEquals(emptyList(), patchEnds("<template><p></p></template><div></div>"))
        // In raw text it is text, and on a page no template is open.
        assertEquals(emptyList(), patchEnds("<textarea></template></textarea><div>"))
        assertEquals(emptyList(), patchEnds("<script>\"</template>\"</script><div>"))
        assertEquals(emptyList(), patchEnds("<!DOCTYPE html><body></template><div></div></body>"))
        assertEquals(emptyList(), patchEnds("<!DOCTYPE html><body><template></template></template></body>"))
        // Only a walk asked for the tree reports it.
        assertEquals(emptyList(), patchEnds("</template>", parents = false))
    }

    @Test
    fun `a select after the end of Datastar's template is none of the patch's, nor is a copy it shows`() {
        val select =
            "<select id=s><button id=t><selectedcontent id=c></selectedcontent></button>" +
                "<option id=o><b id=b>x</b></option></select>"
        assertEquals("o+c", tree(select)["b"])
        assertEquals("b,c,o,s,t", dropped("<div id=a></div></template>$select"))
        assertEquals("-", tree("<div id=a></div></template>$select")["b"])
    }

    // Where parse5 8.1.1 reads the standard of 18 December 2026 otherwise; Chromium 161 and WebKit 26.4 build these trees.
    @Test
    fun `an end tag of a table body in a row closes the row only where both the body and a row are in table scope`() {
        // In a patch no <tbody> is open, so the </tbody> is ignored and what follows stays where the row put it.
        assertEquals("h1#h(ul#u(div#d,p#p)),tr#r", elements("<tr id=r><h1 id=h><ul id=u></tbody><p id=p><div id=d>"))
        assertEquals("tr#r(td#c)", elements("<tr id=r></tbody><td id=c>"))
    }

    @Test
    fun `a form in a table in a template is inserted whatever the form pointer, as in body`() {
        assertEquals("", dropped("<colgroup id=c><form id=f><div id=d>"))
        assertEquals("", dropped("<!DOCTYPE html><form id=a><template><table><form id=f></table></template></form></body>"))
        // On a page outside a template, the form pointer still drops it.
        assertEquals("f", dropped("<!DOCTYPE html><form id=a><table><form id=f></table></form></body>"))
    }

    @Test
    fun `a page's own elements hold the rest`() {
        assertEquals(mapOf("h" to "-", "b" to "h", "d" to "b"), tree("""<html id=h><body id=b><div id=d></body>"""))
        assertEquals(mapOf("h" to "-", "d" to "-"), tree("""<head id=h></head><div id=d>"""))
    }

    @Test
    fun `markup is a page where it ends the page's own elements, outside an svg`() {
        assertEquals(mapOf("h" to "-", "d" to "-"), tree("""<html id=h><div id=d>"""))
        assertEquals(mapOf("h" to "-", "d" to "-"), tree("""<html id=h><svg><desc></body></desc></svg><div id=d>"""))
        assertEquals(mapOf("h" to "-", "d" to "h"), tree("""<html id=h><div id=d></html>"""))
    }

    @Test
    fun `markup is told from a patch as Datastar's own expression tells it`() {
        // Each answer is what `/<\/html>|<\/head>|<\/body>/.test(m.replace(/<svg(\s[^>]*>|>)([\s\S]*?)<\/svg>/gim, ""))` gives in Node.
        for (page in listOf("<svg><svg><svg></body>", "</bo<svg></svg>dy>", "<svgx></body></svg>", "<svg\u001cx></body></svg>")) {
            assertTrue(TreeBuilder.readsAsPage(page), page)
        }
        for (page in listOf("<svg><svg></svg></body></svg>", "<svg/></body></svg>")) assertTrue(TreeBuilder.readsAsPage(page), page)
        val patches =
            listOf(
                "<svg></body></svg>",
                "<SVG x></body></Svg>",
                "<svg\u00a0x></body></svg>",
                "<svg x>y</body></svg>",
                "<svg </body>></svg>",
            )
        for (patch in patches + listOf("<svg x</body></svg>", "</BODY>")) assertFalse(TreeBuilder.readsAsPage(patch), patch)
    }

    @Test
    fun `a table in an svg leaves the svg`() {
        assertEquals(mapOf("s" to "-", "t" to "-"), tree("""<svg id=s><table id=t>"""))
    }

    @Test
    fun `an element the walk and the tree builder read differently as text holds nothing after its end tag`() {
        // The walk takes the <svg> or <math> as closed, the tree builder does not: <style> is text to the one only.
        assertEquals(
            mapOf("b" to "-", "o" to "b", "s" to "o", "x" to "s", "y" to "s", "p" to "o"),
            tree("""<b id=b><object id=o><svg id=s></b><style id=x></style><style id=y></style><p id=p>"""),
        )
        assertEquals(
            mapOf("l" to "-", "m" to "l", "t" to "m", "x" to "t", "y" to "t", "d" to "m"),
            tree("""<li id=l><marquee id=m><math id=t></li><textarea id=x></textarea><textarea id=y></textarea><div id=d>"""),
        )
        // The other way round: the frameset drops the <math>, so the tree builder reads the <noframes> as text, the walk does not.
        assertEquals(
            mapOf("f" to "-", "m" to "f", "x" to "f", "y" to "f"),
            tree("""<frameset id=f><math id=m><noframes id=x><frame id=r></noframes><frame id=y></html>"""),
        )
    }

    @Test
    fun `a raw-text start tag the tree builder ignores leaves what follows it markup`() {
        assertEquals(mapOf("a" to "-", "b" to "-"), tree("<col id=a><xmp><col id=b>"))
        assertEquals(mapOf("f" to "-", "r" to "f"), tree("<frameset id=f></head><style><frame id=r>"))
        assertEquals(mapOf("f" to "-", "u" to "-"), tree("<html><frameset id=f></frameset></html><xmp><u id=u>"))
    }

    @Test
    fun `where the tree builder keeps an svg or a math open or drops it, what follows is read as the tree builder reads it`() {
        // The </i> and the </td> close nothing to the tree builder, so the <title> and the <xmp> are MathML and SVG.
        assertEquals(
            mapOf("i" to "-", "t" to "i", "m" to "i", "x" to "m", "e" to "i"),
            tree("<i id=i><table id=t><math id=m></i><title id=x><em id=e>"),
        )
        assertEquals(mapOf("s" to "-", "x" to "s", "a" to "x"), tree("<td><svg id=s></td><xmp id=x><a id=a></body>"))
        // A frameset drops the <svg>, so the <![CDATA[ is a bogus comment that the first > ends.
        assertEquals(mapOf("f" to "-", "r" to "f"), tree("<frameset id=f><svg><![CDATA[><frame id=r></html>"))
    }

    @Test
    fun `the text in a plaintext opens a copy of a formatting element left open`() {
        assertEquals("p#p(b#b),plaintext#t(b#b)", elements("<p id=p><b id=b><plaintext id=t>x"))
        assertEquals("p#p(b#b),plaintext#t(b#b)", elements("<p id=p><b id=b></p><plaintext id=t></body>"))
        // In a patch, the end of the template Datastar reads it in is text in the plaintext.
        assertEquals("p#p(b#b),plaintext#t(b#b)", elements("<p id=p><b id=b></p><plaintext id=t>"))
    }

    @Test
    fun `a less-than sign at the end is text that opens a copy of a formatting element left open`() {
        assertEquals("b#b,p#p(b#b)", elements("<p id=p><b id=b></p><"))
        assertEquals("form#f(i#i),p#p(i#i)", elements("<p id=p><i id=i><form id=f></head></"))
        // In a patch, the `</template>` Datastar closes it with follows, and makes a bogus comment of the `</`.
        assertEquals("p#p(b#b)", elements("<p id=p><b id=b></p></"))
    }

    @Test
    fun `a line feed right after a pre or a listing is dropped, and opens no copy of a formatting element`() {
        assertEquals("p#p(b#b),pre#r", elements("<p id=p><b id=b></p><pre id=r>\n</pre>"))
        assertEquals("p#p(b#b),pre#r", elements("<p id=p><b id=b></p><pre id=r>\r\n</pre>"))
        assertEquals("listing#r(b#b),p#p(b#b)", elements("<p id=p><b id=b></p><listing id=r>\n\n</listing>"))
        // A comment between them is a token of its own: the line feed after it stays.
        assertEquals("p#p(b#b),pre#r(b#b)", elements("<p id=p><b id=b></p><pre id=r><!---->\n</pre>"))
    }

    @Test
    fun `a NUL ends the head as text does, and in body is dropped without opening a copy of a formatting element`() {
        assertEquals(mapOf("b" to "-", "d" to "-"), tree("</col>\u0000<body id=b><div id=d></body>"))
        assertEquals("noscript#n(script#s),style", elements("<style></style>\u0000<noscript id=n><script id=s></script></body>"))
        assertEquals("p#p(b#b),title#t", elements("<p id=p><b id=b></p>\u0000<title id=t></title>"))
    }

    @Test
    fun `an end tag of an svg element whose name has capitals closes nothing in HTML`() {
        assertEquals(
            mapOf("s" to "-", "f" to "s", "a" to "f", "b" to "a"),
            tree("""<!DOCTYPE html><svg id=s><foreignObject id=f><span id=a></foreignObject><i id=b></body>"""),
        )
    }

    @Test
    fun `an end tag in HTML closes no MathML or SVG element of its name, which stops it as special`() {
        assertEquals("math#m(mtext#t(a#a(span#s)))", elements("<math id=m><mtext id=t><a id=a></mtext><span id=s>"))
        assertEquals("svg#g(title#t(b#b(nobr#n)))", elements("<svg id=g><title id=t><b id=b></title><nobr id=n>"))
        assertEquals("math#m(mi#i(span#s(blockquote#q)))", elements("<math id=m><mi id=i><span id=s></mi><blockquote id=q>"))
    }

    @Test
    fun `an end tag in body implies the end of no svg element of an HTML name`() {
        assertEquals("form#f(svg#s(option#o(style#y)))", elements("<form id=f><svg id=s><option id=o></form><style id=y></body>"))
    }

    @Test
    fun `a MathML cell is no cell to the table modes`() {
        // #549: a </table> in the MathML <mi> threw, after the MathML <th> set the mode to "in cell".
        assertEquals(
            "div#d,math#m(th#h(mi#i(template#p))),table#t",
            elements("<table id=t><math id=m><th id=h><mi id=i><template id=p></template></table><div id=d>"),
        )
    }

    @Test
    fun `a page's doctype decides whether a table closes the paragraph, as the standard says`() {
        val p = mapOf("p" to "-", "t" to "p")
        val top = mapOf("p" to "-", "t" to "-")
        assertEquals(top, tree("""<!DOCTYPE html><p id=p><table id=t></body>"""))
        assertEquals(top, tree("""<!DOCTYPE html SYSTEM "about:legacy-compat"><p id=p><table id=t></body>"""))
        assertEquals(
            top,
            tree(
                """<!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd"><p id=p><table id=t></body>""",
            ),
        )
        assertEquals(p, tree("""<!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN"><p id=p><table id=t></body>"""))
        assertEquals(p, tree("""<!DOCTYPE><p id=p><table id=t></body>"""))
        assertEquals(p, tree("""x<!DOCTYPE html><p id=p><table id=t></body>"""))
        assertEquals(p, tree("""<p id=p><table id=t>"""))
    }

    @Test
    fun `an end tag before anything else of a page opens the page's own elements`() {
        // The <body> after it gives its attributes to the page's own body, so it is reported at the top.
        assertEquals(mapOf("b" to "-", "u" to "-"), tree("</body><body id=b><u id=u>"))
        assertEquals(mapOf("b" to "-", "i" to "-"), tree("</br><body id=b></body><i id=i>"))
        assertEquals(mapOf("n" to "-", "x" to "n"), tree("</head><noscript id=n><x id=x>"))
    }

    @Test
    fun `text before the page's own elements opens its body`() {
        assertEquals(mapOf("e" to "-", "t" to "-"), tree("""x<html><head id=e><title id=t></title></html>"""))
    }

    @Test
    fun `a formatting element closed past formatting elements and blocks is carried up past each block`() {
        // Twelve blocks: past the eight rounds one end tag runs, and past the three like elements the list keeps.
        val html = "<b>" + "<i><div>".repeat(12) + "</b>".repeat(12)
        assertEquals(
            "b(i),div(b(i),div(b(i),div(b(i),div(b(i),div(b(i),div(b(i),div(b(i),div(b(i),div(b(i)," +
                "i(div(b(i),i(div(b(i),i(div(b)))))))))))))))",
            elements(html),
        )
    }

    @Test
    fun `an end tag in an svg reaches a copy of a formatting element as the HTML element it stands in`() {
        // The first </b> carries the <b> up past the eight blocks and leaves its copy open with the svg in it. The second is
        // read in body by that copy, and the adoption agency takes it off the list of active formatting elements as it
        // closes it: the text after it opens no further copy.
        val html = "<b id=b>" + "<div>".repeat(7) + "<div id=d><svg id=s></b></b>x"
        assertEquals("b#b,div(b#b,div(b#b,div(b#b,div(b#b,div(b#b,div(b#b,div(b#b,div#d(b#b(svg#s)))))))))", elements(html))
    }

    @Test
    fun `an end tag of a formatting element Noah's ark took off the list pops the current node and does no more`() {
        // The fourth <big> takes the first off the list of active formatting elements; the </big> then pops that first
        // one as the current node, and the text reopens the three left on the list at the top.
        assertEquals(
            "big#k(big#k(big#k)),big#k(dl#d(big#k(big#k(big#k))))",
            elements("<big id=k><dl id=d><big id=k><big id=k><big id=k></dl></big>e"),
        )
        assertEquals(
            "small#k(nobr#n(small#k(small#k(small#k)))),small#k(small#k(small#k))",
            elements("<small id=k><nobr id=n><small id=k><small id=k><small id=k></NOBR></small>n"),
        )
    }

    @Test
    fun `a tag whose element a frameset took out with the body is reported once, by the copy the tree holds`() {
        // The line feed reopens the <a> in the <html>; the <p> and the <m> went with the body and are reported where they
        // would have stood.
        assertEquals("a#a,frameset#f,m#m,p#p", elements("<p id=p><a id=a><m id=m><frameset id=f></frameset></html>\n"))
    }

    @Test
    fun `the text of a CDATA section is text to the tree builder, which a frameset then finds`() {
        // The frameset the tree builder ignores is reported where it would have stood.
        assertEquals(
            "div#d,frameset#f,math#m(m#n)",
            elements("<math id=m><m id=n><![CDATA[y]]></m></math><frameset id=f><div id=d></body>"),
        )
    }

    @Test
    fun `a CDATA section is one wherever the current node is an svg or math element, an integration point included`() {
        assertEquals("svg#s(desc#d)", elements("<svg id=s><desc id=d><![CDATA[><a id=a>x</a>]]></desc></svg></body>"))
        // Its text is read in body there.
        assertEquals(
            "div#v,frameset#f,svg#s(desc#d)",
            elements("<svg id=s><desc id=d><![CDATA[x]]></desc></svg><frameset id=f><div id=v></body>"),
        )
        // In a patch, a section the markup ends in holds the end of Datastar's template, which is text that reopens the <b>.
        assertEquals("svg#s(desc#d(b#b,p#p(b#b)))", elements("<svg id=s><desc id=d><p id=p><b id=b></p><![CDATA["))
    }

    @Test
    fun `a select holds what the body holds, as the standard reads it since customizable select`() {
        assertEquals("select#s(style#y)", elements("<select id=s><style id=y><b id=b></b></style></select>"))
        assertEquals("select#s(b#b(i#i))", elements("<select id=s><b id=b><i id=i></select>"))
        // What a select held as markup in the in select mode, its raw-text elements' bodies are text now.
        assertEquals("select#s(xmp)", elements("<select id=s><xmp></select><u id=u>"))
        assertEquals("select#s(noembed),table#t", elements("<table id=t><select id=s><noembed><td id=d>"))
        // A select holds the <svg>, so the <![CDATA[ is a section that runs to the end.
        assertEquals("select#a(svg)", elements("<select id=a><svg><![CDATA[<b><optgroup id=o>"))
    }

    // Customizable select: a <selectedcontent> holds a copy of what the selected <option> holds (#563). Each tree is
    // Chromium 161's, a patch as Datastar puts it into the page and a page as DOMParser reads it.
    @Test
    fun `a selectedcontent holds a copy of what the selected option holds, attributes and all`() {
        val select = "<select id=s><button id=t><selectedcontent id=c></selectedcontent></button>"
        assertEquals(
            mapOf("s" to "-", "t" to "s", "c" to "t", "o" to "s", "b" to "o+c"),
            tree("$select<option id=o><b id=b data-signals:x=\"1\">x</b></option></select>"),
        )
        assertEquals(
            mapOf("s" to "-", "t" to "s", "c" to "t", "o" to "s", "b" to "o+c"),
            tree("<!DOCTYPE html><body>$select<option id=o><b id=b data-signals:x=\"1\">x</b></option></select></body>"),
        )
        // The option with `selected`, else the first that is not disabled.
        val two = "<option id=o1><b id=b1>a</b></option><option id=o2 selected><b id=b2>b</b></option></select>"
        assertEquals("o1" to "o2+c", tree("$select$two").let { it["b1"] to it["b2"] })
        val disabled = "<option id=o1 disabled><b id=b1>a</b></option><option id=o2><b id=b2>b</b></option></select>"
        assertEquals("o1" to "o2+c", tree("$select$disabled").let { it["b1"] to it["b2"] })
        val optgroup =
            "<optgroup id=g disabled><option id=o1><b id=b1></b></option></optgroup><option id=o2><b id=b2></b></option></select>"
        assertEquals("o1" to "o2+c", tree("$select$optgroup").let { it["b1"] to it["b2"] })
        // Each selectedcontent of the select, and what is left open at the end, copies inside copies.
        val both = "<button id=t><selectedcontent id=c></selectedcontent><selectedcontent id=d></selectedcontent></button>"
        assertEquals(
            listOf("c", "d", "o"),
            tree("<select id=s>$both<option id=o><b id=b></b></option></select>").getValue("b").split("+").sorted(),
        )
        assertEquals("o+c" to "b+b'", tree("$select<option id=o><b id=b><i id=i>x").let { it["b"] to it["i"] })
    }

    @Test
    fun `a copy leaves out scripts and frames, and a selectedcontent in an option shows nothing`() {
        val select = "<select id=s><button id=t><selectedcontent id=c></selectedcontent></button>"
        assertEquals(
            mapOf("x" to "o", "f" to "o", "b" to "o+c"),
            tree("$select<option id=o><script id=x>1</script><iframe id=f></iframe><b id=b>x</b></option></select>").filterKeys {
                it in
                    "xfb"
            },
        )
        assertEquals(
            mapOf("v" to "o+c", "x" to "v", "y" to "v+v'"),
            tree("$select<option id=o><svg id=v><script id=x></script><g id=y></g></svg></option></select>").filterKeys { it in "vxy" },
        )
        // c is in the option, so only d shows it, and holds the copy of c.
        assertEquals(
            "o+d" to "o+d",
            tree(
                "<select id=s><option id=o><b id=b></b><selectedcontent id=c></selectedcontent></option>" +
                    "<button id=t><selectedcontent id=d></selectedcontent></button></select>",
            ).let { it["b"] to it["c"] },
        )
    }

    @Test
    fun `a select that shows no single option copies nothing, as Chromium reads it`() {
        val shown = "<button id=t><selectedcontent id=c><u id=u></u></selectedcontent></button><option id=o><b id=b></b></option></select>"
        // Several rows select no option; `multiple` copies none in Chromium 161, where the standard copies each option.
        assertEquals("o", tree("<select id=s size=2>$shown")["b"])
        assertEquals("o", tree("<!DOCTYPE html><body><select id=s size=2>$shown</body>")["b"])
        assertEquals("o", tree("<select id=s multiple>$shown")["b"])
        // A size of 0 shows one row in Chromium, where the standard shows none.
        assertEquals("o+c", tree("<select id=s size=0>$shown")["b"])
    }

    @Test
    fun `a page's selectedcontent is updated as the parser goes, and a template's only when an option is parsed`() {
        val after =
            "<select id=s><option id=o><b id=b>x</b></option>" +
                "<button id=t><selectedcontent id=c><i id=i>y</i></selectedcontent></button></select>"
        // On a page the copy goes in as the selectedcontent is inserted, and what it then holds of its own stays.
        assertEquals("o+c" to "c", tree("<!DOCTYPE html><body>$after</body>").let { it["b"] to it["i"] })
        // A patch is parsed in a template, where nothing is updated until it goes into the page; there the copy takes
        // the place of what the selectedcontent held (the i is reported where it stood).
        assertEquals("o+c", tree(after)["b"])
        // A template's content stays out of the page, so its option was parsed before there was a selectedcontent.
        assertEquals("o", tree("<!DOCTYPE html><body><template id=p>$after</template></body>")["b"])
    }
}
