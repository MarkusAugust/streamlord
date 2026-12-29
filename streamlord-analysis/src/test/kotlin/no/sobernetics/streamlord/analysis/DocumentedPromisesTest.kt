package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What messages.md promises and two blind tests, reading the documentation alone, found the analysis did not
 * do: each case is the tester's input, and the finding the page says it gets.
 */
class DocumentedPromisesTest {
    private val analyzer = Analyzer()

    private fun kotlin(src: String) = analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.known(true, true)))

    private fun marked(
        src: String,
        issues: List<Issue>,
    ) = issues.map { Triple(it.code, it.severity, src.substring(it.start, it.end)) }

    private val dsl = "import kotlinx.html.*\nimport no.sobernetics.streamlord.html.*\n\n"

    // messages.md, kotlin-interpolation: "Also in an attribute that takes a signal's name, such as data-bind".
    @Test
    fun `the dollar trap in a helper that takes a signal's name has the name as its fix, and is an error where Kotlin has no such value`() {
        for ((params, severity) in listOf("" to Severity.ERROR, "name: String" to Severity.HINT)) {
            for (call in listOf(
                "input { dataBind(\"\$name\") }",
                "button { dataIndicator(\"\$name\") }",
                "div { dataRef(\"\$name\") }",
                "div { dataSignals(\"\$name\", \"0\") }",
            )) {
                val src = "${dsl}fun FlowContent.f($params) { $call }\n"
                val issues = kotlin(src).filter { it.code == IssueCode.KOTLIN_INTERPOLATION }
                assertEquals(listOf(Triple(IssueCode.KOTLIN_INTERPOLATION, severity, "\$name")), marked(src, issues), call)
                val fixed = issues.single().fixes.map { it.apply(src) }
                assertTrue(fixed.any { "(\"name\"" in it }, "$call: $fixed")
            }
        }
        // A number the author wrote is part of the name, as in markup.
        val numbered = "${dsl}fun FlowContent.f(id: Int) { input { dataBind(\"row\${id}\") } }\n"
        assertEquals(
            emptyList(),
            kotlin(numbered).filter {
                it.code == IssueCode.KOTLIN_INTERPOLATION ||
                    it.code == IssueCode.UNSAFE_INTERPOLATION
            },
        )
    }

    // messages.md, unexpected-value: "The attribute takes no value." The attribute that ignores an element is its own.
    @Test
    fun `a value given to data-ignore in the attributes form is told of, though the element is ignored`() {
        val src = "import kotlinx.html.*\n\nfun FlowContent.f() { div { attributes[\"data-ignore\"] = \"true\" } }\n"
        assertEquals(listOf(IssueCode.UNEXPECTED_VALUE), kotlin(src).map { it.code })
    }

    // messages.md, indicator-shared, in a page whose other lines hold a typo of a Datastar attribute.
    @Test
    fun `a misspelt Datastar attribute with a key does not make the page a template`() {
        val html =
            "<div data-signal:count=\"0\"></div>\n" +
                "<button data-indicator:shared data-on:click=\"@get('/a')\">A</button>\n" +
                "<button data-indicator:shared data-on:click=\"@get('/b')\">B</button>\n"
        assertTrue(
            analyzer.analyzeHtml(html).any { it.code == IssueCode.INDICATOR_SHARED },
            analyzer.analyzeHtml(html).map { it.code }.toString(),
        )
        // A template's own directive still makes it one, where a branch may show one element or the other.
        val template = html.replace("data-signal:count=\"0\"", "th:if=\"\${ready}\"")
        assertTrue(analyzer.analyzeHtml(template).none { it.code == IssueCode.INDICATOR_SHARED })
    }

    // messages.md, fetch-event-type: "Quick fix: change to started, finished, error, retrying or retries-failed, whichever is nearest."
    @Test
    fun `a fetch event type that is near none is offered every type Datastar dispatches`() {
        val html = "<div data-on:datastar-fetch=\"evt.detail.type == 'done' && \$busy\"></div>"
        val issue = analyzer.analyzeHtml(html).single { it.code == IssueCode.FETCH_EVENT_TYPE }
        assertEquals(
            listOf("started", "finished", "error", "retrying", "retries-failed").sorted(),
            issue.fixes.map { it.text }.sorted(),
        )
        assertTrue(issue.fixes.none { it.preferred }, "none is nearer than another")
        // One that is near keeps that one alone, as the one to take.
        val near = analyzer.analyzeHtml(html.replace("'done'", "'finshed'")).single { it.code == IssueCode.FETCH_EVENT_TYPE }
        assertEquals(listOf("finished"), near.fixes.map { it.text })
    }

    // messages.md, unsafe-interpolation: "Hint where the editor cannot tell the type of a value written as a plain name".
    @Test
    fun `a value of a type the text cannot tell, in a script, is a hint where no editor answers`() {
        val src =
            "import no.sobernetics.streamlord.core.port.driving.*\n\n" +
                "suspend fun DatastarStream.f(call: ApplicationCall) {\n" +
                "    val name = call.request.queryParameters[\"name\"] ?: \"\"\n" +
                "    executeScript(\"say('Hi \$name')\")\n" +
                "}\n"
        val found = analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS))
        assertEquals(listOf(Triple(IssueCode.UNSAFE_INTERPOLATION, Severity.HINT, "\$name")), marked(src, found))
    }

    private fun codes(body: String): List<Pair<IssueCode, String>> {
        val src = "${dsl}fun FlowContent.f(handler: String, a: Boolean) {\n$body\n}\n"
        val element =
            setOf(
                IssueCode.INDICATOR_WITHOUT_ACTION,
                IssueCode.INDICATOR_SHARED,
                IssueCode.SHOW_WITH_HIDDEN,
                IssueCode.INDICATOR_INVALID_FORM,
                IssueCode.WRONG_ELEMENT,
            )
        return kotlin(src).filter { it.code in element }.map { it.code to src.substring(it.start, it.end) }
    }

    // messages.md's element checks, which the DSL writes the same attributes for as markup does.
    @Test
    fun `an indicator on an element that sends nothing is told of in the DSL`() {
        assertEquals(
            listOf(IssueCode.INDICATOR_WITHOUT_ACTION to "dataIndicator"),
            codes("div { dataIndicator(\"busy\"); button { dataOnClick(get(\"/rides\")) } }"),
        )
        assertEquals(emptyList(), codes("button { dataIndicator(\"busy\"); dataOnClick(get(\"/rides\")) }"))
        assertEquals(emptyList(), codes("button { dataIndicator(\"busy\"); dataOnClick(\"@post('/rides')\") }"))
        // An expression the text cannot read may send one.
        assertEquals(emptyList(), codes("button { dataIndicator(\"busy\"); dataOnClick(handler) }"))
    }

    @Test
    fun `show beside hidden is told of in the DSL`() {
        assertEquals(listOf(IssueCode.SHOW_WITH_HIDDEN to "dataShow"), codes("p { hidden = true; dataShow(signal(\"open\")) }"))
        assertEquals(emptyList(), codes("p { dataShow(signal(\"open\")) }"))
    }

    @Test
    fun `two elements sharing an indicator are told of in the DSL, not two in branches of an if`() {
        val pair =
            "button { dataIndicator(\"busyC\"); dataOnClick(get(\"/a\")) }\n" +
                "button { dataIndicator(\"busyC\"); dataOnClick(get(\"/b\")) }"
        assertEquals(listOf(IssueCode.INDICATOR_SHARED to "dataIndicator"), codes(pair))
        val branches =
            "if (a) button { dataIndicator(\"busyC\"); dataOnClick(get(\"/a\")) }\n" +
                "else button { dataIndicator(\"busyC\"); dataOnClick(get(\"/b\")) }"
        assertEquals(emptyList(), codes(branches))
        val blocks =
            "if (a) { button { dataIndicator(\"busyC\"); dataOnClick(get(\"/a\")) } }\n" +
                "button { dataIndicator(\"busyC\"); dataOnClick(get(\"/b\")) }"
        assertEquals(emptyList(), codes(blocks))
    }

    @Test
    fun `an indicator whose click sends a form is told of in the DSL`() {
        val form =
            "form {\n    input { required = true }\n" +
                "    button { dataIndicator(\"riding\"); dataOnClick(post(\"/ride\") { contentType = FetchOptions.ContentType.FORM }) }\n}"
        assertEquals(listOf(IssueCode.INDICATOR_INVALID_FORM to "dataOnClick"), codes(form))
        val submit =
            "form {\n    dataIndicator(\"riding\")\n" +
                "    dataOnSubmit(post(\"/ride\") { contentType = FetchOptions.ContentType.FORM })\n}"
        assertEquals(emptyList(), codes(submit))
    }

    @Test
    fun `an attribute on an element it does not work on is told of in the DSL`() {
        val src =
            "${dsl}fun page() = createHTML().html { body { dataNonce(\"YWJjMTIz\") } }\n" +
                "fun right() = createHTML().html { dataNonce(\"YWJjMTIz\") }\n"
        assertEquals(
            listOf(IssueCode.WRONG_ELEMENT to "dataNonce"),
            kotlin(src).filter { it.code == IssueCode.WRONG_ELEMENT }.map {
                it.code to
                    src.substring(it.start, it.end)
            },
        )
    }
}
