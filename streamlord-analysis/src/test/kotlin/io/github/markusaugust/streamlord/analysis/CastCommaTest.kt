package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** A comma in the type after `as` or `is` separates no arguments, as Kotlin reads a type there (#445). */
class CastCommaTest {
    private val ours = "import io.github.markusaugust.streamlord.core.domain.*\n"

    private fun codes(body: String): List<String> =
        Analyzer().analyzeKotlin(Source(ours + body, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map { it.code.id }

    @Test
    fun `a cast to a type with two arguments is one value`() {
        val values =
            listOf(
                "any as Map<String, String>",
                "any as? Map<String, String>",
                "any as Map<String, () -> Unit>",
                "any as Map<String, @Suppress(\"x\") String>",
                "mapOf<String, () -> Unit>()",
                "any as /* the attributes */ Map<String, String>",
                "any as @Suppress(\"x\") Map<String, String>",
            )
        for (value in values) {
            val body = "fun f(any: Any) = interpolate(\"<b %s>\", $value)\n"
            assertEquals(emptyList(), codes(body).filter { it == IssueCode.INTERPOLATE_PLACEHOLDERS.id }, value)
        }
    }

    @Test
    fun `a test of a type with two arguments is one value`() {
        val body = "fun f(any: Any) = interpolate(\"<b>%s</b>\", any is Map<String, String>)\n"
        assertEquals(emptyList(), codes(body).filter { it == IssueCode.INTERPOLATE_PLACEHOLDERS.id })
    }

    @Test
    fun `a comparison is still two values`() {
        val body = "fun f(a: Int, b: Int) = interpolate(\"<b>%s %s</b>\", a < b, a > b)\n"
        assertEquals(emptyList(), codes(body).filter { it == IssueCode.INTERPOLATE_PLACEHOLDERS.id })
    }

    @Test
    fun `a comment that ends in as is no cast`() {
        val body = "fun f(a: Int, b: Int, c: Int, d: Int, e: Int) = interpolate(\"<b>%s %s %s</b>\", a, // same as\n    b<c, d>e)\n"
        assertEquals(emptyList(), codes(body).filter { it == IssueCode.INTERPOLATE_PLACEHOLDERS.id })
    }
}
