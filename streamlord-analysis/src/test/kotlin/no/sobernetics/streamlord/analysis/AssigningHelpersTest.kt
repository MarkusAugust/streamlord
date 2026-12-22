package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A helper that writes an assignment declares the signal it assigns, as the expression written out does: `$count++`
 * declares count, so `increment("count")`, which writes it, does too. The quick fix of `kotlin-interpolation` offers
 * `increment("count")` for `"$count++"`, and must not leave the signal undeclared.
 */
class AssigningHelpersTest {
    @Test
    fun `each helper that assigns its signal declares it, and one that only reads it does not`() {
        val declares =
            listOf("increment", "decrement", "toggle", "signal", "not").associateWith { helper ->
                val src = "import no.sobernetics.streamlord.html.*\nfun f() = elements { button { dataOnClick($helper(\"count\")) } }\n"
                "count" in collectSignalDefinitions(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS))
            }
        val expected = mapOf("increment" to true, "decrement" to true, "toggle" to true, "signal" to false, "not" to false)
        assertEquals(expected, declares)
    }
}
