package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The cases of `cases/value-types.json`. */
class ValueTypesTest {
    private val cases = sharedCases("value-types.json")

    @Test
    fun `every case asks one of the two`() {
        for (c in cases) {
            val asked = listOf("type" to "fact", "resolved" to "fact").filter { (q, _) -> q in c }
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
}
