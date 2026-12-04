package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.domain.Html
import io.github.markusaugust.streamlord.core.domain.InterpolationMismatchException
import io.github.markusaugust.streamlord.core.domain.Position
import io.github.markusaugust.streamlord.core.domain.Trusted
import io.github.markusaugust.streamlord.core.domain.UnsafeInterpolationException
import io.github.markusaugust.streamlord.core.domain.interpolate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A map where a tag's attributes stand is written as them, each value judged as the attribute it is. */
class AttributeSetTest {
    private val button = mapOf("class" to "lt-button", "data-variant" to "secondary")
    private val hostile = """x" onfocus="alert(1)"""

    private fun refused(
        position: Position,
        attribute: String?,
        write: () -> Html,
    ) {
        val e = assertFailsWith<UnsafeInterpolationException> { write() }
        assertEquals(position to attribute, e.position to e.attribute)
    }

    @Test
    fun `a map among a tag's attributes is written as attributes in both forms`() {
        val written = """<button class="lt-button" data-variant="secondary" type="submit">Pay a&amp;b</button>"""
        assertEquals(written, interpolate { """<button ${+button} type="submit">${+"Pay a&b"}</button>""" }.text)
        assertEquals(written, interpolate("""<button %s type="submit">%s</button>""", button, "Pay a&b").text)
        assertEquals("""<input id="q" class="a">""", interpolate { """<input id="q" ${+mapOf("class" to "a")}>""" }.text)
        assertEquals("""<input class="a"/>""", interpolate { """<input ${+mapOf("class" to "a")}/>""" }.text)
        assertEquals(
            "<b\n  id=\"a\"\n  class=\"b\"\n></b>",
            interpolate {
                "<b\n  ${+mapOf("id" to "a")}\n  ${+mapOf("class" to "b")}\n></b>"
            }.text,
        )
    }

    @Test
    fun `an empty map writes nothing and a null leaves its attribute out`() {
        assertEquals("<b >x</b>", interpolate { "<b ${+emptyMap<String, String>()}>${+"x"}</b>" }.text)
        assertEquals(
            """<b hidden="" tabindex="3">x</b>""",
            interpolate {
                "<b ${+mapOf("hidden" to "", "title" to null, "tabindex" to 3)}>x</b>"
            }.text,
        )
    }

    @Test
    fun `each value is escaped and refused as the attribute it is`() {
        assertEquals(
            """<b title="x&quot; onfocus=&quot;alert(1)">x</b>""",
            interpolate { "<b ${+mapOf("title" to hostile)}>x</b>" }.text,
        )
        assertEquals("""<a href="/a?b=1&amp;c=2">x</a>""", interpolate { "<a ${+mapOf("href" to "/a?b=1&c=2")}>x</a>" }.text)
        refused(Position.URL, "href") { interpolate { "<a ${+mapOf("href" to "javascript:alert(1)")}>x</a>" } }
        refused(Position.CODE, "onclick") { interpolate { "<a ${+mapOf("onclick" to "alert(1)")}>x</a>" } }
        refused(Position.CODE, "srcdoc") { interpolate { "<iframe ${+mapOf("srcdoc" to "x")}></iframe>" } }
        refused(Position.STYLE, "style") { interpolate { "<a ${+mapOf("style" to "color: red")}>x</a>" } }
        refused(Position.DATASTAR, "data-text") { interpolate { "<a ${+mapOf("data-text" to "\$x")}>x</a>" } }
        refused(Position.URL, "src") { interpolate { "<script ${+mapOf("src" to "https://evil.example/x.js")}></script>" } }
        assertEquals("""<a data-text="3">x</a>""", interpolate { "<a ${+mapOf("data-text" to 3)}>x</a>" }.text)
        assertEquals(
            """<a data-on:click="@get('/x')">x</a>""",
            interpolate { "<a ${+mapOf("data-on:click" to Trusted("@get('/x')"))}>x</a>" }.text,
        )
        refused(Position.DATASTAR, "x-text") { interpolate(listOf("x-"), "<a %s>x</a>", mapOf("x-text" to "\$x")) }
    }

    @Test
    fun `a name that is none is refused`() {
        for (name in listOf("", "a b", "x=\"\" onfocus", "a>", "a/b", "a\"", "a'", "1", "%s", "a%", "é", "a\u0000", null, 3)) {
            refused(Position.STRUCTURE, null) { interpolate { "<b ${+mapOf(name to "x")}>x</b>" } }
        }
    }

    @Test
    fun `a refused name is named`() {
        for (name in listOf("data-class:w-1/2", "@click")) {
            val e = assertFailsWith<UnsafeInterpolationException> { interpolate { "<b ${+mapOf(name to "x")}>x</b>" } }
            assertTrue("\"$name\"" in e.message!!, e.message)
        }
    }

    @Test
    fun `a map anywhere else is what it was`() {
        for (markup in listOf(
            "<%s>",
            "<b x%s>",
            "<b %sx>",
            "<b %s=\"1\">",
            "<b %s = 1>",
            "<b title=%s>",
            "<b title= %s>",
            "<b title=\"a\"%s>",
            "<b %s%s>",
        )) {
            val values = Array(markup.split("%s").size - 1) { button }
            refused(Position.STRUCTURE, null) { interpolate(markup, *values) }
        }
        assertEquals("<b>{class=a}</b>", interpolate { "<b>${+mapOf("class" to "a")}</b>" }.text)
        assertEquals("""<b title="{class=a}"></b>""", interpolate { """<b title="${+mapOf("class" to "a")}"></b>""" }.text)
        assertFailsWith<UnsafeInterpolationException> { interpolate { "<script>${+button}</script>" } }
    }

    @Test
    fun `a refusal counts the map as the one value it is`() {
        val e =
            assertFailsWith<UnsafeInterpolationException> {
                interpolate { "<b ${+button}>${+"x"}</b><a href=\"${+"javascript:x"}\">x</a>" }
            }
        assertEquals(2, e.index)
        assertTrue(e.message!!.startsWith("The 3rd marked value in the markup would land in href"), e.message)
        val inMap =
            assertFailsWith<UnsafeInterpolationException> { interpolate("<b id=\"%s\" %s>%s</b>", "a", button + ("onclick" to "x"), "y") }
        assertEquals(1, inMap.index)
        assertTrue(inMap.message!!.startsWith("Value 1 would land inside onclick"), inMap.message)
    }

    @Test
    fun `a mark in a map's value is never lost`() {
        val name = "Gorvek"
        assertFailsWith<InterpolationMismatchException> { interpolate { "<b ${+mapOf("title" to +name)}>x</b>" } }
        assertFailsWith<InterpolationMismatchException> { interpolate { "<b ${+mapOf("title" to Trusted("a ${+name}"))}>x</b>" } }
        // One of a block already built stands for nothing, and its characters are written as they are anywhere else.
        var old = ""
        interpolate { (+name).toString().also { old = it } }
        val written = interpolate { "<b ${+mapOf("title" to Trusted("a$old"))}>x</b>" }.text
        assertEquals(interpolate { "<b title=\"${+Trusted("a$old")}\">x</b>" }.text, written)
    }
}
