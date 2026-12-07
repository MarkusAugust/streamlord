package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.json.JsonArray
import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Completion, hover and signature help as both editors ask for them, by the shared cases. */
class EditorHelpTest {
    private val analyzer = Analyzer()

    @Test
    fun `what completion offers`() {
        eachCase(sharedCases("completions.json"), { it.string("name")!! }) { case ->
            val (source, caret) = helpQuestion(case)
            val found =
                analyzer.complete(
                    source,
                    caret,
                    helpWorkspace(case),
                    attributeNames = case.boolean("names") ?: true,
                    domEvents = case.boolean("domEvents") ?: true,
                )
            assertEquals(case.array("labels")!!.strings(), found.items.map { it.label }, "labels")
            for (expected in case.array("items")!!.objects()) {
                val label = expected.string("label")!!
                val item = found.items.first { it.label == label }
                val snippet =
                    item.snippet?.let { s -> s.text to s.places.map { listOf(it.start, it.end, it.choices) } }
                val wantedSnippet =
                    expected.obj("snippet")?.let { s ->
                        s.string("text") to
                            s.array("places")!!.map { p ->
                                val place = p as JsonArray
                                listOf(
                                    (place[0] as JsonNumber).toIntOrNull(),
                                    (place[1] as JsonNumber).toIntOrNull(),
                                    (place[2] as JsonArray).strings(),
                                )
                            }
                    }
                val actual =
                    listOf(
                        item.kind.name.lowercase(),
                        item.replaceFrom - caret,
                        item.replaceTo - caret,
                        item.insert,
                        snippet,
                        item.detail,
                        item.tail,
                        item.doc,
                        item.filter,
                    )
                val wanted =
                    listOf(
                        expected.string("kind"),
                        expected.int("from"),
                        expected.int("to") ?: 0,
                        expected.string("insert"),
                        wantedSnippet,
                        expected.string("detail"),
                        expected.string("tail"),
                        expected.string("doc"),
                        expected.string("filter"),
                    )
                assertEquals(wanted, actual, "$label: kind, from, to, insert, snippet, detail, tail, doc, filter")
            }
            assertEquals(case.boolean("alone") ?: false, found.alone, "alone")
        }
    }

    @Test
    fun `what hover shows`() {
        eachCase(sharedCases("hovers.json"), { it.string("name")!! }) { case ->
            val (source, caret) = helpQuestion(case)
            val found = analyzer.hover(source, caret)
            val expected = case.obj("hover")
            if (expected == null) {
                assertNull(found, "no hover")
                return@eachCase
            }
            assertNotNull(found, "a hover")
            assertTrue(found.start <= caret && caret <= found.end, "the hover holds the caret: ${found.start}..${found.end}")
            assertEquals(expected.string("word"), source.text.substring(found.start, found.end), "word")
            assertEquals(expected.string("doc"), found.markdown, "doc")
        }
    }

    @Test
    fun `what signature help shows`() {
        eachCase(sharedCases("signature-help.json"), { it.string("name")!! }) { case ->
            val (source, caret) = helpQuestion(case)
            val found = analyzer.signatureHelp(source, caret)
            val expected = case.obj("signature")
            if (expected == null) {
                assertNull(found, "no signature help")
                return@eachCase
            }
            assertNotNull(found, "signature help")
            assertEquals(expected.string("label"), found.label, "label")
            assertEquals(expected.string("doc"), found.doc, "doc")
            assertEquals(
                expected.array("parameters")!!.strings(),
                found.parameters.map { found.label.substring(it) },
                "parameters",
            )
            assertEquals(expected.int("active"), found.active, "active")
            expected.array("parameterDocs")?.let { assertEquals(it.strings(), found.parameterDocs, "parameterDocs") }
        }
    }

    @Test
    fun `asks the editor about no more calls than the caret stands in, however many the file has`() {
        val calls = (0 until 2000).joinToString("\n") { "fun f$it() = div { dataSignals(\"s$it\" to 0); dataText(\"\\\$s$it + 1\") }" }
        val text = "import io.github.markusaugust.streamlord.html.*\n$calls\nfun g() = div { dataText(\"\\\$s1999\") }"
        var asked = 0
        val source = Source(text, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS, foreign = { _, _ -> asked++ < 0 })
        val caret = text.lastIndexOf("\")")
        val workspace = Workspace(emptyList(), emptyList(), emptyList(), called = "workspace")
        assertTrue(analyzer.complete(source, caret, workspace).items.any { it.label == "\$s1999" })
        assertTrue(analyzer.offers(source, caret, names = true))
        assertTrue(asked <= 4, "asked $asked times")
    }

    // Completion reads a file's literals several times over; a long file is read once, as a short one is.
    @Test
    fun `a Kotlin file of some hundred kilobytes is lexed, and its attributes form read, once for all the readings of one question`() {
        val text = "fun f() = div { dataText(\"\\\$a\") }\n".repeat(9000)
        assertTrue(text.length > 300_000)
        assertTrue(analyzer.lex(text) === analyzer.lex(text))
        assertTrue(analyzer.attributesIndexes(text) === analyzer.attributesIndexes(text))
    }

    @Test
    fun `every action's parameters stand in its signature, in order`() {
        for (action in analyzer.catalog.actions) {
            val text = "<div data-on:click=\"@${action.name}("
            val help = analyzer.signatureHelp(Source(text, SourceLanguage.HTML), text.length)
            assertEquals(action.parameters, help?.parameters?.map { action.signature.substring(it) }, action.name)
        }
    }

