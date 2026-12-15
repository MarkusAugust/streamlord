package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** A comment in a template's code is no part of the value: `${a /* note */}` is `a`, read by the text alone (#501). */
class TemplateCommentTest {
    private fun told(value: String): List<String> {
        val src =
            "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n" +
                "fun FlowContent.f(a: Int, q: String, u: User) = button { dataOnClick(\"go($value)\") }\n"
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN)).map {
            "${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    @Test
    fun `a number with a comment beside it is a number`() {
        assertEquals(emptyList(), told("\${a /* note */}"))
        assertEquals(emptyList(), told("\${/* note */ a}"))
    }

    @Test
    fun `a comment is read past before the value is split, and a chain beside one is a hint as without it`() {
        assertEquals(emptyList(), told("\${a /* or ?: 0 */}"))
        assertEquals(emptyList(), told("\${/* x */ if (a > 0) 1 else 2}"))
        assertEquals(listOf("hint"), told("\${u.id /* x */}").map { it.substringBefore(' ') })
    }

    @Test
    fun `a String with a comment beside it is still a String`() {
        assertEquals(listOf("warning \${q /* note */}"), told("'\${q /* note */}'"))
    }
}
