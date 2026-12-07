package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** By text alone, a call of the file's own function declared to give Html gives Html, as Kotlin's grammar says it does. */
class OwnHtmlFunctionTest {
    private val head =
        "import io.github.markusaugust.streamlord.core.domain.Html\nimport io.github.markusaugust.streamlord.core.domain.interpolate\n"

    private fun shown(body: String): List<String> {
        val src = head + body
        return Analyzer()
            .analyzeKotlin(Source(src, SourceLanguage.KOTLIN))
            .sortedBy {
                it.start
            }.map { "${it.code.id} ${src.substring(it.start, it.end)}" }
    }

    private val part = "fun part(q: String): Html = interpolate(\"<b>%s</b>\", q)\n"

    @Test
    fun `a function of the file declared to give Html gives Html, before or after the call`() {
        assertEquals(emptyList(), shown("fun page(q: String): Html = interpolate { \"<div>\${+part(q)}</div>\" }\n$part"))
        assertEquals(emptyList(), shown(part + "fun page(q: String): Html = interpolate { \"<div>\${+part(q)}</div>\" }\n"))
        assertEquals(emptyList(), shown(part + "fun page(q: String): Html = interpolate(\"<div>%s</div>\", part(q))\n"))
    }

    @Test
    fun `a call with brackets in brackets and a bracket in a literal among its arguments is still the call`() {
        val two = "fun part(q: Int, s: String): Html = interpolate(\"<b>%s</b>\", s)\nfun f(x: Int) = x\nfun g(x: Int) = x\n"
        assertEquals(emptyList(), shown(two + "fun page(): Html = interpolate { \"<div>\${+part(f(g(1)), \")\")}</div>\" }\n"))
        assertEquals(emptyList(), shown(two + "fun page(): Html = interpolate(\"<div>%s</div>\", part(f(g(1)), \")\"))\n"))
    }

    @Test
    fun `a val set to such a call gives Html`() {
        assertEquals(
            emptyList(),
            shown(part + "fun page(q: String): Html {\n    val made = part(q)\n    return interpolate(\"<div>%s</div>\", made)\n}\n"),
        )
    }

    @Test
    fun `a function declared to give a String that holds markup is told of`() {
        val text = "fun part(q: String): String = \"<b>\" + q + \"</b>\"\n"
        assertEquals(
            listOf("unescaped-interpolation q", "interpolate-template %s"),
            shown(text + "fun page(q: String): Html = interpolate(\"<div>%s</div>\", part(q))\n"),
        )
    }

    @Test
    fun `a call a name imported from elsewhere or a function on a receiver may mean is not read`() {
        fun severities(body: String): List<String> {
            val src = head + body
            return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN)).sortedBy { it.start }.map {
                "${it.code.id} ${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
            }
        }
        val page = "fun page(): String {\n    val n = count()\n    return \"<div>\$n</div><td colspan=\$n>x</td>\"\n}\n"
        val told = listOf("unescaped-interpolation hint \$n", "unsafe-interpolation warning \$n")
        assertEquals(told, severities("import lib.count\nfun count(): Int = 1\n$page"))
        assertEquals(told, severities("class Box\nfun Box.count(): Int = 1\nfun count(): Int = 1\n$page"))
    }
}
