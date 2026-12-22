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
    fun `the dollar trap in a helper that takes a signal's name is an error, with the name as its fix`() {
        for (call in listOf(
            "input { dataBind(\"\$name\") }",
            "button { dataIndicator(\"\$name\") }",
            "div { dataRef(\"\$name\") }",
            "div { dataSignals(\"\$name\", \"0\") }",
        )) {
            val src = "${dsl}fun FlowContent.f(name: String) { $call }\n"
            val issues = kotlin(src).filter { it.code == IssueCode.KOTLIN_INTERPOLATION }
            assertEquals(listOf(Triple(IssueCode.KOTLIN_INTERPOLATION, Severity.ERROR, "\$name")), marked(src, issues), call)
            val fixed = issues.single().fixes.map { it.apply(src) }
            assertTrue(fixed.any { "(\"name\"" in it }, "$call: $fixed")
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

    // messages.md, kotlin-interpolation: "a value that is only part of the name, dataBind("row$i")" stays silent. A blind
    // test wrote it in a loop, where the text gives `i` no type.
    @Test
    fun `a loop's value that is part of a signal's name is silent by the text alone`() {
        for (loop in listOf("for (i in 0..2)", "for (i in 0 until n)", "for (i in rows.indices)", "for (i in rows)")) {
            val src =
                dsl +
                    """
                    fun FlowContent.f(n: Int, rows: List<String>) {
                        $loop {
                            input { dataBind("row${'$'}i") }
                        }
                    }
                    """.trimIndent()
            val marks = kotlin(src).filter { it.code == IssueCode.KOTLIN_INTERPOLATION }
            assertEquals(emptyList(), marks.map { src.substring(it.start, it.end) }, loop)
        }
    }

    // values.md: "With braces, "${count}" is plainly Kotlin's and no signal, so it is judged as any value Kotlin writes in".
    @Test
    fun `a value in braces is judged as a value, not as the dollar trap`() {
        fun codes(declared: String) =
            kotlin(dsl + "fun FlowContent.f($declared) {\n    span { dataText(\"${'$'}{count}\") }\n}\n").map { it.code to it.severity }
        assertEquals(emptyList(), codes("count: Int"))
        assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION to Severity.WARNING), codes("count: String"))
    }

    // markup.md: "A long expression can be split over several lines with `+`, in a helper ... a mistake in any line is
    // marked where it stands". A blind test ended the helper's argument with a comment, its marker, which hid the chain.
    @Test
    fun `a joined expression with a comment after it is read`() {
        fun joined(last: String) =
            dsl +
                """
                fun FlowContent.f(userName: String) {
                    button {
                        dataOnClick(
                            "evt.target.closest('form').reportValidity() && " +
                                $last // a comment
                        )
                    }
                }
                """.trimIndent()
        val broken = joined("\"@post('/order'\"")
        assertEquals(listOf(IssueCode.EXPRESSION_SYNTAX), kotlin(broken).map { it.code }, broken)
        val outside = joined("\"@get('/who/\" + userName + \"')\"")
        val warned = kotlin(outside).filter { it.code == IssueCode.UNSAFE_INTERPOLATION }
        assertEquals(listOf(Triple(IssueCode.UNSAFE_INTERPOLATION, Severity.WARNING, "userName")), marked(outside, warned))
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

    // messages.md, signal-never-declared: "No page declares a signal the server reads through a class
    // (`call.readSignals<Ride>()`)". A blind test looked for it on the read and found nothing there.
    @Test
    fun `a class read no page declares is warned of on the property, in the file that declares the class`() {
        val signals =
            "package app\nimport kotlinx.serialization.Serializable\n\n@Serializable\ndata class Ride(val seats: Int = 0)\n\n" +
                "@Serializable\ndata class Ride2(val wheels: Int = 0)\n"
        val routes =
            "package app\nimport io.ktor.server.routing.post\nimport io.ktor.server.routing.routing\n" +
                "import no.sobernetics.streamlord.ktor.readSignals\nimport no.sobernetics.streamlord.ktor.readSignalsOr\n" +
                "import no.sobernetics.streamlord.ktor.respondDatastar\n\n" +
                "fun Application.routes() {\n    routing {\n" +
                "        post(\"/ride\") {\n            val ride = call.readSignals<Ride>()!!\n" +
                "            call.respondDatastar { patchSignals(\"seatsLeft\" to ride.seats) }\n        }\n" +
                "        post(\"/ride2\") {\n            val wheels = call.readSignalsOr(Ride2())\n" +
                "            call.respondDatastar { patchSignals(\"wheelsLeft\" to wheels.wheels) }\n        }\n" +
                "        post(\"/ride3\") {\n            val r3 = call.readSignals<Ride3>()!!\n" +
                "            call.respondDatastar { patchSignals(\"pedalsLeft\" to r3.pedals) }\n        }\n" +
                "    }\n}\n\nclass Ride3(val pedals: Int = 0)\n"
        val files = mapOf("kotlin/app/Signals.kt" to signals, "kotlin/app/Routes.kt" to routes)
        val found =
            analyzer
                .analyzeProject(MemoryTree(files))
                .filter { it.issue.code == IssueCode.SIGNAL_NEVER_DECLARED }
                .map { Triple(it.path, it.issue.severity, files.getValue(it.path).substring(it.issue.start, it.issue.end)) }
        assertEquals(
            listOf(
                Triple("kotlin/app/Routes.kt", Severity.WARNING, "pedals"),
                Triple("kotlin/app/Signals.kt", Severity.WARNING, "seats"),
                Triple("kotlin/app/Signals.kt", Severity.WARNING, "wheels"),
            ),
            found,
        )
    }

    // messages.md, unsafe-interpolation: the warning covers "a script you send with `executeScript`". A blind
    // test sent a signal's text in one inside `call.respondDatastar { }` and was told nothing, in either editor.
    private val route =
        "import io.ktor.server.routing.post\nimport io.ktor.server.routing.routing\n" +
            "import no.sobernetics.streamlord.ktor.readSignals\nimport no.sobernetics.streamlord.ktor.respondDatastar\n" +
            "import no.sobernetics.streamlord.core.json.JsonWriter\n\n"

    private fun inRoute(
        read: String,
        script: String,
    ) = "${route}fun Application.routes() {\n    routing {\n        post(\"/quests\") {\n" +
        "            val title = $read\n            call.respondDatastar {\n                executeScript($script)\n" +
        "            }\n        }\n    }\n}\n"

    /** The file as a host with types has it: every value asked of a String, declared where the text has it. */
    private fun typed(src: String): List<Issue> {
        val answer = { start: Int, end: Int ->
            val value = src.substring(start, end).trim('$', '{', '}')
            ValueAnswer("kotlin.String", declaredAt = src.indexOf("val $value =").takeIf { it >= 0 }?.let { it + 4 })
        }
        return analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.known(true, true), valueAnswer = answer))
    }

    private fun scriptValues(
        src: String,
        read: (String) -> List<Issue>,
    ) = marked(src, read(src).filter { it.code == IssueCode.UNSAFE_INTERPOLATION })

    @Test
    fun `a signal's text in a script sent inside respondDatastar is told of, read by its text and with types`() {
        val reads =
            listOf(
                "call.readSignals().string(\"title\").orEmpty().trim()",
                "call.readSignals().string(\"title\")",
                "call.readSignals().string(\"title\")!!",
                "call.readSignals()?.string(\"title\") ?: \"\"",
            )
        for (read in listOf(::kotlin, ::typed)) {
            for (r in reads) {
                val src = inRoute(r, "\"say('Hi \$title')\"")
                assertEquals(listOf(Triple(IssueCode.UNSAFE_INTERPOLATION, Severity.WARNING, "\$title")), scriptValues(src, read), r)
            }
            // Looked up in the script itself, and on a name that holds the signals.
            val direct = inRoute("call.readSignals()", "\"say('Hi \${title.string(\"title\")}')\"")
            assertEquals(1, scriptValues(direct, read).size, direct)
            val signals =
                "${route}suspend fun DatastarStream.greet(signals: Signals) {\n" +
                    "    executeScript(\"say('Hi \${signals.string(\"title\")}')\")\n}\n"
            assertEquals(listOf("\${signals.string(\"title\")}"), scriptValues(signals, read).map { it.third }, signals)
        }
    }

    @Test
    fun `a signal's text written safely in a script, or a signal that is no text, is let be`() {
        val quiet =
            listOf(
                "call.readSignals().string(\"title\").orEmpty()" to "\"say(\${JsonWriter.writeString(title)})\"",
                "call.readSignals().string(\"title\").orEmpty()" to "\"say('Hi ' + \" + JsonWriter.writeString(title) + \")\"",
                "call.readSignals().int(\"title\") ?: 0" to "\"say(\$title)\"",
                "call.readSignals().has(\"title\")" to "\"say(\$title)\"",
            )
        for ((r, script) in quiet) {
            assertEquals(emptyList(), scriptValues(inRoute(r, script), ::kotlin), "$r $script")
        }
    }

    @Test
    fun `a signal's text in a script Spring's or Ktor's answer sends is told of`() {
        val spring =
            "import no.sobernetics.streamlord.spring.datastarScript\nimport no.sobernetics.streamlord.spring.readSignals\n" +
                "import jakarta.servlet.http.HttpServletRequest\n\n" +
                "fun hi(request: HttpServletRequest) = datastarScript(\"say('\${request.readSignals().string(\"name\")}')\")\n"
        assertEquals(listOf("\${request.readSignals().string(\"name\")}"), scriptValues(spring, ::kotlin).map { it.third })
        val ktor =
            "${route}fun Route.hi() = post(\"/hi\") {\n    val name = call.readSignals().string(\"name\").orEmpty()\n" +
                "    call.respondScript(\"say('\$name')\")\n}\n"
        assertEquals(listOf("\$name"), scriptValues(ktor, ::kotlin).map { it.third })
    }
}
