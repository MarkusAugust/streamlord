package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A `val` set to the author's own words, `if (late) "row late" else "row"`, is as safe in a Datastar expression as the words
 * are, as IntelliJ has it with the type of every value and as VS Code has it by the text alone; text from outside, a `var` and
 * a word with a quote in it are not.
 */
class OwnWordsTest {
    private val analyzer = Analyzer()

    private fun told(
        body: String,
        types: Boolean,
    ): List<String> {
        val src =
            "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n" +
                "fun FlowContent.f(q: String, late: Boolean) {\n$body\n    tr { dataOnClick(\"go('\$css')\") }\n}\n"
        // As the editor finds it: a String, declared where the file sets it.
        val declared = Regex("""(?:val|var) css =""").find(src)?.let { it.range.first + it.value.indexOf("css") }
        val answer: ((Int, Int) -> ValueAnswer?)? = if (types) { _, _ -> ValueAnswer("kotlin.String", declaredAt = declared) } else null
        return analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, valueAnswer = answer)).sortedBy { it.start }.map {
            "${it.code.id} ${src.substring(it.start, it.end)}"
        }
    }

    @Test
    fun `a val that is one of the author's own words is as safe as they are`() {
        for (types in listOf(true, false)) {
            for (set in listOf("if (late) \"row late\" else \"row\"", "when { late -> \"row late\"\n else -> \"row\" }", "\"row\"")) {
                assertEquals(emptyList(), told("    val css = $set", types), "$set, types $types")
            }
            for (set in listOf("val css = if (late) \"row late\" else q", "var css = if (late) \"row late\" else \"row\"", "val css = q")) {
                assertEquals(listOf("unsafe-interpolation \$css"), told("    $set", types), "$set, types $types")
            }
            assertEquals(listOf("unsafe-interpolation \$css"), told("    val css = \"5\\\" tall\"", types), "a quote, types $types")
        }
    }
}
