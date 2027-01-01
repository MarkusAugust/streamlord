package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.fixtures.fixtureText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `@DatastarExpression` says of a function, a property or a parameter of the author's own, as far as the text shows. */
class MarkedExpressionTest {
    private fun flagged(code: String): List<String> {
        val src = "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n$code\n"
        return Analyzer()
            .analyzeKotlin(src)
            .filter {
                it.code in
                    setOf(
                        IssueCode.VALUE_AS_EXPRESSION,
                        IssueCode.UNSAFE_INTERPOLATION,
                        IssueCode.KOTLIN_INTERPOLATION,
                        IssueCode.EXPRESSION_SYNTAX,
                    )
            }.map { src.substring(it.start, it.end) }
    }

    private fun silent(code: String) = assertEquals(emptyList(), flagged(code), code)

    @Test
    fun `a marked function or property is an expression where it is used`() {
        silent(
            """
            @DatastarExpression
            fun load(): String = statements(set("page", 1), get("/x"))
            fun FlowContent.x() { button { dataOnClick(load()) } }
            """.trimIndent(),
        )
        silent("object K { @DatastarExpression val busy = signal(\"l\") }\nfun FlowContent.x() { div { dataShow(K.busy) } }")
        silent(
            """
            class C(name: String) {
                @DatastarExpression
                val busy = signal(name)
                @DatastarExpression
                fun load(vararg updates: String): String { return get("/x") }
            }
            fun FlowContent.x(k: C) {
                div { dataAttr("aria-busy", k.busy + " ? 'true' : 'false'") }
                button { dataOnClick(statements(k.load(), k.busy)) }
            }
            """.trimIndent(),
        )
        silent("class C(@DatastarExpression val busy: String)\nfun FlowContent.x(k: C) { div { dataShow(k.busy) } }")
        silent("@get:DatastarExpression\nval busy: String get() = signal(\"l\")\nfun FlowContent.x() { div { dataShow(busy) } }")
    }

    @Test
    fun `what a marked function returns is judged`() {
        assertEquals(listOf("q"), flagged("@DatastarExpression\nfun load(q: String): String = q"))
        assertEquals(
            listOf("q"),
            flagged("@DatastarExpression\nfun load(q: String): String {\n    if (q.isEmpty()) return get(\"/x\")\n    return q\n}"),
        )
        assertEquals(listOf("\$q"), flagged("@DatastarExpression\nfun load(q: String): String = \"@get('/x/\$q')\""))
        assertEquals(listOf("q"), flagged("class C(q: String) {\n    @DatastarExpression\n    val busy = q\n}"))
        silent("@DatastarExpression\nfun load(q: String): String = get(\"/x/\$q\")")
        silent("@DatastarExpression\nfun open(id: String): String = set(\"open_\$id\", true)")
    }

    @Test
    fun `a marked parameter is an expression inside, and what it is given is judged`() {
        val runOnce = "fun FlowContent.runOnce(@DatastarExpression expr: String) { div { dataInit(expr) } }\n"
        silent(runOnce)
        silent(runOnce + "fun FlowContent.x() { runOnce(get(\"/x\")) }")
        assertEquals(listOf("user"), flagged(runOnce + "fun FlowContent.x(user: String) { runOnce(user) }"))
        assertEquals(listOf("user"), flagged(runOnce + "fun FlowContent.x(user: String) { runOnce(expr = user) }"))
        assertEquals(listOf("\$user"), flagged(runOnce + "fun FlowContent.x(user: String) { runOnce(\"go('\$user')\") }"))
        val message =
            "fun FlowContent.message(title: String, @DatastarExpression again: String) { button { dataOnClick(again); +title } }\n"
        silent(message + "fun FlowContent.x(user: String) { message(user, get(\"/x\")) }")
        assertEquals(listOf("user"), flagged(message + "fun FlowContent.x(user: String) { message(\"a\", user) }"))
    }

