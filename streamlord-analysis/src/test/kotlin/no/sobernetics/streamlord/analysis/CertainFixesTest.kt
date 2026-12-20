package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Which fixes are the one right answer, which a build's `--fix` makes unasked: one that only removes or moves what cannot be
 * meant, or writes what a setting or the text itself says. A fix that guesses a name, picks a value, or is one of several, is
 * the author's to choose, and stays a suggestion.
 */
class CertainFixesTest {
    private val analyzer = Analyzer()

    private fun certain(issues: List<Issue>): List<String> =
        issues.map { issue -> issue.code.id + ": " + issue.fixes.joinToString { it.title + if (it.certain) " (certain)" else "" } }

    private fun html(
        source: String,
        prefix: String = "data-",
    ) = certain(analyzer.analyzeHtml(source, prefix))

    @Test
    fun `a fix that removes, moves or writes what the text itself says is certain`() {
        assertEquals(listOf("action-space: Remove the space (certain)"), html("""<button data-on:click="@get ('/rides')"></button>"""))
        assertEquals(listOf("signal-name: Change to user (certain)"), html("""<input data-bind="${'$'}user">"""))
        assertEquals(
            listOf("indicator-order: Move data-indicator before data-init (certain)"),
            html("""<div data-init="@get('/rides')" data-indicator:busy></div>"""),
        )
        assertEquals(
            listOf("filter-pattern: Change to /^user/i (certain)"),
            html("""<div data-on-signal-patch="@get('/save')" data-on-signal-patch-filter="{include: '/^user/i'}"></div>"""),
        )
        assertEquals(
            listOf("prefix-mismatch: Change to data-star-on:click (certain)"),
            html("""<button data-on:click="@get('/rides')"></button>""", "data-star-"),
        )
    }

    @Test
    fun `the dollar trap in a name taken has one right answer, and in an expression it has several`() {
        val dsl = "import no.sobernetics.streamlord.html.*\n"
        val name = dsl + "fun kotlinx.html.INPUT.f(query: String) { dataBind(\"${'$'}query\") }\n"
        assertEquals(listOf("kotlin-interpolation: Write query (certain)"), certain(analyzer.analyzeKotlin(name)))
        val expression = dsl + "fun kotlinx.html.BUTTON.f(count: Int) { dataOnClick(\"${'$'}count++\") }\n"
        val fixes = analyzer.analyzeKotlin(expression).single().fixes
        assertEquals(emptyList(), fixes.filter { it.certain }, fixes.toString())
    }

    @Test
    fun `a fix that guesses a name or picks a value is no certain one`() {
        for (source in listOf(
            """<button data-on:click="@gte('/rides')"></button>""",
            """<button data-onn:click="@get('/rides')"></button>""",
            """<input data-on:input__debounce="@get('/search')">""",
        )) {
            val issues = analyzer.analyzeHtml(source)
            assertEquals(true, issues.flatMap { it.fixes }.isNotEmpty(), source)
            assertEquals(emptyList(), issues.flatMap { it.fixes }.filter { it.certain }, source)
        }
    }
}
