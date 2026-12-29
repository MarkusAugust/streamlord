package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The titles of the quick fixes, each marked when it may not be preferred, and the links of the issues against `cases/fixes.json`; the source
 * each fix leaves is in the shared corpus.
 */
class FixesTest {
    private val analyzer = Analyzer()

    private fun line(
        code: String?,
        text: String,
        titles: List<String>,
        link: String?,
    ) = "$code $text" + titles.joinToString("") { "\n  fix: $it" } + (link?.let { "\n  link: $it" } ?: "")

    @Test
    fun `titles each fix and links each issue as the shared cases say`() {
        val cases = sharedCases("fixes.json")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val source = case.string("source")!!
            val expected = case.array("issues")!!.objects()
            val issues =
                when (case.string("language")) {
                    "expression" -> analyzer.validateExpression(source)
                    "html" -> analyzer.analyzeHtml(source)
                    else -> analyzer.analyzeKotlin(source)
                }
            val seen =
                issues.sortedWith(compareBy({ it.start }, { it.end }, { it.code.id })).mapIndexed { n, i ->
                    val link = i.link.takeIf { expected.getOrNull(n)?.string("link") != null }
                    line(
                        i.code.id,
                        source.substring(i.start, i.end),
                        i.fixes.map { it.title + if (it.preferred) "" else " (not preferred)" },
                        link,
                    )
                }
            val wanted = expected.map { line(it.string("code"), it.string("text")!!, it.array("titles")!!.strings(), it.string("link")) }
            assertEquals(wanted, seen, case.string("name"))
        }
    }

    /** The message and the titles of the fixes of the one issue in [source]. */
    private fun trap(source: String): Pair<String, List<String>> {
        val issue = analyzer.analyzeKotlin(source).single()
        assertEquals(IssueCode.KOTLIN_INTERPOLATION, issue.code)
        return issue.message to issue.fixes.map { it.title }
    }

    @Test
    fun `the message of a swallowed signal advises the helper its first fix writes`() {
        val advised =
            mapOf(
                "dataText(\"\$count\")" to "signal(\"count\")",
                "dataText(\"\$user.name\")" to "signal(\"user.name\")",
                "dataOnClick(\"\$count++\")" to "increment(\"count\")",
                "dataOnClick(\"\$count--\")" to "decrement(\"count\")",
                "dataShow(\"!\$open\")" to "not(\"open\")",
            )
        for ((source, helper) in advised) {
            val name =
                if ("open" in source) {
                    "open"
                } else if ("user" in source) {
                    "user"
                } else {
                    "count"
                }
            val (message, fixes) = trap(source)
            assertEquals(
                "Kotlin fills in \$$name here, so the browser never gets the signal. Write $helper instead of the string.",
                message,
            )
            assertEquals("Use $helper", fixes.first())
        }
    }

    @Test
    fun `where no helper says it the message advises the literal and the escape its fixes write`() {
        val (message, fixes) = trap("dataOnClick(\"\$count + 1\")")
        assertEquals(
            "Kotlin fills in \$count here, so the browser never gets the signal. " +
                "Make the string a \$\$\"...\" literal (Kotlin 2.2+), or escape the dollar as \\\$count.",
            message,
        )
        assertEquals(listOf("Make it a \$\$ literal, where \$count is a signal", "Escape as \\\$count"), fixes)
    }

    @Test
    fun `a raw string is offered the escape that works in one`() {
        val (message, fixes) = trap("dataOnClick(\"\"\"\$count + 1\"\"\")")
        assertTrue(message.endsWith("or escape the dollar as \${'\$'}count."), message)
        assertEquals(listOf("Escape as \${'\$'}count"), fixes.filter { it.startsWith("Escape") })
    }

    /** What each fix of the first issue in [source] leaves, but the helper's. */
    private fun rewritten(source: String): List<String> =
        analyzer
            .analyzeKotlin(source)
            .first()
            .fixes
            .filterNot { it.title.startsWith("Use ") }
            .map { it.apply(source) }

    @Test
    fun `a literal made for signals makes every swallowed name in it a signal and leaves a value of the server's`() {
        assertEquals("dataOnClick(\$\$\"\$a + \$b\")", rewritten("dataOnClick(\"\$a + \$b\")").first())
        assertEquals("dataOnClick(\$\$\"\$open = !\$open\")", rewritten("dataOnClick(\"\$open = !\$open\")").first())
        assertEquals(
            "dataOnClick(\$\$\"\$a && @get('/x/\$\$id')\")",
            rewritten("dataOnClick(\"\$a && @get('/x/\$id')\")").first(),
        )
    }

    @Test
    fun `the escape reaches every reading of the same signal`() {
        assertEquals("dataOnClick(\"\\\$open = !\\\$open\")", rewritten("dataOnClick(\"\$open = !\$open\")").last())
    }
}
