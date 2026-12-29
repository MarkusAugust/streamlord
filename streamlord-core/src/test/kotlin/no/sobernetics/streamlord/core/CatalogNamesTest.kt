package no.sobernetics.streamlord.core

import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.catalog.CatalogTemplateSyntax
import no.sobernetics.streamlord.core.domain.ElementsGuard
import no.sobernetics.streamlord.core.json.JsonArray
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.core.protocol.DatastarAttributes
import no.sobernetics.streamlord.core.protocol.DatastarProtocol
import no.sobernetics.streamlord.fixtures.fixtureText
import kotlin.test.Test
import kotlin.test.assertEquals

/** The names generated from the catalog, held to the files as core's own JSON parser reads them. */
class CatalogNamesTest {
    private val catalog: JsonObject = JsonParser.parseObject(fixtureText("catalog/datastar-${DatastarProtocol.VERSION}.json"))

    private fun names(kind: String?): List<String> =
        catalog
            .array("attributes")!!
            .objects()
            .filter { kind == null || (it.string("valueKind") ?: "none") == kind }
            .map { it.string("name")!! }

    @Test
    fun `the generated names are the catalog's, in its order`() {
        assertEquals(DatastarProtocol.VERSION, CatalogNames.VERSION)
        assertEquals(catalog.string("version"), CatalogNames.VERSION)
        assertEquals(catalog.string("prefix"), CatalogNames.PREFIX)
        assertEquals(catalog.string("aliasedPrefix"), CatalogNames.ALIASED_PREFIX)
        assertEquals(names(null), CatalogNames.attributes.toList())
        assertEquals(names("expression"), CatalogNames.expressionAttributes.toList())
        assertEquals(names("filter"), CatalogNames.filterAttributes.toList())
        assertEquals(names("signal"), CatalogNames.signalAttributes.toList())
        assertEquals(
            catalog
                .array("attributes")!!
                .objects()
                .filter { it.boolean("keyed") == true }
                .map { it.string("name")!! },
            CatalogNames.keyedAttributes.toList(),
        )
    }

    @Test
    fun `the guard and the prefix read them`() {
        assertEquals(names("expression").toSet(), ElementsGuard.expressionAttributes)
        assertEquals((names("expression") + names("filter")).toSet(), ElementsGuard.evaluatedAttributes)
        assertEquals(names(null).toSet(), ElementsGuard.attributes)
        // Longest first: the guard takes the first prefix a name starts with.
        assertEquals(listOf("data-star-", "data-"), ElementsGuard.DEFAULT_PREFIXES)
        assertEquals("data-", DatastarAttributes.prefix)
    }

    @Test
    fun `the generated template constructs are catalog template-syntax's, in its order`() {
        val syntax = JsonParser.parseObject(fixtureText("catalog/template-syntax.json"))
        assertEquals(
            syntax.array("pairs")!!.map { (it as JsonArray).strings().let { (open, close) -> open to close } },
            CatalogTemplateSyntax.pairs,
        )
        assertEquals(syntax.array("braces")!!.strings(), CatalogTemplateSyntax.braces)
    }
}
