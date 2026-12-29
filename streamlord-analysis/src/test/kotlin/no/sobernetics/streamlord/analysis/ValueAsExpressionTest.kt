package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `value-as-expression`, an expression handed whole to a DSL call that is no literal, beyond what the corpus in
 * `corpus/kotlin-value-as-expression.json` holds for both editors: what a host that types the file silences, and that the
 * fix leaves nothing to warn of. That the check fails on it is ValueAsExpressionJvmTest's.
 */
class ValueAsExpressionTest {
    private val analyzer = Analyzer()

    private val head = "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n"

    private fun codes(source: Source) = analyzer.analyzeKotlin(source).map { it.code }

    @Test
    fun `a host that answers the value a constant silences it, and one that answers a String does not`() {
        val src = head + "fun FlowContent.f() = span { dataText(Labels.greeting) }\n"
        val at = src.indexOf("Labels.greeting")
        val read = Source(src, SourceLanguage.KOTLIN, modules = Modules.known(core = true, htmlDsl = true))
        assertEquals(listOf(IssueCode.VALUE_AS_EXPRESSION), codes(read))
        assertEquals(listOf("Labels.greeting"), analyzer.valueQuestions(read).map { src.substring(it.start, it.end) })

        fun answered(answer: ValueAnswer) = read.copy(valueAnswer = { s, e -> answer.takeIf { s == at && e == at + 15 } })
        assertEquals(emptyList(), codes(answered(ValueAnswer("kotlin.String", constant = true))))
        assertEquals(listOf(IssueCode.VALUE_AS_EXPRESSION), codes(answered(ValueAnswer("kotlin.String"))))
    }

    @Test
    fun `a call the host finds declared outside the DSL is no helper of Streamlord's`() {
        val src = head + "fun FlowContent.f(url: String) = button { dataOnClick(post(url)) }\n"
        val at = src.indexOf("post(url)")
        val read = Source(src, SourceLanguage.KOTLIN, modules = Modules.known(core = true, htmlDsl = true))
        val elsewhere = ValueAnswer("kotlin.String", declaration = "package acme\n")
        val dsl = ValueAnswer("kotlin.String", declaration = "package no.sobernetics.streamlord.html\n")

        fun answered(answer: ValueAnswer) = read.copy(valueAnswer = { s, e -> answer.takeIf { s == at && e == at + 9 } })
        assertEquals(emptyList(), codes(read))
        assertEquals(listOf(IssueCode.VALUE_AS_EXPRESSION), codes(answered(elsewhere)))
        assertEquals(emptyList(), codes(answered(dsl)))
    }

    @Test
    fun `the source after the fix gives no finding`() {
        val src =
            head + "fun FlowContent.f(userName: String, text: String) = span {\n    dataText(userName)\n    dataAttr(\"title\", text)\n}\n"
        var fixed = src
        while (true) {
            val issue = analyzer.analyzeKotlin(fixed).firstOrNull { it.code == IssueCode.VALUE_AS_EXPRESSION } ?: break
            val fix = issue.fixes.single()
            assertTrue(!fix.preferred, "the attribute is the author's choice")
            fixed = fix.apply(fixed)
        }
        assertEquals(emptyList(), analyzer.analyzeKotlin(fixed).map { it.code })
        assertTrue("attributes[\"data-user-name\"] = userName" in fixed && "attributes[\"data-text-value\"] = text" in fixed, fixed)
    }

    @Test
    fun `no name a value is moved into is one the analysis finds something to say about`() {
        val catalog = Catalog.default
        val names =
            catalog.attributes.flatMap { a ->
                listOf(a.name, a.name + "s", a.name.dropLast(1), a.name + "-name", a.name + "-value", a.name + "-click")
            } + catalog.domEvents.map { "on" + it.name.replaceFirstChar(Char::uppercaseChar) } +
                listOf("star", "starSignals", "user", "displayName")
        for (prefix in listOf("data-", "data-star-", "data-x-")) {
            for (name in names) {
                val own = catalog.datasetAttribute(name, prefix)
                for (value in listOf("{{ $name }}", "x = 1", "1")) {
                    val html = "<p data-$own=\"$value\"></p>"
                    assertEquals(
                        emptyList(),
                        analyzer.analyzeHtml(Source(html, SourceLanguage.HTML, prefix = prefix)).map { it.message },
                        html,
                    )
                }
            }
        }
        assertEquals("display-name", catalog.datasetAttribute("displayName", "data-"))
        assertEquals("text-value", catalog.datasetAttribute("text", "data-"))
        assertEquals("value-signals", catalog.datasetAttribute("signals", "data-"))
    }
}
