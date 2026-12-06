package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** By text alone, a `val` set to the author's words and numbers the file shows, `"row-${row.id}"`, is the author's own. */
class WordsWithNumbersTest {
    private val head =
        "import io.github.markusaugust.streamlord.core.domain.Html\nimport io.github.markusaugust.streamlord.core.domain.Trusted\n" +
            "import io.github.markusaugust.streamlord.core.domain.interpolate\nclass Row(val id: Long, val name: String)\n"

    private fun shown(body: String): List<String> {
        val src = head + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN)).sortedBy { it.start }.map {
            "${it.code.id} ${src.substring(it.start, it.end)}"
        }
    }

    private fun inTrusted(value: String) =
        "fun f(row: Row, n: Int): Html { val id = \"$value\"; return interpolate { \"<p>\${+Trusted(\"<i id=\\\"\$id\\\"></i>\")}</p>\" } }\n"

    @Test
    fun `words and numbers the file shows are the author's own`() {
        assertEquals(emptyList(), shown(inTrusted("row-\${row.id}")))
        assertEquals(emptyList(), shown(inTrusted("row-\$n-\${n + 1}")))
        assertEquals(
            emptyList(),
            shown("fun f(row: Row): String { val id = \"row-\${row.id}\"; return \"<div id=\\\"\$id\\\"></div>\" }\n"),
        )
    }

    @Test
    fun `text from outside, markup or a quote in it is still told of`() {
        assertEquals(listOf("interpolate-template \$id"), shown(inTrusted("row-\${row.name}")))
        assertEquals(listOf("interpolate-template \$id"), shown(inTrusted("<b>\${row.id}")))
        assertEquals(listOf("interpolate-template \$id"), shown(inTrusted("a\\\" \${row.id}")))
    }

    @Test
    fun `a branch of if or the left of an elvis is read as the template reads it`() {
        assertEquals(emptyList(), shown(inTrusted("row-\${if (n > 0) n else 0}")))
        assertEquals(emptyList(), shown(inTrusted("row-\${row.id ?: 0}")))
        assertEquals(listOf("interpolate-template \$id"), shown(inTrusted("row-\${if (n > 0) row.name else \"x\"}")))
    }

    @Test
    fun `a val that shadows a name in its own value reads the outer name, as Kotlin does`() {
        val long = "fun f(id: Long): String { val id = \"row-\$id\"; return \"<div id=\\\"\$id\\\"></div>\" }\n"
        assertEquals(emptyList(), shown(long))
        val text = "fun f(id: String): String { val id = \"row-\$id\"; return \"<div id=\\\"\$id\\\"></div>\" }\n"
        assertEquals(listOf("unescaped-interpolation \$id"), shown(text))
    }

    @Test
    fun `a property that names itself, or two that name each other, ends`() {
        val ctor = "class C(label: String) { val label = \"x-\$label\"; fun f() = \"<div id=\\\"\$label\\\"></div>\" }\n"
        assertEquals(listOf("unescaped-interpolation \$label"), shown(ctor))
        val pair = "val a = \"x\$b\"\nval b = \"y\$a\"\nfun f() = \"<div id=\\\"\$a\\\"></div>\"\n"
        assertEquals(listOf("unescaped-interpolation \$a"), shown(pair))
    }

    @Test
    fun `a name a when declares is read in its branch`() {
        val src =
            "class Other(val id: String)\nfun f(row: Row, x: Any): String {\n" +
                "    val id = when (val row = x as Other) { else -> \"r-\${row.id}\" }\n" +
                "    return \"<div id=\\\"\$id\\\"></div>\"\n}\n"
        assertEquals(listOf("unescaped-interpolation \$id"), shown(src))
    }

    @Test
    fun `a chain of such vals is read in a bounded time`() {
        val chain = (1..20).joinToString("\n") { "    val a\$it = \"\${'$'}{a\${it - 1}}-\${'$'}{a\${it - 1}}\"" }
        val src = "fun f(s: String): String {\n    val a0 = \"x\$s\"\n\$chain\n    return \"<div id=\\\"\$a20\\\"></div>\"\n}\n"
        val started = TimeSource.Monotonic.markNow()
        shown(src)
        val took = started.elapsedNow()
        assertTrue(took.inWholeMilliseconds < 2_000, "took $took")
    }

    @Test
    fun `markup or a quote written in a template of the literal is no own word`() {
        assertEquals(listOf("interpolate-template \$id"), shown(inTrusted("\${\"<b>\"}-\$n")))
        assertEquals(listOf("interpolate-template \$id"), shown(inTrusted("\${'\"'} onclick=\$n")))
    }
}