    @Test
    fun `a marked vararg is spread as what it is, and each of its arguments is judged`() {
        val kit =
            "@DatastarExpression\nfun load(@DatastarExpression vararg updates: String): String = from(\"/x\", *updates)\n" +
                "@DatastarExpression\nfun from(url: String, @DatastarExpression vararg updates: String): String = statements(*updates, get(url))\n"
        silent(kit + "fun FlowContent.x() { button { dataOnClick(load(set(\"a\", 1), set(\"b\", 2))) } }")
        assertEquals(listOf("user"), flagged(kit + "fun FlowContent.x(user: String) { button { dataOnClick(load(set(\"a\", 1), user)) } }"))
        assertEquals(
            listOf("statements(*updates, get(\"/x\"))"),
            flagged("@DatastarExpression\nfun load(vararg updates: String): String = statements(*updates, get(\"/x\"))"),
        )
    }

    /** [code] after the fix that marks what gives the value, with the imports of [head]; null where none is offered. */
    private fun marked(
        code: String,
        head: String = "import no.sobernetics.streamlord.html.*\n",
    ): String? {
        val src = head + code
        val fix = Analyzer().analyzeKotlin(src).flatMap { it.fixes }.singleOrNull { "@DatastarExpression" in it.title } ?: return null
        assertEquals(false, fix.preferred)
        return (fix.edits + Edit(fix.start, fix.end, fix.text))
            .sortedByDescending { it.start }
            .fold(src) { s, e ->
                s.replaceRange(e.start, e.end, e.text)
            }.removePrefix(head)
    }

    @Test
    fun `a fix marks what gives the value, where this file declares it`() {
        val x = "fun FlowContent.x() { button { dataOnClick(load()) } }"
        assertEquals("@DatastarExpression\nfun load(): String = part\n$x", marked("fun load(): String = part\n$x"))
        val k = "    fun FlowContent.x() { button { dataOnClick(busy) } }\n}"
        assertEquals(
            "class K {\n    @DatastarExpression\n    internal val busy = part()\n$k",
            marked("class K {\n    internal val busy = part()\n$k"),
        )
        assertEquals(
            "fun FlowContent.once(a: Int, @DatastarExpression e: String) { div { dataInit(e) } }",
            marked("fun FlowContent.once(a: Int, e: String) { div { dataInit(e) } }"),
        )
        assertEquals(
            "class K(\n    @param:DatastarExpression private val e: String,\n) { fun HTMLTag.x() { dataShow(e) } }",
            marked("class K(\n    private val e: String,\n) { fun HTMLTag.x() { dataShow(e) } }"),
        )
        assertEquals(
            "fun HTMLTag.x(@DatastarExpression e: String) = dataOnKeydown(\"evt.key === 'Enter' && (\$e)\")",
            marked("fun HTMLTag.x(e: String) = dataOnKeydown(\"evt.key === 'Enter' && (\$e)\")"),
        )
        assertEquals(
            "fun HTMLTag.x(@DatastarExpression e: String) = dataShow(\"!\${e}\")",
            marked("fun HTMLTag.x(e: String) = dataShow(\"!\${e}\")"),
        )
        // Inside JavaScript's quotes it is text, which a mark would not make safe.
        assertEquals(null, marked("fun HTMLTag.x(e: String) = dataOnClick(\"go('\${e}')\")"))
        // A local val takes no annotation, and nothing here declares the last two.
        assertEquals(null, marked("fun FlowContent.x() { val e = readln()\n div { dataInit(e) } }"))
        assertEquals(null, marked("fun FlowContent.x() { div { dataInit(readln()) } }"))
        assertEquals(null, marked("fun FlowContent.x(k: K) { div { dataInit(k.load()) } }"))
        // The import comes with it where the file names what it imports.
        assertEquals(
            "import no.sobernetics.streamlord.html.DatastarExpression\nfun FlowContent.a(@DatastarExpression e: String) { div { dataInit(e) } }",
            marked("fun FlowContent.a(e: String) { div { dataInit(e) } }", "import no.sobernetics.streamlord.html.dataInit\n"),
        )
    }

    @Test
    fun `a marked one written into a string is code there, and text inside the quotes of JavaScript`() {
        val x = "fun HTMLTag.x(@DatastarExpression e: String)"
        silent("$x { dataOnKeydown(\"evt.key === 'Enter' && (\$e)\"); dataShow(\"!\${e}\"); dataShow(\"\$e\") }")
        assertEquals(listOf("\$e"), flagged("$x { dataOnClick(\"go('\$e')\") }"))
        assertEquals(listOf("\$e"), flagged("fun HTMLTag.x(e: String) { dataShow(\"!\$e\") }"))
    }