    @Test
    fun `signature help says what each parameter of every action is, as its hover does`() {
        for (action in analyzer.catalog.actions) {
            val text = "<div data-on:click=\"@${action.name}("
            val help = analyzer.signatureHelp(Source(text, SourceLanguage.HTML), text.length)!!
            assertEquals(action.parameters.size, help.parameterDocs.size, action.name)
            val call = "<div data-on:click=\"@${action.name}()\"></div>"
            val hover = analyzer.hover(Source(call, SourceLanguage.HTML), call.indexOf(action.name))!!.markdown
            for ((n, doc) in help.parameterDocs.withIndex()) assertTrue("`${action.parameters[n]}`: $doc" in hover, "${action.name}: $doc")
        }
    }

    @Test
    fun `every action's parameter has what it is said of it in the catalog`() {
        for (action in analyzer.catalog.actions) {
            val docs = analyzer.catalog.parameterDocs[action.name].orEmpty()
            assertEquals(action.parameters.size, docs.size, action.name)
            assertTrue(docs.none { it.isBlank() || it.endsWith(".").not() }, action.name)
        }
    }

    @Test
    fun `the quotes of a value are escaped where the Kotlin string needs it`() {
        val quoted = "\\\"\\\""

        fun written(
            src: String,
            item: String,
        ): String? {
            val offset = src.indexOf('|')
            val source = Source(src.removeRange(offset, offset + 1), if ("fun" in src) SourceLanguage.KOTLIN else SourceLanguage.HTML)
            return Analyzer()
                .complete(source, offset, Workspace(emptyList(), emptyList(), emptyList(), "project"))
                .items
                .single { it.label == item }
                .snippet
                ?.text
        }
        val quotes =
            mapOf(
                "fun f() = \"<b data-|" to quoted,
                "fun f() = interpolate { \"<b \${+a} data-|\" }" to quoted,
                "fun f() = \"\"\"<b data-|" to "\"\"",
                "<b data-|" to "\"\"",
            )
        for ((src, value) in quotes) {
            assertEquals("data-text=$value", written(src, "data-text"), src)
            assertEquals("click=$value", written(src.replace("data-|", "data-on:cli|"), "click"), src)
        }
    }

    @Test
    fun `a name at the end of any literal of a sum is replaced whole`() {
        fun replaced(src: String): List<String> {
            val offset = src.indexOf('|')
            val source = Source(src.removeRange(offset, offset + 1), SourceLanguage.KOTLIN)
            val items = Analyzer().complete(source, offset, Workspace(emptyList(), emptyList(), emptyList(), "project")).items
            return items
                .filter {
                    it.label in
                        setOf(
                            "data-text",
                            "click",
                            "debounce",
                        )
                }.map { source.text.substring(it.replaceFrom, offset) }
        }
        val sums =
            listOf(
                "fun f() = \"<b @|\" + \" x\" + \">\"",
                "fun f() = \"<b \" + \"@|\" + \">\"",
                "fun f() = \"<b \" + \"x \" + \"@|\"",
                "fun f(q: String) = \"<b \" + \"@|\" + q + \">\"",
            )
        for (src in sums) {
            for (typed in listOf("data-te" to "data-te", "data-on:cli" to "cli", "data-on:click__deb" to "deb")) {
                assertEquals(listOf(typed.second), replaced(src.replace("@", typed.first)), src)
            }
        }
    }

    @Test
    fun `a name before a value gets no second one`() {
        for ((src, language) in listOf(
            "<b data-te|=\"x\">" to SourceLanguage.HTML,
            "fun f() = \"<b data-te| = 'x'>\"" to SourceLanguage.KOTLIN,
        )) {
            val offset = src.indexOf('|')
            val source = Source(src.removeRange(offset, offset + 1), language)
            val item =
                Analyzer().complete(source, offset, Workspace(emptyList(), emptyList(), emptyList(), "project")).items.single {
                    it.label ==
                        "data-text"
                }
            assertEquals("data-text", item.snippet?.text ?: item.label, src)
        }
    }
}

private const val CARET = '¦'

/** The case's text without its caret, the caret, and what the editor knows of the file. */
internal fun helpQuestion(case: JsonObject): Pair<Source, Int> {
    // A case that says nothing of the modules is read as VS Code reads it, by the imports.
    val written = case.string("text")!!
    val caret = written.indexOf(CARET)
    val foreign = case.array("foreign")?.strings()?.toSet() ?: emptySet()
    val source =
        Source(
            text = written.removeRange(caret, caret + 1),
            language = if (case.string("language") == "kotlin") SourceLanguage.KOTLIN else SourceLanguage.HTML,
            prefix = case.string("prefix") ?: "data-",
            modules = case.modules(Modules.FROM_IMPORTS),
            // As an editor that resolves calls answers: by the call whose name starts there.
            foreign = { name, at -> name in foreign && written.removeRange(caret, caret + 1).startsWith(name, at) },
        )
    return source to caret
}

/** What the case says the rest of the workspace defines. */
internal fun helpWorkspace(case: JsonObject): Workspace {
    val w = case.obj("workspace") ?: return Workspace(emptyList(), emptyList(), emptyList(), called = "workspace")
    return Workspace(
        signals = w.array("signals")?.strings().orEmpty(),
        ids = w.array("ids")?.strings().orEmpty(),
        classes = w.array("classes")?.strings().orEmpty(),
        called = w.string("called") ?: "workspace",
    )
}
