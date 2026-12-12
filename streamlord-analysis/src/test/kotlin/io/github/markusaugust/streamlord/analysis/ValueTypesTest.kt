package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The cases of `cases/value-types.json`. */
class ValueTypesTest {
    private val cases = sharedCases("value-types.json")

    @Test
    fun `every case asks one of the three`() {
        for (c in cases) {
            val asked =
                listOf("type" to "fact", "resolved" to "fact", "content" to "tag").filter { (q, _) ->
                    q in
                        c
                }
            assertEquals(1, asked.size, c.string("name"))
            assertTrue(asked.single().second in c, "${c.string("name")} gives no ${asked.single().second}")
        }
    }

    @Test
    fun `the fact of a declared type`() {
        for (c in cases.filter { it.string("type") != null }) {
            assertEquals(c.string("fact")?.let(::factNamed), ValueFact.ofTypeName(c.string("type")!!), c.string("name"))
        }
    }

    @Test
    fun `the fact of what an editor answers`() {
        eachCase(cases.filter { "resolved" in it }, { it.string("name")!! }) { c ->
            val answer = ValueAnswer(c.string("resolved"), c.boolean("constant") == true)
            assertEquals(c.string("fact")?.let(::factNamed), answer.fact())
        }
    }

    @Test
    fun `every fact has an answer that gives it`() {
        for (fact in ValueFact.entries) assertEquals(fact, answerGiving(fact).fact())
    }

    // Each content is read as a literal, raw unless its case names a quote, after the dollars it names, as Kotlin reads it.
    @Test
    fun `whether a literal opens with a tag`() {
        for (c in cases.filter { it.string("content") != null }) {
            val trim = if (c.boolean("trimMargin") == true) ".trimMargin()" else ""
            val quote = c.string("quote") ?: "\"\"\""
            val literal = c.string("dollars").orEmpty() + quote + c.string("content") + quote + trim
            // As the signal search reads a literal: the text Kotlin gives it, without the margin a trim call after it leaves out.
            val read = readKotlinStringAt(literal, 0)!!
            assertEquals(c.boolean("tag"), textOpensWithTag(markupView(literal, read)), c.string("name"))
        }
    }
}