    @Test
    fun `what a getter gives, an open function returns and a default is, is judged`() {
        val mark = "@DatastarExpression"
        assertEquals(listOf("readln()"), flagged("$mark\nval own: String get() = readln()"))
        assertEquals(listOf("readln()"), flagged("class K(val q: String) { $mark val own get() = readln()\n val b = 1 }"))
        assertEquals(listOf("readln()"), flagged("$mark\nval own: String\n    get() { if (x) return get(\"/x\")\n return readln() }"))
        assertEquals(listOf("readln()"), flagged("val own: String\n    $mark get() = readln()"))
        assertEquals(listOf("readln()"), flagged("open class L { $mark open fun load(): String = readln() }"))
        assertEquals(listOf("readln()"), flagged("fun FlowContent.y($mark e: String = readln(), n: Int = 1) { div { dataInit(e) } }"))
        silent("fun FlowContent.y($mark e: String = get(\"/x\"), n: Int = 1) { div { dataInit(e) } }")
        silent("$mark\nval own: String get() = signal(\"q\")\nval other: String get() = readln()\nfun HTMLTag.x() { dataShow(own) }")
        silent("val own: String\n    $mark get() = signal(\"q\")\nfun HTMLTag.x() { dataShow(own) }")
    }

    @Test
    fun `an override of a marked function is one too`() {
        silent(
            "abstract class L { @DatastarExpression abstract fun load(): String\n @DatastarExpression abstract val busy: String }\n" +
                "class M : L() { override fun load(): String = get(\"/x\")\n override val busy = signal(\"b\") }\n" +
                "fun HTMLTag.x(m: M, l: L) { dataOnClick(m.load()); dataOnClick(l.load()); dataShow(m.busy) }",
        )
    }

    @Test
    fun `a marked parameter that may be null is one in what is called on it`() {
        val x = "fun FlowContent.x(@DatastarExpression e: String?, q: String?)"
        silent("$x { button { e?.let { dataOnClick(it) } } }")
        silent("$x { e?.let { button { dataOnClick(it) } } }")
        silent("$x { button { e?.let { click -> dataOnClick(click) } } }")
        silent("$x { button { if (e != null) dataOnClick(e!!) } }")
        assertEquals(listOf("it"), flagged("$x { button { q?.let { dataOnClick(it) } } }"))
        assertEquals(listOf("it"), flagged("$x { e?.let { listOf(q).forEach { dataOnClick(it) } } }"))
        assertEquals(listOf("other"), flagged("$x { e?.let { click -> q?.let { other -> dataOnClick(other) } } }"))
    }

    @Test
    fun `an unmarked function and a value from outside are told of as before`() {
        assertEquals(listOf("load()"), flagged("fun load(): String = readln()\nfun FlowContent.x() { button { dataOnClick(load()) } }"))
        assertEquals(listOf("user"), flagged("fun FlowContent.x(user: String) { span { dataText(user) } }"))
        assertEquals(
            listOf("load()"),
            flagged(
                "// @DatastarExpression\nfun load(): String = readln()\n@DatastarExpression\nfun other(): String = get(\"/x\")\n" +
                    "fun FlowContent.x() { button { dataOnClick(load()) } }",
            ),
        )
        // Two of one name, and only one of them marked: the text cannot say which the call means.
        assertEquals(
            listOf("a.load()"),
            flagged(
                "class A { fun load(): String = readln() }\nclass B { @DatastarExpression fun load(): String = get(\"/x\") }\n" +
                    "fun FlowContent.x(a: A) { button { dataOnClick(a.load()) } }",
            ),
        )
    }

    /** Each case with the values told of in it, all that differ told of at once. */
    private fun each(vararg cases: Pair<String, List<String>>) =
        assertEquals(
            "",
            cases
                .filter { (code, told) ->
                    flagged(code) != told
                }.joinToString("\n") { "${it.first}\n    ${flagged(it.first)}" },
        )

    private val m = "@DatastarExpression"

