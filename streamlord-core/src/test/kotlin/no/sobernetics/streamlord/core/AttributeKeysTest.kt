package no.sobernetics.streamlord.core

import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.domain.AttributeKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The key rules the DSL throws with and the analysis reports. */
class AttributeKeysTest {
    @Test
    fun `kebab writes one hyphen per capital and keeps a custom property's two`() {
        assertEquals(
            listOf("foo-bar", "my-u-r-l", "url-base", "--brand-color"),
            listOf("fooBar", "myURL", "UrlBase", "--brandColor").map(ClientCasing::kebab),
        )
    }

    @Test
    fun `a key is refused where the client would cut it elsewhere`() {
        assertEquals("contains __, where Datastar starts reading modifiers", AttributeKeys.modifierStartIn("a__b"))
        assertNull(AttributeKeys.modifierStartIn("a_b"))
        assertEquals(
            "ends in _, which runs into the __ of the modifiers after it, so Datastar's client would read the key as b",
            AttributeKeys.runsIntoModifiers("b_", "__case.pascal"),
        )
        assertNull(AttributeKeys.runsIntoModifiers("b_", ""))
        assertNull(AttributeKeys.runsIntoModifiers("b", "__once"))
    }

    @Test
    fun `an attribute with a capital is spelled as HTML or SVG has it`() {
        val names =
            listOf(
                "viewBox" to "viewBox",
                "view-Box" to "viewBox",
                "strokeWidth" to "stroke-width",
                "maskType" to "mask-type",
                "whiteSpace" to "white-space",
                "accentHeight" to "accent-height",
                "xlinkHref" to "href",
                "className" to "class",
                "htmlFor" to "for",
                "httpEquiv" to "http-equiv",
                "acceptCharset" to "accept-charset",
                "ariaLabel" to "aria-label",
                "ariaLabelledBy" to "aria-labelledby",
                "aria-Label" to "aria-label",
                "dataUserId" to "data-user-id",
                "tabIndex" to "tabindex",
                "readOnly" to "readonly",
            )
        assertEquals(names.map { it.second }, names.map { AttributeKeys.attributeName(it.first) })
        assertEquals("{viewBox: ...}", AttributeKeys.objectForm("viewBox"))
        assertEquals("{'aria-label': ...}", AttributeKeys.objectForm("aria-label"))
    }

    @Test
    fun `the reason for refusing a capital names one thing to write`() {
        assertNull(AttributeKeys.capitalIn("aria-label", "dataAttr"))
        assertEquals(
            "has a capital, which the browser lowercases in an attribute name; write tabindex",
            AttributeKeys.capitalIn("tabIndex", "dataAttr"),
        )
        assertEquals(
            "has a capital, which the browser lowercases in an attribute name; SVG reads viewBox, " +
                "so write the object form dataAttr(\"{viewBox: ...}\")",
            AttributeKeys.capitalIn("viewBox", "dataAttr"),
        )
    }

    @Test
    fun `a style property is written as CSS has it`() {
        val names =
            listOf(
                "backgroundColor" to "background-color",
                "background-Color" to "background-color",
                "WebkitTransform" to "-webkit-transform",
                "webkitLineClamp" to "-webkit-line-clamp",
                "msTransform" to "-ms-transform",
                "objectFit" to "object-fit",
                "--brandColor" to "--brand-color",
                "--brand-Color" to "--brand-color",
                "color" to "color",
                "-webkit-transform" to "-webkit-transform",
            )
        assertEquals(names.map { it.second }, names.map { AttributeKeys.cssProperty(it.first) })
    }
}
