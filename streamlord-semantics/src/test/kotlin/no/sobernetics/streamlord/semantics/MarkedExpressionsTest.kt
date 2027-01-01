package no.sobernetics.streamlord.semantics

import no.sobernetics.streamlord.analysis.Analyzer
import no.sobernetics.streamlord.analysis.IssueCode
import no.sobernetics.streamlord.analysis.Modules
import no.sobernetics.streamlord.analysis.Source
import no.sobernetics.streamlord.analysis.SourceLanguage
import no.sobernetics.streamlord.core.json.JsonParser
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
        class Panel { @DatastarExpression var busy: String = signal("p"); @DatastarExpression lateinit var late: String }
        class Joined { infix fun then(@DatastarExpression e: String) = this; operator fun plus(@DatastarExpression e: String) = this
            operator fun get(@DatastarExpression e: String) = 1; operator fun set(n: Int, @DatastarExpression e: String) {}
            operator fun plusAssign(@DatastarExpression e: String) {}; operator fun invoke(@DatastarExpression e: String) {} }
        interface Busy { @DatastarExpression val busy: String }
        fun interface Gives { @DatastarExpression fun give(): String }
        interface Takes { fun run(@DatastarExpression e: String) }
        fun use(g: Gives) = g
        typealias Kept = Held
        data class Pair2(val plain: String, @DatastarExpression val busy: String)
        class Own { fun let(f: (String) -> Unit) = f(readln()) }
        """.trimIndent()

    private val told =
        setOf(IssueCode.VALUE_AS_EXPRESSION, IssueCode.UNSAFE_INTERPOLATION, IssueCode.KOTLIN_INTERPOLATION, IssueCode.EXPRESSION_SYNTAX)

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
                            .filter { it.code in told }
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
                // So is what a marked `var` is given after it is declared, by anyone and in its own setter.
                "fun x(p: Panel, q: String) { p.busy = q }" to listOf("q"),
                "fun x(p: Panel, q: String) { p.late = q }" to listOf("q"),
                "fun x(p: Panel, q: String) { p.busy += q }" to listOf("q"),
                "fun x(p: Panel, q: String) { p.apply { busy = q } }" to listOf("q"),
                "fun x(p: Panel?, q: String) { p?.busy = q }" to listOf("q"),
                "fun x(p: Panel) { p.busy = get(\"/x\"); p.late = p.busy }" to emptyList(),
                "class P { @DatastarExpression var busy: String = \"\"\n set(v) { field = v } }" to emptyList(),
                "class P { @DatastarExpression var busy: String = \"\"\n set(v) { field = readln() } }" to listOf("readln()"),
                // And what one is given with no brackets around it.
                "fun x(j: Joined, q: String) { j then q }" to listOf("q"),
                "fun x(j: Joined, q: String) { j + q }" to listOf("q"),
                "fun x(j: Joined, q: String) { j[q] }" to listOf("q"),
                "fun x(j: Joined, q: String) { j[1] = q }" to listOf("q"),
                "fun x(j: Joined, q: String) { j += q }" to listOf("q"),
                "fun x(j: Joined, q: String) { j(q) }" to listOf("q"),
                "fun x(j: Joined) { j then get(\"/x\"); j + get(\"/x\") }" to emptyList(),
                // What a reference to the function is given later is not seen, so the reference itself is told of.
                "fun x(t: Takes, l: List<String>) { l.forEach(t::run) }" to listOf("t::run"),
                "fun x(l: List<String>) = l.map(::K1)\nclass K1(@DatastarExpression val e: String)" to listOf("::K1"),
                "fun x(l: List<Widget>) = l.map(Widget::busy)" to emptyList(),
                // A property of a constructor that overrides a marked one is one, and so is a copy's.
                "class L(override val busy: String) : Busy\nfun x(q: String) = L(q)" to listOf("q"),
                "class L(override val busy: String) : Busy\nfun FlowContent.x(l: L) { div { dataShow(l.busy) } }" to emptyList(),
                "class L(override val busy: String) : Busy\ntypealias M = L\nfun x(q: String) = M(q)" to listOf("q"),
                "fun x(p: Pair2, q: String) = p.copy(busy = q)" to listOf("q"),
                "fun x(p: Pair2, q: String) = p.copy(plain = q)" to emptyList(),
                "fun FlowContent.x(p: Pair2) { val (a, b) = p; div { dataShow(b) }; div { dataShow(a) } }" to listOf("a"),
                "fun FlowContent.x(p: Pair2) { div { dataShow(p.component2()) } }" to emptyList(),
                "fun FlowContent.x(l: List<Pair2>) { l.forEach { (a, b) -> div { dataShow(b) }; div { dataShow(a) } } }" to listOf("a"),
                "fun x(q: String) = Kept(q, \"\")" to listOf("q"),
                "open class O(@DatastarExpression val e: String) { constructor(q: String, n: Int) : this(q) }" to listOf("q"),
                "open class O(@DatastarExpression val e: String)\nclass S(q: String) : O(q)" to listOf("q"),
                "enum class E(@DatastarExpression val e: String) { A(readln()) }" to listOf("readln()"),
                // A lambda that stands for a marked function gives what it returns.
                "val g = Gives { readln() }" to listOf("readln()"),
                "val g = use { readln() }" to listOf("readln()"),
                "val g = use { if (true) return@use readln(); get(\"/x\") }" to listOf("readln()"),
                "val g = Gives { get(\"/x\") }" to emptyList(),
                "val g = object : Gives { override fun give() = readln() }" to listOf("readln()"),
                // A delegate gives the value, so it is told of where it is not Kotlin's lazy or another marked one.
                "class D(m: Map<String, String>) { @DatastarExpression val busy: String by m }" to listOf("m"),
                "@DatastarExpression\nval own: String by lazy { println(); readln() }" to listOf("readln()"),
                "@DatastarExpression\nval own: String by lazy { println(); get(\"/x\") }" to emptyList(),
                "@DatastarExpression\nval own: String by Marked::busy" to emptyList(),
                "@DatastarExpression\nval own: String by Marked::plain" to listOf("Marked::plain"),
                // Whatever holds a marked one unchanged is one.
                "fun FlowContent.x(w: Widget) { val a = w.load(); val b = a; div { dataShow(b) } }" to emptyList(),
                "fun FlowContent.y(@DatastarExpression e: String) { var a = e; a = readln(); div { dataShow(a) } }" to listOf("a"),
                "class T : Takes { override fun run(e: String) { createIt { div { dataShow(e) } } } }\n" +
                    "fun createIt(f: FlowContent.() -> Unit) {}" to emptyList(),
                "fun FlowContent.y(@DatastarExpression e: String?) { div { dataShow(e.orEmpty()) } }" to emptyList(),
                "fun FlowContent.y(@DatastarExpression e: String?) { e?.takeIf { it != \"\" }?.let { div { dataShow(it) } } }" to
                    emptyList(),
                "fun FlowContent.y(@DatastarExpression e: String) { div { dataShow(e.trim()) } }" to emptyList(),
                "fun FlowContent.y(@DatastarExpression e: String) { div { dataInit(\"\\\$n; \${setExpr(\"x\", e)}\") } }" to emptyList(),
                "fun FlowContent.y(e: String) { div { dataInit(\"\\\$n; \${setExpr(\"x\", e)}\") } }" to listOf("\${setExpr(\"x\", e)}"),
                "fun FlowContent.y(o: Own) { o.let { div { dataShow(it) } } }" to listOf("it"),
            )
        val shapes =
            JsonParser
                .parseObject(File("../editors/vscode/test/fixtures/cases/marked-shapes.json").readText())
                .array("cases")!!
                .objects()
                .associate { it.string("source")!! to it.array("flagged")!!.strings() }
        val all = expected + shapes
        val found = flagged(all.keys.toList())
        assertEquals(emptyList(), all.filter { (code, values) -> found[code]?.distinct() != values }.map { "${it.key}: ${found[it.key]}" })
    }
}