    @Test
    fun `what overrides a marked one is judged where it is written`() {
        val i = "interface I { $m fun load(): String\n $m val busy: String\n fun go($m e: String) }\n"
        each(
            i + "class C(q: String) : I { override fun load(): String = q }" to listOf("q"),
            i + "class C(q: String) : I { override val busy = q }" to listOf("q"),
            i + "class C(q: String) : I { override val busy: String get() = q }" to listOf("q"),
            i + "class C(override val busy: String) : I\nfun x(q: String) = C(q)" to listOf("q"),
            i + "class C(override val busy: String) : I\nfun FlowContent.x(c: C) { div { dataShow(c.busy) } }" to emptyList(),
            i + "val o = object : I { override fun load() = readln() }" to listOf("readln()"),
            i + "class C : I { override fun go(e: String) { x { dataShow(e) } } }" to emptyList(),
            // Through a class between them.
            i + "abstract class A<T>(n: Int) : B(), p.I\nclass C : A<String>(1) { override fun load(): String = readln() }" to
                listOf("readln()"),
            // One of something else's is that something's, and the name then says nothing.
            i + "class R : Repo { override fun load(): String = readln() }" to emptyList(),
            i + "class R : Repo { override fun load(): String = readln() }\nfun HTMLTag.x(r: R) { dataOnClick(r.load()) }" to
                listOf("r.load()"),
        )
    }

    @Test
    fun `whatever way a marked one is written, what makes it is judged`() {
        each(
            "$m val a: String /* why */ get() = readln()" to listOf("readln()"),
            "$m val a: String @Suppress(\"x\") get() = readln()" to listOf("readln()"),
            "$m val a: String\n    inline get() = readln()" to listOf("readln()"),
            "$m var a: String\n    set(v) { save(v) }\n    get() = readln()" to listOf("readln()"),
            "$m var a: String = \"\"\n    get() = field + readln()" to listOf("field + readln()"),
            "$m var a: String = readln()" to listOf("readln()"),
            "$m var a: String = \"\"\n    set(v) { field = readln() }" to listOf("readln()"),
            "$m var a: String = \"\"\n    set(v) { field = v }" to emptyList(),
            "$m val a: String get() = q\n    .name\n    .trim()" to listOf("q\n    .name\n    .trim()"),
            "$m val a: String by lazy { readln() }" to listOf("readln()"),
            "$m val a by lazy(NONE) { log()\n if (x) return@lazy readln()\n get(\"/x\") }" to listOf("readln()"),
            "$m val a: String by lazy { get(\"/x\") }" to emptyList(),
            "$m val a: String by map" to listOf("map"),
            "$m val a = signal(\"a\")\n$m val b: String by ::a" to emptyList(),
            "val a = readln()\n$m val b: String by ::a" to listOf("a"),
            "$m val Row.a: String get() = readln()" to listOf("readln()"),
            "$m fun <T> load(t: T): String where T : A, T : B = readln()" to listOf("readln()"),
            "$m fun <T> load(t: T): String where T : A { return readln() }" to listOf("readln()"),
            "$m fun load(): String { return@load readln() }" to listOf("readln()"),
            "$m fun load(): String { fun name(): String { return readln() }\n return get(\"/x/\" + name()) }" to emptyList(),
            "$m fun load(): String { val n = xs.map { return@map readln() }\n return get(\"/x\") }" to emptyList(),
            "$m fun load(): String =\n    // why\n    readln()" to listOf("readln()"),
            "fun interface G { $m fun give(): String }\nval g = G { readln() }\nval h = G { get(\"/x\") }" to listOf("readln()"),
            "class C { $m $m2 val busy = readln() }" to listOf("readln()"),
        )
    }

    private val m2 = "@JvmField"

