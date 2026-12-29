package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** What `@DatastarExpression` says of a function, a property or a parameter of the author's own, as far as the text shows. */
class MarkedExpressionTest {
    private fun flagged(code: String): List<String> {
        val src = "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n$code\n"
        return Analyzer()
            .analyzeKotlin(src)
            .filter { it.code in setOf(IssueCode.VALUE_AS_EXPRESSION, IssueCode.UNSAFE_INTERPOLATION, IssueCode.KOTLIN_INTERPOLATION) }
            .map { src.substring(it.start, it.end) }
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
}
