package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Inside a Datastar expression or a script, markup is text like any other: a value the text shows to be markup, an HTML
 * literal, kotlinx.html's builders or a mark of the language, is judged as its twin of the same shape that holds no tag.
 */
class MarkupIsTextTest {
    private val head =
        "import io.github.markusaugust.streamlord.html.*\nimport io.github.markusaugust.streamlord.core.port.driving.DatastarStream\n" +
            "import kotlinx.html.*\nimport kotlinx.html.stream.createHTML\nimport org.intellij.lang.annotations.Language\n"

    private fun told(body: String): List<String> {
        val src = head + body + "\n"
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN)).map {
            "${it.code.id} ${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    /** Each pair of a value that is markup and its twin that is not, set to a `val` read in an expression or a script. */
    private val twins =
        listOf(
            "\"<b>x</b>\"" to "\"b x\"",
            "\"\"\"<p class=\"a\">x</p>\"\"\"" to "\"\"\"p class=\"a\" x\"\"\"",
            "createHTML().p { +\"x\" }" to "\"x\".repeat(2)",
        )

    @Test
    fun `a val set to markup is judged in an expression as its twin is`() {
        for ((markup, text) in twins) {
            val expression = { v: String -> "fun FlowContent.f() { val page = $v; button { dataOnClick(\"go('\$page')\") } }" }
            assertEquals(told(expression(text)), told(expression(markup)), markup)
        }
    }

    @Test
    fun `a val set to markup is judged in a script as its twin is`() {
        for ((markup, text) in twins) {
            val script = { v: String -> "suspend fun DatastarStream.f() { val page = $v; executeScript(\"el.innerHTML = '\$page'\") }" }
            assertEquals(told(script(text)), told(script(markup)), markup)
        }
    }

    @Test
    fun `a property of a class set to a sum of markup is judged as its twin is`() {
        val card = { left: String, right: String -> "class Card(val name: String) { val label = \"$left\" + name + \"$right\" }\n" }
        val expression = "fun FlowContent.f(c: Card) = button { dataOnClick(\"go('\${c.label}')\") }"
        assertEquals(told(card("b ", " b") + expression), told(card("<b>", "</b>") + expression))
        val script = "suspend fun DatastarStream.f(c: Card) { executeScript(\"show('\${c.label}')\") }"
        assertEquals(told(card("b ", " b") + script), told(card("<b>", "</b>") + script))
    }

    @Test
    fun `a value marked as HTML is judged as one without the mark`() {
        val marked = "@Language(\"HTML\") val page = \"<b>x</b>\"\nfun FlowContent.f() = button { dataOnClick(\"go('\$page')\") }"
        assertEquals(told(marked.replace("@Language(\"HTML\") ", "")), told(marked))
    }
}
