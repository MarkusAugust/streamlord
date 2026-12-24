package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * An expression joined from literals with `+`, as a long one is written over several lines. The analysis
 * reads it as the one string Kotlin makes of it, wherever it reads a literal that stands alone: in
 * `attributes["data-..."] = ...`, in a DSL call and in an option. A value joined between the literals is
 * read as a template is, so what may stand there is what may stand in `${...}`. Each finding, read,
 * token and completion lands in the literal it is about.
 */
class JoinedExpressionsTest {
    private val analyzer = Analyzer()
    private val d = "\$"

    private fun judged(src: String): List<Pair<String, IssueCode>> =
        analyzer.analyzeKotlin(src).map {
            src.substring(it.start, it.end) to
                it.code
        }

    private val form =
        """
        import kotlinx.html.*

        fun FORM.order() {
            attributes["data-on:datastar-fetch"] =
                "evt.detail.el === el && ['error', 'retries-failed'].includes(evt.detail.type) && " +
                "!el.querySelector('[aria-invalid=true]') && " +
                "(document.getElementById('order-errors').hidden = true)"
            attributes["data-on:mousedown"] = "evt.target.closest('button') && " + "evt.preventDefault()"
        }
        """.trimIndent()

    @Test
    fun `a joined expression that is right gives nothing`() {
        assertEquals(emptyList(), judged(form))
    }

    @Test
    fun `a slip in any literal of an attribute's joined value is found where it stands`() {
        val src =
            """
            import kotlinx.html.*

            fun DIV.f() {
                attributes["data-on:click"] =
                    "$d{'$d'}open && " +
                    "@pots('/quests')"
            }
            """.trimIndent()
        val found = judged(src)
        assertEquals(listOf(IssueCode.UNKNOWN_ACTION), found.map { it.second })
        assertEquals("pots", found.single().first.removePrefix("@"))
    }

    @Test
    fun `the dollar trap in a later literal of an attribute's joined value is found`() {
        val src = "import kotlinx.html.*\n\nfun DIV.f() { attributes[\"data-on:click\"] = \"evt.preventDefault(); \" + \"${d}count++\" }\n"
        assertEquals(listOf("${d}count" to IssueCode.KOTLIN_INTERPOLATION), judged(src))
    }

    @Test
    fun `a comment after the value is no part of the statement, for one literal and for a chain`() {
        val src =
            "import kotlinx.html.*\n\nfun DIV.f() {\n" +
                "    attributes[\"data-on:click\"] = \"@get('/rides'\" // the closing parenthesis is missing\n" +
                "    attributes[\"data-on:submit\"] =\n" +
                "        \"evt.target.reportValidity() && \" +\n            \"@post('/order'\" /* here too */\n" +
                "}\n"
        assertEquals(listOf(IssueCode.EXPRESSION_SYNTAX, IssueCode.EXPRESSION_SYNTAX), judged(src).map { it.second })
    }

    @Test
    fun `an object a call is handed in joined literals declares its keys`() {
        val files =
            mapOf(
                "src/main/kotlin/app/Page.kt" to
                    "package app\n\nimport no.sobernetics.streamlord.html.*\n\n" +
                    "fun FlowContent.f() { div { dataSignals(\"{towerCount: 0, \" + \"towerName: ''}\") } }\n",
                "src/main/kotlin/app/Routes.kt" to
                    "package app\n\nfun Route.r() { post(\"/t\") { val name = call.readSignals().string(\"towerName\") } }\n",
                "src/main/resources/templates/t.html" to "<p data-text=\"\$towerCount + \$towerName + \$towerNaem\"></p>",
            )
        val found =
            analyzer
                .analyzeProject(MemoryTree(files))
                .filter { it.issue.code == IssueCode.UNKNOWN_SIGNAL || it.issue.code == IssueCode.SIGNAL_NEVER_DECLARED }
                .map { files.getValue(it.path).substring(it.issue.start, it.issue.end) }
        assertEquals(listOf("\$towerNaem"), found)
    }

    @Test
    fun `a value joined between the literals is judged as a template is`() {
        val src =
            "import kotlinx.html.*\n\nfun DIV.f(name: String, n: Int) {\n" +
                "    attributes[\"data-text\"] = \"'Hi ' + \" + name + \" + '!'\"\n" +
                "    attributes[\"data-show\"] = \"$d{'$d'}count > \" + n\n" +
                "}\n"
        assertEquals(listOf("name" to IssueCode.UNSAFE_INTERPOLATION), judged(src))
    }

