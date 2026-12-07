package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** Each explicit import of a file by the name it gives, its alias read with any whitespace around `as`. */
class ImportsInTest {
    @Test
    fun `an alias is read whatever whitespace stands around as`() {
        assertEquals(mapOf("C" to "a.B", "F" to "d.E"), fileFacts("import a.B\tas C\nimport d.E  as  F\n").imports)
        assertEquals("java.math.BigDecimal", fileFacts("import java.math.BigDecimal\n").imports["BigDecimal"])
    }
}
