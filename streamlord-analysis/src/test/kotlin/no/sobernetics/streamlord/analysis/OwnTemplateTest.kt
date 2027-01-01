package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertEquals

/** What is written as code is reported, and what is escaped is not; and long attributes and literals are read in linear time. */
class OwnTemplateTest {
    private var made = 0

    private fun page(line: String) =
        "import no.sobernetics.streamlord.html.*\nimport no.sobernetics.streamlord.html.pro.*\n" +
            "fun FlowContent.f(name: String, n: Int) {\n    $line\n}\n// ${made++}\n"

    private fun codes(line: String) = Analyzer().analyzeKotlin(page(line)).map { it.code }

    @Test
    fun `a helper that writes its argument as code is reported in a template`() {
        for (call in listOf(
            "fit(name, 0, 1, 0, 1)",
            "intl(IntlType.NUMBER, name)",
            "intl(IntlType.NUMBER, value = name)",
            "get(\"/x\") { headerExprs = mapOf(\"X\" to name) }",
            "get(\"/x\", options = { headerExprs = mapOf(\"X\" to name) })",
            "get(\"/x\") { with(this) { selectorExpr /* c */ = name } }",
            "get(\"/x\") { ::payloadExpr.set(name) }",
            "get(\"/x\") { opts(name) }",
            "statements(get(\"/x\") { opts(name) })",
            "setExpr(\"q\", name)",
        )) {
            assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION), codes("dataText(\"\\\$a + \${$call}\")"), call)
        }
    }

    @Test
    fun `a helper that escapes its argument is not reported in a template`() {
        for (call in listOf("js(name)", "set(\"q\", name)", "get(\"/x/\$name\")", "post(\"/x\") { selector = name }", "clipboard(name)")) {
            assertEquals(emptyList(), codes("dataOnClick(\"a(); \${$call}\")"), call)
        }
    }

    @Test
    fun `the advice for a value of Kotlin's own is no injection`() {
        fun message(name: String) =
            Analyzer()
                .analyzeKotlin(page("dataText(\"\$$name\"); dataSignals(\"$name\", $name)"))
                .first {
                    it.code ==
                        IssueCode.KOTLIN_INTERPOLATION
                }.message
        assertEquals(true, message("name").endsWith("or js(name) if you mean Kotlin's value."), message("name"))
        assertEquals(true, message("n").endsWith("or n.toString() if you mean Kotlin's value."), message("n"))
    }

    @Test
    fun `an end of a script in code is found after one in a string`() {
        val src = "suspend fun DatastarStream.f() {\n    executeScript(\"x = '</script>'; </script>\")\n}\n"
        val issue = Analyzer().analyzeKotlin(src).single { it.code == IssueCode.SCRIPT_CLOSE }
        assertEquals(src.lastIndexOf("</script"), issue.start)
    }

    @Test
    fun `a key the DSL accepts is not refused`() {
        for (call in listOf("dataStyle(\"WebkitX_\", \"1\")", "dataStyle(\"background-Color_\", \"1\")")) {
            assertEquals(emptyList(), codes(call).filter { it == IssueCode.KEY_REFUSED }, call)
        }
        val named = Analyzer().analyzeKotlin(page("dataStyle(\"--my-Color\", \"1\")")).first { it.code == IssueCode.KEY_REFUSED }
        assertEquals(true, "Name it --my-color," in named.message, named.message)
        // A storage key keeps what 1.0.0-rc1 stored it under.
        assertEquals("o-auth", wireKey("oAuth", Catalog.default.attributes.first { it.name == "persist" }, null))
    }

    @Test
    fun `no fix puts code behind a line comment`() {
        val issue = Analyzer().analyzeHtml("<div hidden data-show=\"\$a // c\"></div>").first { it.code == IssueCode.SHOW_WITH_HIDDEN }
        assertEquals(emptyList(), issue.fixes)
        assertEquals(true, "// c" !in issue.message, issue.message)
    }

    @Test
    fun `a signal named by dollars alone gets no empty advice`() {
        val issues = Analyzer().analyzeHtml("<input data-bind=\"$$\">")
        assertEquals(emptyList(), issues.filter { "Write ." in it.message || it.message.endsWith("Write") }.map { it.message })
    }

    @Test
    fun `many parts, templates and signals are read in time that grows with them`() {
        assertGrowsLinearly("unknown modifiers", 1_000, { n: Int -> "<p data-class:a${"__b".repeat(n)}=\"x\" id=\"${made++}\"></p>" }) {
            Analyzer().analyzeHtml(it)
        }
        assertGrowsLinearly("numbers", 1_000, { n: Int -> page("dataText(\"\$n${" + \$n".repeat(n)}\")") }) { Analyzer().analyzeKotlin(it) }
        assertGrowsLinearly("a request's parts", 1_000, { n: Int -> page("dataOnClick(\"@get('/x${"/\${name}".repeat(n)}')\")") }) {
            Analyzer().analyzeKotlin(it)
        }
        assertGrowsLinearly("names bound", 500, { n: Int ->
            "<p id=\"${made++}\" data-on:click=\"${(1..n).joinToString(" ") { "let a$it = 1; \$x-a$it;" }}\"></p>"
        }) { Analyzer().analyzeHtml(it) }
    }
}
