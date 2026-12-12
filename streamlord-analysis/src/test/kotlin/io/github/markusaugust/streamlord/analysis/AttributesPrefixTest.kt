package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** kotlinx.html's `attributes["..."]` is read with the prefix of the bundle, as an HTML file is (#496). */
class AttributesPrefixTest {
    private val src =
        "import kotlinx.html.*\n" +
            "fun HTMLTag.f() {\n    attributes[\"sl-signals:count\"] = \"0\"\n    attributes[\"sl-text\"] = \"\\${'$'}count +\"\n}\n"

    private fun source(prefix: String) = Source(src, SourceLanguage.KOTLIN, prefix)

    @Test
    fun `an attribute of the bundle's prefix is checked`() {
        assertEquals(listOf("expression-syntax"), Analyzer().analyzeKotlin(source("sl-")).map { it.code.id }.distinct())
    }

    @Test
    fun `its signals are declared and read`() {
        assertEquals(setOf("count"), collectSignalDefinitions(source("sl-")).filter { it == "count" }.toSet())
        assertEquals(listOf("count"), Analyzer().signalReferences(source("sl-")).map { it.name })
    }
}