    @Test
    fun `an attribute whose joined value does not parse says so`() {
        val src = "import kotlinx.html.*\n\nfun DIV.f() { attributes[\"data-text\"] = \"(1 + \" + \"2\" }\n"
        assertEquals(listOf(IssueCode.EXPRESSION_SYNTAX), judged(src).map { it.second })
    }

    @Test
    fun `an option set to a joined expression is judged as one`() {
        val src =
            "import no.sobernetics.streamlord.html.*\n\n" +
                "fun DIV.f() { dataOnClick(post(\"/x\") { payloadExpr = \"{a: 1, \" + \"b: @pots('/y')}\" }) }\n"
        assertEquals(listOf(IssueCode.UNKNOWN_ACTION), judged(src).map { it.second })
    }

    @Test
    fun `the signals a joined value reads are found in the literal each stands in`() {
        val src =
            "import no.sobernetics.streamlord.html.*\n\nfun DIV.f() {\n" +
                "    attributes[\"data-text\"] = \"\\${d}first + \" +\n        \"\\${d}second\"\n" +
                "    dataOnClick(\"\\${d}third = 1; \" + \"\\${d}fourth = 2\")\n" +
                "}\n"
        val reads = analyzer.signalReferences(Source(src, SourceLanguage.KOTLIN)).sortedBy { it.start }
        assertEquals(listOf("first", "second", "third", "fourth"), reads.map { it.name })
        for (r in reads) {
            assertEquals(
                r.name,
                src.substring(r.start, r.end).removePrefix("\\").removePrefix(d),
                "the read of ${r.name} marks it",
            )
        }
    }

    @Test
    fun `each literal of a joined expression is coloured, with the tokens of the whole`() {
        val src =
            "import no.sobernetics.streamlord.html.*\n\nfun DIV.f() {\n" +
                "    attributes[\"data-on:click\"] = \"\\${d}open && \" +\n        \"@post('/quests')\"\n" +
                "    dataOnClick(\"\\${d}busy = true; \" + \"@get('/more')\")\n" +
                "}\n"
        val found =
            analyzer
                .datastarStrings(Source(src, SourceLanguage.KOTLIN, modules = Modules.known(true, true)))
                .filterIsInstance<DatastarString.Expression>()
        val tokens =
            found.map { s ->
                src.substring(s.string.contentStart, s.string.contentEnd) to
                    s.tokens.map { src.substring(it.start, it.end) to it.kind }
            }
        assertEquals(
            listOf(
                "\\${d}open && " to listOf("\\${d}open" to TokenKind.SIGNAL),
                "@post('/quests')" to listOf("@post" to TokenKind.ACTION_BACKEND, "'/quests'" to TokenKind.STRING),
                "\\${d}busy = true; " to listOf("\\${d}busy" to TokenKind.SIGNAL),
                "@get('/more')" to listOf("@get" to TokenKind.ACTION_BACKEND, "'/more'" to TokenKind.STRING),
            ),
            tokens.map { (text, t) ->
                text to t.filter { it.second in setOf(TokenKind.SIGNAL, TokenKind.ACTION_BACKEND, TokenKind.STRING) }
            },
        )
    }

    @Test
    fun `completion in a later literal reads the expression from the first`() {
        val before =
            "import no.sobernetics.streamlord.html.*\n\nfun DIV.f() {\n" +
                "    attributes[\"data-on:click\"] = \"\\${d}open && \" +\n        \"@po"
        val src = "$before('/x')\"\n}\n"
        val at = assertNotNull(analyzer.expressionAtCaret(src, before.length, kotlin = true, prefix = "data-"))
        assertEquals("${d}open && @po", at.before)
        assertEquals("('/x')", at.after)

        val call = "import no.sobernetics.streamlord.html.*\n\nfun DIV.f() { dataOnClick(\"\\${d}busy = true; \" + \"@ge"
        val inCall = assertNotNull(analyzer.expressionAtCaret("$call('/more')\") }\n", call.length, kotlin = true, prefix = "data-"))
        assertEquals("${d}busy = true; @ge", inCall.before)
    }

    @Test
    fun `completion between the literals of a joined expression offers nothing`() {
        val before = "import kotlinx.html.*\n\nfun DIV.f() { attributes[\"data-on:click\"] = \"evt.x && \" +"
        val src = "$before \"evt.y\" }\n"
        assertEquals(null, analyzer.expressionAtCaret(src, before.length, kotlin = true, prefix = "data-"))
    }
}
