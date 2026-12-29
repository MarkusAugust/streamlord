package no.sobernetics.streamlord.semantics

import no.sobernetics.streamlord.analysis.Analyzer
import no.sobernetics.streamlord.analysis.IssueCode
import no.sobernetics.streamlord.analysis.Modules
import no.sobernetics.streamlord.analysis.Source
import no.sobernetics.streamlord.analysis.SourceLanguage
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `@DatastarExpression` marks, as Kotlin resolves it: in another file, on a member, in a compiled library. */
class MarkedExpressionsTest {
    private val library =
        """
        package m
        import no.sobernetics.streamlord.html.*
        import kotlinx.html.*
        object Marked { @DatastarExpression val busy = signal("l"); val plain = readln() }
        class Same { fun load(): String = readln(); val busy: String = readln() }
        class Held(@DatastarExpression val busy: String, val plain: String)
        interface Loads { @DatastarExpression fun load(): String }
        class Loader : Loads { override fun load(): String = get("/x") }
        class Widget(private val id: String) {
            @DatastarExpression val busy = signal("a_" + id)
            @DatastarExpression fun load(vararg updates: String): String = statements(*updates, get("/x"))
        }
        fun FlowContent.runOnce(@DatastarExpression expr: String) { div { dataInit(expr) } }
        """.trimIndent()

    /** The values told of in each of [codes], each a file by itself, all read in one session: a JVM takes no second one. */
    private fun flagged(codes: List<String>): Map<String, List<String>> {
        val dir = createTempDirectory("marked").toFile()
        File(dir, "Library.kt").writeText(library)
        codes.forEachIndexed { k, code ->
            File(dir, "Page$k.kt").writeText(
                "package p$k\nimport no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\nimport m.*\n" +
                    "import no.sobernetics.streamlord.semantics.CompiledWidget\n$code\n",
            )
        }
        return inSession(
            dir,
            classPath(
                "kotlin-stdlib",
                "org.jetbrains/annotations",
                "streamlord-core",
                "streamlord-semantics",
                "streamlord-kotlinx-html",
                "kotlinx-html",
            ),
        ) { _, files ->
            files.filter { it.name.startsWith("Page") }.associate { file ->
                codes[
                    file.name
                        .removePrefix("Page")
                        .removeSuffix(".kt")
                        .toInt(),
                ] to
                    run {
                        val source =
                            Source(
                                file.text,
                                SourceLanguage.KOTLIN,
                                modules = Modules.known(core = true, htmlDsl = true),
                                expressions = analyze(file) { contextOf<KaSession>().expressionPlaces(file) },
                            )
                        val answers =
                            Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
                        Analyzer()
                            .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                            .filter { it.code == IssueCode.VALUE_AS_EXPRESSION || it.code == IssueCode.UNSAFE_INTERPOLATION }
                            .sortedBy { it.start }
                            .map { file.text.substring(it.start, it.end) }
                    }
            }
        }
    }

    @Test
    fun `a mark is read as Kotlin resolves it`() {
        val q = "fun FlowContent.x(q: String)"
        val expected =
            mapOf(
                // What is marked is an expression, wherever it is declared.
                "fun FlowContent.x() { div { dataShow(Marked.busy) } }" to emptyList(),
                "fun FlowContent.x(w: Widget) { button { dataOnClick(w.load(set(\"page\", 1))) } }" to emptyList(),
                "fun FlowContent.x(w: Widget) { div { dataAttr(\"aria-busy\", w.busy + \" ? 'true' : 'false'\") } }" to emptyList(),
                "fun FlowContent.x(h: Held) { div { dataShow(h.busy) } }" to emptyList(),
                "fun FlowContent.x(l: Loader) { button { dataOnClick(l.load()) } }" to emptyList(),
                "fun FlowContent.x(w: CompiledWidget) { button { dataOnClick(w.load()) } }" to emptyList(),
                "fun FlowContent.x(w: CompiledWidget) { div { dataShow(w.busy) } }" to emptyList(),
                "fun FlowContent.x(w: Widget) { runOnce(w.load()) }" to emptyList(),
                "@DatastarExpression\nval own: String get() = signal(\"q\")\nfun FlowContent.x() { div { dataShow(own) } }" to emptyList(),
                // The property a marked parameter of the constructor declares holds what it is given.
                "fun FlowContent.x(w: CompiledWidget) { div { dataShow(w.held) } }" to emptyList(),
                "class C(@param:DatastarExpression val e: String)\nfun FlowContent.x(c: C) { div { dataShow(c.e) } }" to emptyList(),
                "class C(@param:DatastarExpression val e: String)\nfun x(q: String) = C(q)" to listOf("q"),
                // A class file does not say which parameter a property is declared by, so the name does.
                "fun FlowContent.x(w: CompiledWidget) { div { dataShow(w.given) } }" to emptyList(),
                "class C(@DatastarExpression e: String) { val e = readln() }\nfun FlowContent.x(c: C) { div { dataShow(c.e) } }" to
                    listOf("c.e"),
                // What `let` lends its lambda is what it is called on.
                "fun FlowContent.y(@DatastarExpression e: String?) { e?.let { button { dataOnClick(it) } } }" to emptyList(),
                "fun FlowContent.y(h: Held?) { h?.busy?.also { b -> div { dataShow(b) } } }" to emptyList(),
                "fun FlowContent.y(@DatastarExpression e: String?) { if (e != null) div { dataShow(e!!) } }" to emptyList(),
                "fun FlowContent.y(q: String?) { q?.let { button { dataOnClick(it) } } }" to listOf("it"),
                "fun FlowContent.y(@DatastarExpression e: String, q: List<String>) { e.let { q.forEach { div { dataShow(it) } } } }" to
                    listOf("it"),
                // What is not is told of, whatever shares its name.
                "fun FlowContent.x(s: Same) { button { dataOnClick(s.load()) } }" to listOf("s.load()"),
                "fun FlowContent.x(s: Same) { div { dataShow(s.busy) } }" to listOf("s.busy"),
                "fun FlowContent.x() { div { dataShow(Marked.plain) } }" to listOf("Marked.plain"),
                "fun FlowContent.x(h: Held) { div { dataShow(h.plain) } }" to listOf("h.plain"),
                "fun FlowContent.x(w: CompiledWidget) { div { dataShow(w.plain) } }" to listOf("w.plain"),
                "fun FlowContent.x() { span { dataText(readln()) } }" to listOf("readln()"),
                // What a marked one is made of or given is judged.
                "$q { runOnce(q) }" to listOf("q"),
                "$q { runOnce(expr = \"go('\$q')\") }" to listOf("\$q"),
                "$q { Held(q, \"\") }" to listOf("q"),
                "fun x(w: CompiledWidget, q: String, t: String) = w.runOnce(t, q)" to listOf("q"),
                "@DatastarExpression\nfun own(q: String): String { if (q.isEmpty()) { return get(\"/x\") }; return q }" to listOf("q"),
                "@DatastarExpression\nval own: String get() = readln()" to listOf("readln()"),
                "@DatastarExpression\nval own: String by lazy { readln() }" to listOf("readln()"),
                "class L : Loads { override fun load(): String = readln() }" to listOf("readln()"),
                "fun FlowContent.y(@DatastarExpression e: String = readln()) { div { dataInit(e) } }" to listOf("readln()"),
            )
        val found = flagged(expected.keys.toList())
        assertEquals(emptyList(), expected.filter { (code, values) -> found[code] != values }.map { "${it.key}: ${found[it.key]}" })
    }
}
