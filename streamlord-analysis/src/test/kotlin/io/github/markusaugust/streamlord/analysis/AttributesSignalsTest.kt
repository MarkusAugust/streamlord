package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * kotlinx.html's own way to write an attribute declares signals as the attribute does: the keyed form and the object form
 * of `attributes["data-signals"]` alike (#495).
 */
class AttributesSignalsTest {
    private val head = "import kotlinx.html.*\n"

    @Test
    fun `the object form declares its keys`() {
        val src = head + "fun HTMLTag.shop() { attributes[\"data-signals\"] = \"{shopCount: 1, cart: {total: 0}}\" }\n"
        val defined = collectSignalDefinitions(Source(src, SourceLanguage.KOTLIN))
        assertTrue("shopCount" in defined && "cart.total" in defined, defined.toString())
    }

    @Test
    fun `the object form is where a rename lands`() {
        val src = head + "fun HTMLTag.shop() { attributes[\"data-signals\"] = \"{shopCount: 1}\" }\n"
        val d = signalDeclarations(Source(src, SourceLanguage.KOTLIN)).single { it.name == "shopCount" }
        assertEquals("shopCount", src.substring(d.start, d.end))
    }

    @Test
    fun `the object form is read as markup reads it, with modifiers, as data-computed, in any case`() {
        for (key in listOf("data-signals__ifmissing", "data-computed", "DATA-SIGNALS", "data-star-signals")) {
            val src = head + "fun HTMLTag.shop() { attributes[\"$key\"] = \"{shopCount: 1}\" }\n"
            assertTrue("shopCount" in collectSignalDefinitions(Source(src, SourceLanguage.KOTLIN)), key)
        }
    }

    @Test
    fun `the keyed form declares its key as before`() {
        val src = head + "fun HTMLTag.shop() { attributes[\"data-signals:shop-count\"] = \"1\" }\n"
        assertTrue("shopCount" in collectSignalDefinitions(Source(src, SourceLanguage.KOTLIN)))
    }
}