    @Test
    fun `a value reaches a marked one by each way the text shows`() {
        val go = "infix fun K.go($m e: String): K = this\n"
        val c = "open class C($m val e: String, n: Int = 1)\n"
        each(
            go + "fun x(k: K, q: String) { k go q }" to listOf("q"),
            go + "fun x(k: K, q: String) { k go get(\"/x\") go q }" to listOf("q"),
            go + "fun x(k: K, q: String) { k.go(q) }" to listOf("q"),
            go + "fun x(k: K, l: List<String>) { l.forEach(k::go) }" to listOf("k::go"),
            "fun <T> go(t: T, $m e: String) {}\nfun x(q: String) { go<String>(\"\", q) }" to listOf("q"),
            "import p.go as once\nfun go($m e: String) {}\nfun x(q: String) { once(q) }" to listOf("q"),
            c + "class D(q: String) : C(q)" to listOf("q"),
            c + "class D : C { constructor(q: String) : super(q) }" to listOf("q"),
            "class C($m val e: String) { constructor(q: String, n: Int) : this(q) }" to listOf("q"),
            "class C { constructor($m e: String) { x(e) } }\nfun x(q: String) = C(q)" to listOf("q"),
            "enum class E($m val e: String) { A(get(\"/x\")), B(readln()); fun f() = g(1) }" to listOf("readln()"),
            "class P { $m var busy: String = \"\" }\nfun x(p: P, q: String) { p.busy = q }" to listOf("q"),
            "class P { $m lateinit var busy: String }\nfun x(p: P, q: String) { p.apply { busy = q } }" to listOf("q"),
            "class P { $m var busy: String = \"\" }\nfun x(p: P, q: String) { p.busy += q }" to listOf("q"),
            "class P { $m var busy: String = \"\" }\nfun x(p: P) { p.busy = get(\"/x\"); if (p.busy == q) y(busy = q) }" to emptyList(),
            "data class R(val t: String, $m val e: String)\nfun x(r: R, q: String) = r.copy(e = q)" to listOf("q"),
        )
    }

    @Test
    fun `the author's own is quiet in every shape of it`() {
        each(
            // The brackets that declare it are no call.
            "fun <T> FlowContent.card($m e: String, t: T) { button { dataOnClick(e) } }" to emptyList(),
            "class C { constructor($m e: String, n: Int) { x(e) } }" to emptyList(),
            // Another function of the name.
            "fun HTMLTag.card(t: String) {}\nfun HTMLTag.card($m e: String, n: Int) {}\nfun HTMLTag.x(q: String) { card(q) }" to
                emptyList(),
            // Held, handed on, or read on this class.
            "fun FlowContent.x($m e: String) { val a = e; val b = a; div { dataShow(b) } }" to emptyList(),
            "class W { $m fun load() = get(\"/x\") }\nfun FlowContent.x(w: W) { val b = w.load(); div { dataShow(b) } }" to emptyList(),
            "fun FlowContent.x($m e: String?) { div { dataShow(e.orEmpty()) } }" to emptyList(),
            "class W { $m val busy = signal(\"b\")\n fun FlowContent.x() { div { dataShow(this@W.busy) } } }" to emptyList(),
            "$m fun load(): String? = null\nfun FlowContent.x() { load()?.let { button { dataOnClick(it) } } }" to emptyList(),
            "fun FlowContent.x($m e: String?) { e?.takeIf { it != \"\" }?.let { div { dataShow(it) } } }" to emptyList(),
            "fun HTMLTag.x($m e: String) { dataOnClick(e.trim()) }" to emptyList(),
            // Under a helper in a string too.
            "fun HTMLTag.x($m e: String) { dataOnClick(\"\\\$n; \${setExpr(\"x\", e)}\") }" to emptyList(),
            "fun HTMLTag.x(e: String) { dataOnClick(\"\\\$n; \${setExpr(\"x\", e)}\") }" to listOf("\${setExpr(\"x\", e)}"),
            "fun HTMLTag.x($m e: String, q: String) { dataOnClick(\"\\\$n; \${setExpr(q, e)}\") }" to listOf("\${setExpr(q, e)}"),
            "fun HTMLTag.x(q: String) { dataOnClick(\"\\\$n; \${setExpr(\"x\", postExpr(q))}\") }" to
                listOf("\${setExpr(\"x\", postExpr(q))}"),
            "fun FlowContent.x($m e: String?) { e?.let { if (a) { div { dataShow(it) } } } }" to emptyList(),
        )
    }

