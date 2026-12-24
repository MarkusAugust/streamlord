package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompletionContextsTest {
    private val analyzer = Analyzer()
    private val workspace = Workspace(listOf("count"), emptyList(), emptyList(), called = "workspace")

    /** The source a case describes and its caret. */
    private fun asked(
        case: JsonObject,
        before: String = case.string("before")!!,
        after: String = case.string("after") ?: "",
    ): Pair<Source, Int> {
        val prefix = case.string("prefix") ?: "data-"
        val language = if (case.boolean("kotlin") == true) SourceLanguage.KOTLIN else SourceLanguage.HTML
        return Source(before + after, language, prefix) to before.length
    }

    /** What completion offers at the caret of [case], and the signature help there where the case says. */
    private fun offered(
        file: String,
        ask: (JsonObject) -> Pair<Source, Int> = { asked(it) },
    ) {
        for (case in sharedCases(file)) {
            val name = case.string("name")
            val (source, at) = ask(case)
            val found = analyzer.complete(source, at, workspace)
            assertEquals(case.array("labels")!!.strings(), found.items.map { it.label }, name)
            assertEquals(case.boolean("alone"), found.alone, name)
            if (!case.containsKey("signature")) continue
            val help = analyzer.signatureHelp(source, at)
            val expected = case.obj("signature")
            assertEquals(expected?.string("label") to expected?.int("active"), help?.label to help?.active, name)
        }
    }

    // A name no `$` reaches, such as one a refused dataBind($$"$user") wrote, is no signal an expression can read.
    @Test
    fun `after a dollar only names a dollar reaches are offered`() {
        val odd = Workspace(listOf("count", "user.name", "\$user", "@name", "a b", "x[0]"), emptyList(), emptyList(), called = "workspace")
        for (kotlin in listOf(false, true)) {
            val before = if (kotlin) "fun f() { dataText(\"\\$" else "<p data-text=\"$"
            val after = if (kotlin) "\") }" else "\"></p>"
            val found =
                analyzer.complete(
                    Source(before + after, if (kotlin) SourceLanguage.KOTLIN else SourceLanguage.HTML),
                    before.length,
                    odd,
                )
            assertEquals(
                listOf("\$count", "\$user.name"),
                found.items
                    .map { it.label }
                    .filter { it != "\$user" }
                    .sorted(),
                "kotlin=$kotlin",
            )
        }
    }

    @Test
    fun `what a caret in markup stands in, a value, a name or neither`() = offered("completion-contexts.json")

    @Test
    fun `which Datastar expression a caret stands in`() = offered("expressions-at-caret.json")

    @Test
    fun `which action call a caret stands in`() =
        offered("action-calls.json") { asked(it, "<div data-on:click=\"" + it.string("before")!!, "\"></div>") }

    // An attribute only the html element takes is offered in its tag, which a > in a value does not hide.
    @Test
    fun `the tag of a name is read from its opening bracket`() {
        fun names(tag: String): List<String> {
            val src = "<$tag data-show=\"\$a > 1\" data-"
            val offset = src.lastIndexOf("data-") + "data-".length
            return analyzer.complete(Source(src, SourceLanguage.HTML), offset, workspace).items.map { it.label }
        }
        assertTrue("data-nonce" in names("html"), names("html").toString())
        assertTrue("data-nonce" !in names("div"), names("div").toString())
    }

    @Test
    fun `the catalog says what each option does and names each action's parameters`() {
        val catalog = Catalog.default
        assertEquals(emptyList(), catalog.fetchOptions.filter { it.doc.isBlank() }.map { it.name })
        assertEquals(listOf("uri", "options?"), catalog.actionsByName.getValue("get").parameters)
        assertEquals(listOf("() => expr"), catalog.actionsByName.getValue("peek").parameters)
    }

    @Test
    fun `the prose of an expression is its strings and the text of its templates`() {
        val text = "\$usrnm + ' Lagree' + `x \${\$a} y` // done"
        // jsRegions counts the `${` and `}` of a template with its text.
        assertEquals(listOf("' Lagree'", "`x \${", "} y`"), proseRanges(text).map { text.substring(it.first, it.last + 1) })
    }

    @Test
    fun `the catalog offers the DOM events and Datastar's own`() {
        val catalog = Catalog.default
        val click = catalog.domEvents.firstOrNull { it.name == "click" }
        assertEquals("https://developer.mozilla.org/docs/Web/API/Element/click_event", click?.mdn)
        assertEquals(true, catalog.domEvents.any { it.name == "animationend" })
        assertEquals(listOf("datastar-fetch", "datastar-signal-patch"), catalog.datastarEvents.map { it.name })
    }
}
