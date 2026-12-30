package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SignalDriftTest {
    private val page =
        """
        <div data-signals="{query: '', total: 0}">
            <input data-bind="draft">
            <span data-text="${'$'}total"></span>
        </div>
        """.trimIndent()

    private val handler =
        """
        @Serializable
        data class SearchSignals(val query: String = "", val draft: String = "")

        fun route() {
            val signals = call.readSignalsOr(SearchSignals())
        }
        """.trimIndent()

    private fun drift(vararg files: Pair<String, SignalFacts>) = signalDrift(files.toMap()).issues

    private fun kotlin(src: String) = collectSignalFacts(Source(src, SourceLanguage.KOTLIN))

    private fun html(src: String) = collectSignalFacts(Source(src, SourceLanguage.HTML))

    @Test
    fun `a page declares under the prefix its bundle sets`() {
        val facts =
            collectSignalFacts(Source("<div data-signals:plain=\"1\" data-x-signals:foo=\"1\"></div>", SourceLanguage.HTML, "data-x-"))
        assertEquals(setOf("foo"), facts.declared)
    }

    @Test
    fun `the report says what it had to judge, so an empty result can be believed`() {
        val report = signalDrift(mapOf("page.html" to html(page), "Routes.kt" to kotlin(handler)))

        assertEquals(emptyMap(), report.issues)
        assertEquals(setOf("query", "draft"), report.read, "nothing was recognised as a read")
        assertTrue("total" in report.declared)
    }

    /** A corpus the patterns do not match reports clean, and the report is how you tell. */
    @Test
    fun `a project with no recognisable reads is clean and says so`() {
        val report = signalDrift(mapOf("page.html" to html(page)))

        assertEquals(emptyMap(), report.issues)
        assertTrue(report.read.isEmpty(), "there was nothing to judge")
    }

    @Test
    fun `a signals class whose names the page declares is quiet`() {
        assertEquals(emptyMap(), drift("page.html" to html(page), "Routes.kt" to kotlin(handler)))
    }

    @Test
    fun `a property no page declares is reported where it is written`() {
        val renamed = handler.replace("val draft: String", "val drafft: String")

        val issues = drift("page.html" to html(page), "Routes.kt" to kotlin(renamed))["Routes.kt"]!!

        assertEquals(1, issues.size)
        assertEquals(IssueCode.SIGNAL_NEVER_DECLARED, issues[0].code)
        assertEquals("drafft", renamed.substring(issues[0].start, issues[0].end))
        assertTrue(issues[0].message.contains("SearchSignals.drafft"), issues[0].message)
    }

    /** Datastar makes `address` an object to hold `address.city`, so a page that declares one declares both. */
    @Test
    fun `a nested signal a page declares declares the object it is in`() {
        val nested =
            """
            @Serializable
            data class Address(val city: String = "")

            @Serializable
            data class QuestSignals(val address: Address = Address())

            fun route() {
                val signals = call.readSignalsOr(QuestSignals())
            }
            """.trimIndent()

        assertEquals(emptyMap(), drift("page.html" to html("<input data-bind=\"address.city\">"), "Routes.kt" to kotlin(nested)))
        assertEquals(
            listOf("address"),
            drift("page.html" to html("<input data-bind=\"addresses.city\">"), "Routes.kt" to kotlin(nested))["Routes.kt"]!!.map {
                nested.substring(it.start, it.end)
            },
        )
    }

    /** A page that only reads `$place.city` declares neither, so a class that holds `place` is told of it. */
    @Test
    fun `a nested signal a page only reads declares no object`() {
        val nested =
            """
            @Serializable
            data class Place(val city: String = "")

            @Serializable
            data class Q(val place: Place = Place())

            fun route() {
                val signals = call.readSignalsOr(Q())
            }
            """.trimIndent()

        assertEquals(
            listOf("place"),
            drift("page.html" to html("<p data-text=\"${'$'}place.city\"></p>"), "Routes.kt" to kotlin(nested))["Routes.kt"]!!.map {
                nested.substring(it.start, it.end)
            },
        )
    }

    // The point of the check: neither file is wrong on its own.
    @Test
    fun `the declaration may be in any file`() {
        assertTrue(drift("Routes.kt" to kotlin(handler)).isNotEmpty(), "nothing declares these yet")
        assertTrue(drift("page.html" to html(page), "Routes.kt" to kotlin(handler)).isEmpty())
    }

    // dataSignals(codec.toJsonValue(SearchSignals())) declares what the codec writes, which is what readSignals reads.
    @Test
    fun `a page that declares its signals from the class declares the class's properties`() {
        val fromClass = "fun page() = div { dataSignals(call.streamlord.codec.toJsonValue(SearchSignals())) }"
        assertEquals(emptyMap(), drift("Page.kt" to kotlin(fromClass), "Routes.kt" to kotlin(handler)))
        val typed = "fun page() = div { dataSignals(codec.toJsonValue<SearchSignals>(signals)) }"
        assertEquals(emptyMap(), drift("Page.kt" to kotlin(typed), "Routes.kt" to kotlin(handler)))
        // Another class declares other names, and nested under a pair the fields are no top-level signals.
        val other = "fun page() = div { dataSignals(codec.toJsonValue(Other())) }\n@Serializable data class Other(val x: Int = 0)"
        assertTrue(drift("Page.kt" to kotlin(other), "Routes.kt" to kotlin(handler)).isNotEmpty())
        val nested = "fun page() = div { dataSignals(\"form\" to codec.toJsonValue(SearchSignals())) }"
        assertTrue(drift("Page.kt" to kotlin(nested), "Routes.kt" to kotlin(handler)).isNotEmpty())
    }

    // A variable whose class the file names, or one bound to toJsonValue, is that class.
    @Test
    fun `a variable the file types declares its class's properties`() {
        for (page in listOf(
            "fun page(form: SearchSignals) = div { dataSignals(codec.toJsonValue(form)) }",
            "val s = codec.toJsonValue(SearchSignals())\nfun page() = div { dataSignals(s) }",
        )) {
            val report = signalDrift(mapOf("Page.kt" to kotlin(page), "Routes.kt" to kotlin(handler)))
            assertEquals(emptyMap(), report.issues, page)
            assertEquals(emptySet(), report.declaredByCodec, page)
        }
    }

    // A Jackson class or a value of no named class: only the codec knows the names, so the page may
    // declare any, and the report says so, as does one hint in each file whose reads it leaves unjudged.
    @Test
    fun `a value whose class the check cannot read may declare any signal, and the report says so`() {
        val cases =
            mapOf(
                "dataSignals(codec.toJsonValue(load()))" to ("*" to "a value of no named class"),
                "dataSignals(codec.toJsonValue(JacksonForm()))" to ("JacksonForm" to "JacksonForm"),
            )
        for ((page, byCodec) in cases) {
            val report = signalDrift(mapOf("Page.kt" to kotlin("fun page() = div { $page }"), "Routes.kt" to kotlin(handler)))
            assertEquals(setOf(byCodec.first), report.declaredByCodec, page)
            val hint = report.issues["Routes.kt"]?.singleOrNull()
            assertEquals(Severity.HINT, hint?.severity, page)
            assertEquals(
                "Not checked against the pages: a page declares its signals through the codec from ${byCodec.second}, " +
                    "whose names only the codec knows.",
                hint?.message,
                page,
            )
            assertEquals("query", handler.substring(hint!!.start, hint.end), page)
        }
    }

    // A class read without @Serializable is left unjudged where signals are written at run time, and
    // the file's first read it spares says so, even after a warning.
    @Test
    fun `a page that writes signals at run time leaves a class read without Serializable unjudged, and says so`() {
        val reads =
            """
            @Serializable
            data class K(val zqKept: String = "")

            data class S(val zqNever: String = "", val zqOther: String = "")

            fun r() { val k = call.readSignalsOr(K()); val s = call.readSignalsOr(S()) }
            """.trimIndent()
        assertEquals(3, drift("R.kt" to kotlin(reads))["R.kt"]?.size)

        val report = signalDrift(mapOf("R.kt" to kotlin(reads), "t.html" to html("<div th:attr=\"data-signals=${'$'}{signals}\"></div>")))
        assertEquals(2, report.issues.getValue("R.kt").size)
        val (kept, hint) = report.issues.getValue("R.kt")
        assertEquals(Severity.WARNING to "zqKept", kept.severity to reads.substring(kept.start, kept.end))
        assertEquals(Severity.HINT to "zqNever", hint.severity to reads.substring(hint.start, hint.end))
        assertEquals(
            "Not checked against the pages: a page or a patch writes signals at run time, so a class read without " +
                "@Serializable may have any signal.",
            hint.message,
        )
        assertEquals(setOf("zqKept", "zqNever", "zqOther"), report.read)
    }

    // So does a patch of a class whose names only the codec knows, and the hint names it.
    @Test
    fun `a patch of a class the check cannot read leaves a class read without Serializable unjudged, and says so`() {
        val reads = "data class S(val zqNever: String = \"\")\n\nfun r() { val s = call.readSignalsOr(S()) }"
        val patch =
            "@JsonNaming(SnakeCaseStrategy::class)\ndata class Dto(val userName: String = \"\")\n\nfun s(dto: Dto) { sse.patchSignals(dto) }"

        val report = signalDrift(mapOf("R.kt" to kotlin(reads), "P.kt" to kotlin(patch)))
        val hint = report.issues["R.kt"]?.singleOrNull()
        assertEquals(Severity.HINT to "zqNever", hint?.severity to hint?.let { reads.substring(it.start, it.end) })
        assertEquals(
            "Not checked against the pages: a patch sends Dto, whose names only the codec knows, so a class read " +
                "without @Serializable may have any signal.",
            hint?.message,
        )
        assertEquals(setOf("zqNever"), report.read)
    }

    @Test
    fun `a serializable class nobody reads signals into is left alone`() {
        val dto =
            """
            @Serializable
            data class Order(val sku: String, val quantity: Int)
            """.trimIndent()

        assertEquals(emptyMap(), drift("page.html" to html(page), "Order.kt" to kotlin(dto)))
    }

    @Test
    fun `a type read through the type parameter counts too`() {
        val typed = handler.replace("call.readSignalsOr(SearchSignals())", "call.readSignals<SearchSignals>()")
        val renamed = typed.replace("val query: String", "val querry: String")

        val issues = drift("page.html" to html(page), "Routes.kt" to kotlin(renamed))["Routes.kt"]!!

        assertEquals(1, issues.size)
        assertEquals("querry", renamed.substring(issues[0].start, issues[0].end))
        assertEquals(
            "No markup declares the signal 'querry', so SearchSignals.querry will always be its default. Check the name " +
                "against the page, or drop the property. A page outside this project may declare it, or JSON built elsewhere may patch it.",
            issues[0].message,
        )
    }

    private fun messages(
        page: String,
        handler: String,
    ) = drift("page.html" to html(page), "Routes.kt" to kotlin(handler))["Routes.kt"].orEmpty().map { it.message.substringBefore(" Check") }

    @Test
    fun `a property without a default fails the read, and goes by its name in Kotlin`() {
        val handler =
            """
            @Serializable data class F(val a: Int, @SerialName("e_mail") val email: Map<String, Int>, val zip: String? = null, val b: String)
            fun route() { call.readSignals<F>() }
            """.trimIndent()
        val fails = "has no default, so reading F fails on every request that leaves it out."
        assertEquals(
            listOf(
                "No markup declares the signal 'e_mail', and F.email $fails",
                "No markup declares the signal 'zip', so F.zip will always be its default.",
                "No markup declares the signal 'b', and F.b $fails",
            ),
            messages("<p data-signals:a=\"1\"></p>", handler),
        )
    }

    /** The Kotlin module reads a parameter that takes null as null where the request leaves it out. */
    @Test
    fun `a Jackson property that takes null needs no default`() {
        val handler = "data class F(val a: String?, val b: List<Int>)\nfun route() { call.readSignals<F>() }"
        assertEquals(
            listOf(
                "No markup declares the signal 'a', so F.a will always be its default.",
                "No markup declares the signal 'b', and F.b has no default, so reading F fails on every request that leaves it out.",
            ),
            messages("<p></p>", handler),
        )
    }

    @Test
    fun `asking whether an undeclared signal is there is always false`() {
        assertEquals(
            listOf(
                "No markup declares the signal 'nme', so this is always false.",
                "No markup declares the signal 'nme', so this read will always be null.",
            ),
            messages(
                "<p></p>",
                "fun route() {\n    val signals = call.readSignals()\n    signals.has(\"nme\")\n    signals.string(\"nme\")\n}",
            ),
        )
    }

    @Test
    fun `the keys an action sends as its payload count as declared, and a payload the code computes may hold any`() {
        val read = "fun route() { val signals = call.readSignals(); signals.string(\"nme\"); signals.has(\"user\") }"
        val unknown = listOf("No markup declares the signal 'nme', so this read will always be null.")
        val computed = listOf("Not checked against the pages: an action sends a payload the code computes, which may hold any signal.")

        fun page(options: String) = messages("<b data-on:click=\"@post('/x', $options)\"></b><p data-signals:user=\"1\"></p>", read)

        fun dsl(options: String) =
            messages("<p data-signals:user=\"1\"></p>", "$read\nfun DIV.f() { dataOnClick(post(\"/x\") { $options }) }")
        assertEquals(emptyList(), page("{payload: {nme: 1, user: {id: 2}}}"))
        assertEquals(unknown, page("{payload: {other: 1}}"))
        assertEquals(unknown, page("{payload: null}"))
        assertEquals(computed, page("{payload: \$form}"))
        assertEquals(computed, page("{payload: {...\$form}}"))
        assertEquals(computed, page("{payload: {{ json }}}"))
        assertEquals(emptyList(), dsl("payload = mapOf(\"nme\" to 1)"))
        assertEquals(unknown, dsl("payload = mapOf(\"other\" to 1)"))
        assertEquals(computed, dsl("payload = mapOf(key to 1)"))
        assertEquals(computed, dsl("payload = form"))
        assertEquals(emptyList(), dsl("payloadExpr = \"{nme: 1}\""))
        assertEquals(computed, dsl("payloadExpr = \"window.form\""))
        assertEquals(unknown, messages("<p data-signals:user=\"1\"></p>", "$read\nfun f() { send(payload = form) }"))
    }

    @Test
    fun `a lookup by name is checked the same way`() {
        val lookups =
            """
            fun route() {
                val signals = call.readSignals()
                val a = signals.string("query")
                val b = signals.int("totl")
                val c = signals.path("total", "inner")
            }
            """.trimIndent()

        val issues = drift("page.html" to html(page), "Lookups.kt" to kotlin(lookups))["Lookups.kt"]!!

        assertEquals(1, issues.size)
        assertEquals("totl", lookups.substring(issues[0].start, issues[0].end))
    }

    @Test
    fun `an attribute the DSL writes declares signals like any other markup`() {
        val both =
            """
            @Serializable
            data class ModeSignals(val mode: String = "inner")

            fun FlowContent.page() {
                div { attributes["data-signals"] = "{mode: 'inner'}" }
            }

            fun route() {
                val signals = call.readSignalsOr(ModeSignals())
            }
            """.trimIndent()

        assertEquals(emptyMap(), drift("Modes.kt" to kotlin(both)))
    }

    @Test
    fun `a signal declared only by the DSL counts`() {
        val dsl =
            """
            @Serializable
            data class CounterSignals(val running: Boolean = false)

            fun markup() {
                div { dataSignals("running" to false) }
            }

            fun route() {
                val signals = call.readSignalsOr(CounterSignals())
            }
            """.trimIndent()

        assertEquals(emptyMap(), drift("Counter.kt" to kotlin(dsl)))
    }

    @Test
    fun `an unread signal is not a finding, because it is harmless`() {
        val quiet =
            """
            @Serializable
            data class SearchSignals(val query: String = "")

            fun route() {
                val signals = call.readSignalsOr(SearchSignals())
            }
            """.trimIndent()

        // The page declares total and draft; nothing reads them, and nothing is said.
        assertEquals(emptyMap(), drift("page.html" to html(page), "Routes.kt" to kotlin(quiet)))
    }

    @Test
    fun `signals declared as JSON, with quoted keys, count`() {
        val json = """<div data-signals='{"query": "", "draft": ""}'></div>"""
        val single = """<div data-signals="{'query': '', 'draft': ''}"></div>"""

        assertEquals(setOf("query", "draft"), html(json).declared)
        assertEquals(emptyMap(), drift("page.html" to html(json), "Search.kt" to kotlin(handler)))
        assertEquals(emptyMap(), drift("page.html" to html(single), "Search.kt" to kotlin(handler)))
    }

    @Test
    fun `a property is judged by its serial name`() {
        val renamed =
            """
            @Serializable
            data class PageSignals(
                val query: String = "",
                @SerialName("page_no") val page: Int = 0,
                val tags: List<String> = listOf(),
            )

            fun route() {
                val signals = call.readSignalsOr(PageSignals())
            }
            """.trimIndent()

        val right = """<div data-signals="{query: '', page_no: 1, tags: []}"></div>"""
        assertEquals(emptyMap(), drift("page.html" to html(right), "Page.kt" to kotlin(renamed)))

        val wrong = """<div data-signals="{query: '', page: 1, tags: []}"></div>"""
        val issues = drift("page.html" to html(wrong), "Page.kt" to kotlin(renamed))["Page.kt"]!!
        assertEquals(listOf("page_no"), issues.map { renamed.substring(it.start, it.end) })
    }

    @Test
    fun `an accessor of the same name on something else is not a signal read`() {
        val mixed =
            """
            fun route(row: ResultSet, typed: Signals) {
                val x = map.string("x")
                val y = json.int("y")
                val z = row.has("z")
                val w = call.readSignals<PageSignals>()?.string("w")
                val a = call.readSignals().string("a")
                val b = typed.int("b")
                val mine = call.readSignals()
                val c = mine.has("c")
                val d = signals?.boolean("d")
                val e = mine.obj("e")?.string("inner")
                val f = call.readSignals(json(")")).string("f")
            }
            """.trimIndent()

        assertEquals(listOf("a", "b", "c", "d", "e", "f"), kotlin(mixed).lookups.map { it.name })
    }

    // A handler that patches a signals class sets every property of it, so the page need not declare them.
    @Test
    fun `a class instance handed to a signals patch declares its properties`() {
        val form = "@Serializable\ndata class Form(val query: String = \"\", val page: Int = 0)\nfun read() = call.readSignals<Form>()\n"
        assertEquals(listOf("query", "page"), drift("Form.kt" to kotlin(form))["Form.kt"]!!.map { form.substring(it.start, it.end) })
        for (patch in listOf(
            "suspend fun f() = call.respondSignals(Form(\"\", 1))",
            "suspend fun f() = sse.patchSignals(Form(query = \"\"), onlyIfMissing = true)",
            "fun f() = datastarSignals(Form())",
            "fun f(form: Form) = datastarSignals(form, streamlord = streamlord)",
            "suspend fun f() { val form = Form(); stream.patchSignals(form) }",
            "suspend fun f() = sse.patchSignals(codec.toJsonValue(Form()))",
            "suspend fun f() = sse.patchSignals(mapOf(\"query\" to \"\", \"page\" to 1))",
        )) {
            assertEquals(emptyMap(), drift("Form.kt" to kotlin(form), "Patch.kt" to kotlin(patch)), patch)
        }
        // A string, a value of no class the file names, or a patch of other names declares nothing of Form.
        for (patch in listOf(
            "suspend fun f(json: String) = sse.patchSignals(json)",
            "suspend fun f() = sse.patchSignals(\"count\" to 1)",
            "suspend fun f() = call.respondSignals(Other(1))\n@Serializable data class Other(val count: Int)",
            // A Jackson class: its names are the codec's, and a patch of it says nothing for the rest of the project.
            "fun f() = datastarSignals(JacksonForm())",
        )) {
            assertEquals(2, drift("Form.kt" to kotlin(form), "Patch.kt" to kotlin(patch))["Form.kt"]?.size, patch)
        }
    }

    @Test
    fun `a read written in a comment or a string is no read`() {
        val quiet =
            """
            @Serializable
            data class Form(val email: String = "")

            // A page declares the names the handler's readSignals<Form>() reads.
            /* readSignalsOr(Form()) */
            val text = "call.readSignals<Form>()"
            """.trimIndent()

        assertEquals(emptySet(), kotlin(quiet).signalTypes)
        assertEquals(emptyMap(), drift("Form.kt" to kotlin(quiet)))
    }

    // Kotlin finds a simple name by an explicit import, then the file's own package, then a star import.
    @Test
    fun `a class read is the one the reading file's package and imports name`() {
        val form = "package app.forms\n@Serializable\ndata class Form(val email: String = \"\")\n"
        val reader = { header: String -> "${header}fun read() = call.readSignals<Form>()\n" }
        val judged = { header: String -> drift("Form.kt" to kotlin(form), "Read.kt" to kotlin(reader(header)))["Form.kt"].orEmpty().size }

        assertEquals(1, judged("package app.forms\n"), "the same package")
        assertEquals(1, judged("package app.routes\nimport app.forms.Form\n"), "an explicit import")
        assertEquals(1, judged("package app.routes\nimport app.forms.*\n"), "a star import")
        assertEquals(0, judged("package app.routes\n"), "another package, not imported")
        assertEquals(0, judged("package app.routes\nimport other.Form\n"), "another class of the name, imported")

        // Two classes of the name the read may mean: the check cannot tell which, and says nothing.
        val twin = "package app.forms\n@Serializable\ndata class Form(val mail: String = \"\")\n"
        val both = drift("Form.kt" to kotlin(form), "Twin.kt" to kotlin(twin), "Read.kt" to kotlin(reader("package app.forms\n")))
        assertEquals(emptyMap(), both)
    }

    // A page writes signals at run time only in a tag core's walk reads: one past a template comment
    // the walk passes over writes none, and one after a comment that never closes, which the walk reads, does.
    @Test
    fun `a page writes signals at run time in the tags core's walk reads, past the comments it passes over`() {
        val tag = """<div data-signals="{{ x }}"></div>"""
        assertEquals(true, html("{# open $tag").writesAtRunTime)
        assertEquals(true, html("{{!-- open $tag").writesAtRunTime)
        assertEquals(false, html("{{!-- a }} $tag --}}").writesAtRunTime)
        // As before: a comment that closes hides the tag, and markup in a Razor comment is read, as core reads it.
        assertEquals(false, html("{# $tag #}").writesAtRunTime)
        assertEquals(false, html("<!-- $tag -->").writesAtRunTime)
        assertEquals(true, html("@* $tag *@").writesAtRunTime)
        assertEquals(false, html("""<div {# data-signals="{{ x }}" #}></div>""").writesAtRunTime)
        // Raw text is text to the browser, and a comment in a tag is the engine's to remove.
        assertEquals(false, html("<textarea>$tag</textarea><title>$tag</title><xmp>$tag</xmp>").writesAtRunTime)
        assertEquals(false, html("""<div @* data-signals="{{ x }}" *@ {{/* data-signals="{{ x }}" */}}></div>""").writesAtRunTime)
        // A FreeMarker comment with a `>` in it ends no tag.
        assertEquals(true, html("""<div <#-- a > b --> data-signals="${'$'}{x}"></div>""").writesAtRunTime)
    }

    // Template code that writes the attribute itself, in a tag or in PHP in text, writes signals too.
    @Test
    fun `template code that writes a data-signals attribute writes signals at run time`() {
        assertEquals(true, html("""<div <%= "data-signals=#{json}" %>></div>""").writesAtRunTime)
        assertEquals(true, html("""<div ${'$'}{"data-signals=" + json}></div>""").writesAtRunTime)
        assertEquals(true, html("""<?php echo "<div data-signals=\"${'$'}json\">"; ?>""").writesAtRunTime)
        assertEquals(false, html("""<div <%= "data-text=#{json}" %> {# data-signals=#{json} #}></div>""").writesAtRunTime)
        assertEquals(false, html("""<?xml version="1.0"?><div data-signals="{a: 1}"></div>""").writesAtRunTime)
    }

    // The check looks only where `signals` stands in a tag: a page with one declaration and many rows
    // is read in time that grows with the page.
    @Test
    fun `whether a long page writes signals at run time is read in time that grows with it`() {
        val row = """<tr><td data-text="${'$'}name" class="cell">x</td><td><button data-on:click="@get('/r')">go</button></td></tr>"""
        val page = { rows: Int -> """<div data-signals="{a: 1}"></div><table>""" + row.repeat(rows) + "</table>" }
        assertEquals(false, html(page(8)).writesAtRunTime)
        assertGrowsLinearly("rows of a page that declares its signals once", 50, page) { html(it).writesAtRunTime }
    }

    @Test
    fun `whether a page writes signals at run time follows the tags core's walk reads, for every template comment`() {
        val comments =
            listOf(
                "{#" to "#}",
                "{{!--" to "--}}",
                "{{!" to "}}",
                "{{/*" to "*/}}",
                "{{--" to "--}}",
                "<%#" to "%>",
                "<%--" to "--%>",
                "<#--" to "-->",
                "{*" to "*}",
                "@*" to "*@",
                "#*" to "*#",
                "<!--" to "-->",
            )
        val tag = """<div data-signals="{{ x }}"></div>"""
        for ((open, close) in comments) {
            val inTag = """<div $open data-signals="{{ x }}" $close></div>"""
            for (src in listOf("$open $tag $close<p></p>", "$open q }} $tag $close<p></p>", "$open $tag<p></p>", inTag)) {
                val read = tokenize(src).tags.any { t -> t.attributes.any { it.name == "data-signals" } }
                assertEquals(read, html(src).writesAtRunTime, src)
            }
        }
    }
}
