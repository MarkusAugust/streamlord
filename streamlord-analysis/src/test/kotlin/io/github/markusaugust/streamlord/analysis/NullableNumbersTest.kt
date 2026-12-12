package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A number or a boolean that may be null writes its digits, `true`, `false` or `null` into a Datastar expression: none of
 * them can end a string or run code, so it is let be as one that cannot be null is (#497).
 */
class NullableNumbersTest {
    private val head = "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n"

    private fun told(
        body: String,
        typed: Map<String, String> = emptyMap(),
    ): List<String> {
        val src = head + body + "\n"
        val answer = { start: Int, end: Int ->
            typed[src.substring(start, end).trim('$', '{', '}')]?.let { ValueAnswer(it) }
        }
        val source = Source(src, SourceLanguage.KOTLIN, valueAnswer = if (typed.isEmpty()) null else answer)
        return Analyzer().analyzeKotlin(source).map { "${it.code.id} ${src.substring(it.start, it.end)}" }
    }

    @Test
    fun `a nullable number or boolean the file declares is let be`() {
        for (type in listOf("Int?", "Long?", "Double?", "Boolean?")) {
            assertEquals(emptyList(), told("fun FlowContent.f(n: $type) = button { dataOnClick(\"go(\${n}, '\$n')\") }"), type)
        }
    }

    @Test
    fun `a String that may be null is still warned of`() {
        val body = "fun FlowContent.f(s: String?) = button { dataOnClick(\"go('\$s')\") }"
        assertEquals(listOf("unsafe-interpolation \$s"), told(body))
    }

    @Test
    fun `a nullable number an editor types is let be`() {
        val body = "fun FlowContent.f(n: Int?) = button { dataOnClick(\"go(\${n}, '\$n')\") }"
        assertEquals(emptyList(), told(body, mapOf("n" to "kotlin.Int?")))
    }
}
