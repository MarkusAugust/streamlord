package io.github.markusaugust.streamlord.html

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class SignalFilterTest {
    @Test
    fun `filters made alike are equal and hash alike, and differ by any field`() {
        val filter = SignalFilter(include = Regex("^user\\.", RegexOption.IGNORE_CASE), exclude = Regex("secret"))
        val twin = SignalFilter(include = Regex("^user\\.", RegexOption.IGNORE_CASE), exclude = Regex("secret"))

        assertEquals(filter, twin)
        assertEquals(filter.hashCode(), twin.hashCode())
        assertEquals(SignalFilter.include("a"), SignalFilter.include("a"))
        assertEquals(SignalFilter(filterExpr = "\$f"), SignalFilter(filterExpr = "\$f"))
        assertNotEquals(filter, SignalFilter(include = Regex("^user\\."), exclude = Regex("secret")))
        assertNotEquals(SignalFilter.include("a"), SignalFilter.exclude("a"))
        assertNotEquals(SignalFilter(includeExpr = "'a'"), SignalFilter(excludeExpr = "'a'"))
    }
}
