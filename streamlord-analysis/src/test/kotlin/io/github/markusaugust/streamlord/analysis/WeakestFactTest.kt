package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Of the facts the values of one template have, the one safe in the fewest places: every fact has its place. */
class WeakestFactTest {
    @Test
    fun `every fact has a place among the others`() {
        for (fact in ValueFact.entries) assertTrue(weakest(listOf(fact, ValueFact.CONSTANT)) == fact, fact.name)
    }

    @Test
    fun `a date beside a number is the date`() {
        assertEquals(ValueFact.FIXED_FORM, weakest(listOf(ValueFact.FIXED_FORM, ValueFact.NUMBER)))
    }
}