    @Test
    fun `each shape a component library is written in is read by its text`() {
        val cases = JsonParser.parseObject(fixtureText("editors/vscode/test/fixtures/cases/marked-shapes.json")).array("cases")!!.objects()
        assertTrue(cases.size > 80)
        val wrong =
            cases.mapNotNull { c ->
                val source = c.string("source")!!
                val told = flagged(source).distinct()
                "$source: $told".takeIf { told != (c.array("byText") ?: c.array("flagged")!!).strings() }
            }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `a value still being typed is not told of past what is written`() {
        val head = "import no.sobernetics.streamlord.html.*\nfun FlowContent.x(q: String) = div { "
        for (typed in listOf(
            "attributes += \"data-on:click\" to \"go(",
            "attributes += \"data-on:click\" to \"\"\"go(",
            "attributes += \"data-on:click\" to \"\\\$n +\n }",
            "attributes.put(\"data-on:click\", \"go(",
        )) {
            assertEquals(emptyList(), Analyzer().analyzeKotlin(head + typed), typed)
        }
        val whole =
            head + "attributes.put(\"data-text\", q); attributes += Pair(\"data-show\", \"\$q\"); val (a, b) = signal(\"a\") to q; " +
                "dataOnClick(get(\"/a\") { headerExprs = buildMap { this[\"X\"] = q; put(\"Y\", js(b)) } + (\"Z\" to q) }) }"
        for (end in 0..whole.length) {
            for (i in Analyzer().analyzeKotlin(whole.substring(0, end))) assertTrue(i.start in 0..i.end && i.end <= end, "$end: $i")
        }
    }

    @Test
    fun `a name of the block, or another's it, is not the marked one`() {
        each(
            "fun FlowContent.x($m e: String?) { e?.let { withUser { dataOnClick(it) } } }" to listOf("it"),
            "fun FlowContent.x(q: String) { q.chunked(size(2)) { dataOnClick(it) } }" to listOf("it"),
            "class W { $m fun load() = get(\"/x\")\n fun HTMLTag.x() { fun load() = readln()\n dataOnClick(load()) } }" to listOf("load()"),
            "fun FlowContent.x($m e: String?) { e?.let { c -> val c = readln(); dataOnClick(c) } }" to listOf("c"),
            "class U { $m override fun toString() = get(\"/x\") }\nfun HTMLTag.x(q: Any) { dataOnClick(q.toString()) }" to
                listOf("q.toString()"),
            "$m val A.busy: String get() = signal(\"a\")\nval B.busy: String get() = readln()\nfun HTMLTag.x(b: B) { dataShow(b.busy) }" to
                listOf("b.busy"),
        )
    }

    @Test
    fun `a fix marks the one declaration it is of, once, or is not offered`() {
        // Two of one name, one marked already.
        val two = "class A { fun load(): String = readln() }\n"
        assertEquals(null, marked(two + "class B { $m fun load(): String = get(\"/x\")\n fun HTMLTag.x() { dataOnClick(load()) } }"))
        val one = "fun a() = 1; fun load(): String = part()\nfun HTMLTag.x() { dataOnClick(load()) }"
        assertEquals(null, marked(one))
        assertEquals(null, marked("class A { fun load(): String = part() }\nfun HTMLTag.x() { dataOnClick(load()) }"))
        assertEquals(null, marked("fun HTMLTag.x(e: Any) { dataShow(e) }"))
        val pro = "import no.sobernetics.streamlord.html.dataInit\nimport no.sobernetics.streamlord.html.pro.*\n"
        assertEquals(
            "import no.sobernetics.streamlord.html.DatastarExpression\nfun HTMLTag.a($m e: String) { dataInit(e) }",
            marked("fun HTMLTag.a(e: String) { dataInit(e) }", pro),
        )
    }

    @Test
    fun `a marked file throws at no point while it is typed`() {
        val file =
            "import no.sobernetics.streamlord.html.*\nimport p.go as once\n" +
                "interface I<T> { $m fun load(): String; $m val busy: String }\n" +
                "data class C($m val e: String = \"\", private vararg val n: Int) : I<Int>, p.J by x {\n" +
                "    override fun load(): String { return@load e } }\n" +
                "enum class E($m val e: String) { A(get(\"/x\")) { }, B(\"\"); }\n" +
                "fun interface G { @p.DatastarExpression() fun `a b`(): String }\n" +
                "$m $m2 var W.a: (List<String>) -> String? by lazy(X) { it -> x; get(\"/x\") }\n" +
                "    @A(\"\") private get() = e?.let { c -> c }\n" +
                "infix fun <T : A> K.go($m vararg e: T): K where T : B = this@K\n" +
                "fun HTMLTag.x(k: K, e: String?) { k go \"\" go \"\"; k.a += e!!; l.map(k::go); e?.let { dataShow(it) }; once(*e) }\n"
        val broken =
            file.indices.flatMap { listOf(file.substring(0, it), file.removeRange(it, it + 1), file.substring(it)) }.filter { src ->
                runCatching { Analyzer().analyzeKotlin(src) }.isFailure
            }
        assertEquals(emptyList(), broken.take(3))
    }

    @Test
    fun `the files of a project tell each other of what they mark`() {
        val files =
            mapOf(
                "K.kt" to
                    "package k\nimport no.sobernetics.streamlord.html.*\n" +
                    "class K { @DatastarExpression fun load(): String = get(\"/x\") }\n" +
                    "fun FlowContent.runOnce(@DatastarExpression expr: String) { div { dataInit(expr) } }\n",
                "Page.kt" to "package p\nimport k.*\nimport no.sobernetics.streamlord.html.*\n" +
                    "fun FlowContent.x(k: K, user: String) { button { dataOnClick(k.load()) }; runOnce(user) }\n",
            )
        val tree =
            object : ProjectTree {
                override fun list(folder: String) = if (folder.isEmpty()) files.keys.toList() else emptyList()

                override fun read(file: String) = files[file]
            }
        val found = Analyzer().analyzeProject(tree).filter { it.issue.code == IssueCode.VALUE_AS_EXPRESSION }
        assertEquals(listOf("Page.kt user"), found.map { "${it.path} ${files.getValue(it.path).substring(it.issue.start, it.issue.end)}" })
    }

    @Test
    fun `a value dataSignals is given after a property is an expression as one after a name is`() {
        fun codes(call: String) =
            Analyzer()
                .analyzeKotlin("import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\nfun DIV.x() { $call }\n")
                .map { it.code }
        assertEquals(listOf(IssueCode.BARE_NAME), codes("dataSignals(\"filter\", \"all\")"))
        assertEquals(listOf(IssueCode.BARE_NAME), codes("dataSignals(Form::filter, \"all\")"))
        assertEquals(listOf(IssueCode.BARE_NAME), codes("dataSignals(Form::address then Address::city, \"all\", true)"))
        assertEquals(emptyList(), codes("dataSignals(Form::filter, \"'all'\")"))
        assertEquals(emptyList(), codes("dataSignals(\"filter\" to \"all\", \"b\" to 1)"))
    }

    /** The body [written] after the first fix of its first issue, or what it says where that has none. */
    private fun fixed(written: String): String {
        val src = "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\nfun DIV.x(row: Int, id: Int) { $written }\n"
        val fix =
            Analyzer()
                .analyzeKotlin(src)
                .firstOrNull()
                ?.fixes
                ?.firstOrNull() ?: return "no fix"
        return src.replaceRange(fix.start, fix.end, fix.text).substringAfter("{ ").substringBeforeLast(" }")
    }

    @Test
    fun `a signal whose name ends with values is written whole by the helper`() {
        val d = "$"
        assertEquals("dataShow(\"$d{signal(\"open_${d}id\")}\")", fixed("dataShow(\"${d}open_${d}id\")"))
        assertEquals("dataShow(\"$d{signal(\"open_$d{row}_${d}id\")} > 0\")", fixed("dataShow(\"${d}open_$d{row}_${d}id > 0\")"))
        assertEquals("dataShow(\"$d{signal(\"open_${d}id\")}\")", fixed("dataShow(\"${d}open_$d{id}\")").replace("{id}", "id"))
        // Two signals Kotlin has no names for are no one name.
        val two = Analyzer().analyzeKotlin("import no.sobernetics.streamlord.html.*\nfun DIV.x() { dataShow(\"${d}a${d}b\") }\n")
        assertEquals(2, two.count { it.code == IssueCode.KOTLIN_INTERPOLATION })
    }

    @Test
    fun `an assignment after a logical operator is put in parentheses`() {
        val d = "$"
        val fix = fixed("dataOnClick(\"evt.shiftKey && $d{set(\"open\", false)}\")")
        assertEquals("dataOnClick(\"evt.shiftKey && ($d{set(\"open\", false)})\")", fix)
    }
}
