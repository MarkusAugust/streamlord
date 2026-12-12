package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * Each of these lexed or went through every literal or call of the file for each site. They run on
 * the JVM alone: on JS each call costs so much more that a size that fails without the index takes
 * minutes on CI, and a smaller one fails nothing.
 */
class KotlinFileScanJvmTest {
    private val analyzer = Analyzer()
    private var copy = 0

    private fun grows(
        what: String,
        size: Int,
        src: (Int) -> String,
    ) = assertGrowsLinearly(what, size, src) { analyzer.analyzeKotlin(it) }

    // A package of its own each time, so nothing of an earlier pass is cached for it.
    private fun withDsl(body: (Int) -> String) =
        { n: Int -> "package p${copy++}\nimport io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n" + body(n) }

    // Functions of one line each, the line written by [line] for the function's number, each with literals of its own
    // after it, [padding] of them, which every lookup over the whole file would go through.
    private fun functions(
        padding: Int,
        line: (Int) -> String,
    ) = withDsl { n -> (0 until n).joinToString("\n") { line(it) + "\nval s$it = listOf(${"\"a\", ".repeat(padding)})" } }

    @Test
    fun `a file past the lexing kept between questions is not lexed again for each call when the whole of it is checked`() {
        val keepsNothing = Analyzer().apply { lexCacheCap = 0 }
        assertGrowsLinearly(
            "functions with an action whose URL holds a value each, none of their lexing kept",
            96,
            functions(64) { "fun FlowContent.f$it(x: Int) = div { dataOnClick(\"@get('/x/\${x}')\") }" },
        ) { keepsNothing.analyzeKotlin(it) }
    }

    @Test
    fun `a file past the lexing kept between questions is not lexed again for each of its Datastar strings`() {
        val keepsNothing = Analyzer().apply { lexCacheCap = 0 }
        assertGrowsLinearly(
            "functions with a DSL call each, none of their lexing kept",
            400,
            withDsl { n -> (0 until n).joinToString("\n") { "fun FlowContent.f$it() = div { dataText(\"\$count + $it\") }" } },
        ) { keepsNothing.datastarStrings(Source(it, SourceLanguage.KOTLIN)) }
    }

    @Test
    fun `a file past the lexing kept between questions is not kept once its reading is done`() {
        val keepsLittle = Analyzer().apply { lexCacheCap = 16 }
        val src = "fun FlowContent.f() = div { dataText(\"\$count\") }\n"
        keepsLittle.analyzeKotlin(src)
        assertNotSame(keepsLittle.lex(src), keepsLittle.lex(src))
        val keepsAll = Analyzer()
        keepsAll.analyzeKotlin(src)
        assertSame(keepsAll.lex(src), keepsAll.lex(src))
    }
}
