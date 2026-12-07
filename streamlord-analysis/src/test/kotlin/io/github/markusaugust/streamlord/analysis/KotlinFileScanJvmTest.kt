package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * Each of these went through every literal, `Trusted` or call of the file for each site. They run on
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
    private fun withInterpolate(body: (Int) -> String) =
        { n: Int -> "package p${copy++}\nimport $DOMAIN.Trusted\nimport $DOMAIN.interpolate\n" + body(n) }

    // Functions of one line each, the line written by [line] for the function's number, each with literals of its own
    // after it, [padding] of them, which every lookup over the whole file would go through.
    // The sizes below fail without an index of the file, but the last grows only about five times without that of
    // markedTrustedLiteral.
    private fun functions(
        padding: Int,
        line: (Int) -> String,
    ) = withInterpolate { n -> (0 until n).joinToString("\n") { line(it) + "\nval s$it = listOf(${"\"a\", ".repeat(padding)})" } }

    @Test
    fun `each literal is told whether it stands in a Trusted without going through every Trusted and block of the file`() {
        grows(
            "functions with a block and Trusted calls each",
            96,
            functions(0) {
                "fun f$it(x: String) = interpolate { \"<p>\${+x}</p>\" } + Trusted(\"<p>\$x</p>\").text + listOf(" +
                    "Trusted(\"a\"), ".repeat(16) + ")"
            },
        )
    }

    @Test
    fun `each placeholder call in a block, and each value handed to it, finds what it reads without going through the file`() {
        grows(
            "functions with a placeholder call in a block each",
            64,
            functions(128) { "fun f$it(x: String) = interpolate { \"<p>\${interpolate(\"<b>%s %s %s %s</b>\", x, x, x, x)}</p>\" }" },
        )
    }

    @Test
    fun `each Trusted handed to a placeholder call in a block finds its literal without going through the file`() {
        grows(
            "functions with a marked Trusted handed to a placeholder call in a block each",
            96,
            functions(64) { "fun f$it(x: String) = interpolate { \"<p>\${interpolate(\"<i>%s</i>\", Trusted(\"<b>\${+x}</b>\"))}</p>\" }" },
        )
    }

    @Test
    fun `a file past the lexing kept between questions is not lexed again for each call when the whole of it is checked`() {
        val keepsNothing = Analyzer().apply { lexCacheCap = 0 }
        assertGrowsLinearly(
            "functions with a marked Trusted handed to a placeholder call in a block each, none of their lexing kept",
            96,
            functions(64) { "fun f$it(x: String) = interpolate { \"<p>\${interpolate(\"<i>%s</i>\", Trusted(\"<b>\${+x}</b>\"))}</p>\" }" },
        ) { keepsNothing.analyzeKotlin(it) }
    }

    @Test
    fun `a file past the lexing kept between questions is not lexed again for each of its Datastar strings`() {
        val keepsNothing = Analyzer().apply { lexCacheCap = 0 }
        assertGrowsLinearly(
            "functions with a placeholder call each, none of their lexing kept",
            400,
            withInterpolate { n -> (0 until n).joinToString("\n") { "fun f$it(x: String) = interpolate(\"%s items\", x)" } },
        ) { keepsNothing.datastarStrings(Source(it, SourceLanguage.KOTLIN)) }
    }

    @Test
    fun `a file past the lexing kept between questions is not kept once its reading is done`() {
        val keepsLittle = Analyzer().apply { lexCacheCap = 16 }
        val src = "fun f(x: String) = interpolate { \"<p>\${+x}</p>\" }\n"
        keepsLittle.analyzeKotlin(src)
        assertNotSame(keepsLittle.lex(src), keepsLittle.lex(src))
        val keepsAll = Analyzer()
        keepsAll.analyzeKotlin(src)
        assertSame(keepsAll.lex(src), keepsAll.lex(src))
    }
}
