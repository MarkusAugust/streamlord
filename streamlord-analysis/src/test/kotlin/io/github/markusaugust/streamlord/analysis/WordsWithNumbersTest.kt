package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * By text alone, a `val` set to the author's words and numbers the file shows, `"row-${row.id}"`, is the author's own: a
 * template of it in a Datastar expression is let be, where text from outside is told of.
 */
class WordsWithNumbersTest {
    private val head =
        "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\nclass Row(val id: Long, val name: String)\n"

    private fun shown(body: String): List<String> {
        val src = head + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN)).sortedBy { it.start }.map {
            "${it.code.id} ${src.substring(it.start, it.end)}"
        }
    }

    /** A `val id` set to [value], written into the URL of an action. */
    private fun inAction(value: String) =
        "fun FlowContent.f(row: Row, n: Int) { val id = \"$value\"; div { dataOnClick(\"@get('/r/\$id')\") } }\n"

    @Test
    fun `words and numbers the file shows are the author's own`() {
        assertEquals(emptyList(), shown(inAction("row-\${row.id}")))
        assertEquals(emptyList(), shown(inAction("row-\$n-\${n + 1}")))
    }

    @Test
    fun `text from outside, markup or a quote in it is still told of`() {
        assertEquals(listOf("unsafe-interpolation \$id"), shown(inAction("row-\${row.name}")))
        assertEquals(listOf("unsafe-interpolation \$id"), shown(inAction("<b>\${row.id}")))
        assertEquals(listOf("unsafe-interpolation \$id"), shown(inAction("a\\\" \${row.id}")))
    }

    @Test
    fun `a branch of if or the left of an elvis is read as the template reads it`() {
        assertEquals(emptyList(), shown(inAction("row-\${if (n > 0) n else 0}")))
        assertEquals(emptyList(), shown(inAction("row-\${row.id ?: 0}")))
        assertEquals(listOf("unsafe-interpolation \$id"), shown(inAction("row-\${if (n > 0) row.name else \"x\"}")))
    }

    @Test
    fun `a val that shadows a name in its own value reads the outer name, as Kotlin does`() {
        val long = "fun FlowContent.f(id: Long) { val id = \"row-\$id\"; div { dataOnClick(\"@get('/r/\$id')\") } }\n"
        assertEquals(emptyList(), shown(long))
        val text = "fun FlowContent.f(id: String) { val id = \"row-\$id\"; div { dataOnClick(\"@get('/r/\$id')\") } }\n"
        assertEquals(listOf("unsafe-interpolation \$id"), shown(text))
    }

    @Test
    fun `a property that names itself, or two that name each other, ends`() {
        val ctor =
            "class C(label: String) { val label = \"x-\$label\"; " +
                "fun FlowContent.f() = div { dataOnClick(\"@get('/r/\$label')\") } }\n"
        assertEquals(listOf("unsafe-interpolation \$label"), shown(ctor))
        val pair = "val a = \"x\$b\"\nval b = \"y\$a\"\nfun FlowContent.f() = div { dataOnClick(\"@get('/r/\$a')\") }\n"
        assertEquals(listOf("unsafe-interpolation \$a"), shown(pair))
    }

    @Test
    fun `a name a when declares is read in its branch`() {
        val src =
            "class Other(val id: String)\nfun FlowContent.f(row: Row, x: Any) {\n" +
                "    val id = when (val row = x as Other) { else -> \"r-\${row.id}\" }\n" +
                "    div { dataOnClick(\"@get('/r/\$id')\") }\n}\n"
        assertEquals(listOf("unsafe-interpolation \$id"), shown(src))
    }

    @Test
    fun `a chain of such vals is read in a bounded time`() {
        val chain = (1..20).joinToString("\n") { "    val a$it = \"\${'$'}{a${it - 1}}-\${'$'}{a${it - 1}}\"" }
        val src = "fun FlowContent.f(s: String) {\n    val a0 = \"x\$s\"\n$chain\n    div { dataOnClick(\"@get('/r/\$a20')\") }\n}\n"
        val started = TimeSource.Monotonic.markNow()
        shown(src)
        val took = started.elapsedNow()
        assertTrue(took.inWholeMilliseconds < 2_000, "took $took")
    }

    @Test
    fun `markup or a quote written in a template of the literal is no own word`() {
        assertEquals(listOf("unsafe-interpolation \$id"), shown(inAction("\${\"<b>\"}-\$n")))
        assertEquals(listOf("unsafe-interpolation \$id"), shown(inAction("\${'\"'} onclick=\$n")))
    }
}
