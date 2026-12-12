package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * By text alone a value in a Datastar expression is what the file shows it to be, and one of a type the file does not show
 * is a hint, never a warning.
 */
class TextProvesTest {
    private val dsl = "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n"

    private fun told(
        body: String,
        imports: String = "",
    ): List<String> {
        val src = dsl + imports + "class T(val id: Long, val name: String)\n" + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map {
            "${it.code.id} ${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    /** A function of [params] whose button runs [expression]. */
    private fun clicked(
        params: String,
        expression: String,
    ) = "fun FlowContent.f($params) = button { dataOnClick(\"$expression\") }\n"

    @Test
    fun `a value of a type the file declares is what that type is`() {
        assertEquals(emptyList(), told(clicked("xs: List<String>, s: String", "go(\${xs.size}, \${s.length})")))
        assertEquals(emptyList(), told(clicked("t: T", "@delete('/x/\${t.id}')")))
    }

    @Test
    fun `a String the file shows is warned of as before`() {
        assertEquals(listOf("unsafe-interpolation warning \${t.name}"), told(clicked("t: T", "@get('/x/\${t.name}')")))
    }

    @Test
    fun `a value of a type the file does not show is a hint`() {
        assertEquals(listOf("unsafe-interpolation hint \${o.id}"), told(clicked("o: Other", "@delete('/x/\${o.id}')")))
    }

    @Test
    fun `with a host a value of a type outside the table stays a warning`() {
        val src = dsl + clicked("c: Char", "go('\${c}', '\$c')")
        val typed = { start: Int, end: Int ->
            if (src.substring(start, end).trim('$', '{', '}') ==
                "c"
            ) {
                ValueAnswer("kotlin.Char")
            } else {
                null
            }
        }
        val found = Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS, valueAnswer = typed))
        assertEquals(listOf(Severity.WARNING, Severity.WARNING), found.map { it.severity }, found.map { it.message }.toString())
    }

    @Test
    fun `the questions gathered without answers are all a host is asked`() {
        val body = "private val pages = listOf(\"a\", \"b\")\n" + clicked("q: String, t: T", "go('\${pages.first()}', '\$q', \${t.id})")
        val source = Source(dsl + body, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)
        val gathered = Analyzer().valueQuestions(source).map { it.start to it.end }.toSet()
        val asked = HashSet<Pair<Int, Int>>()
        Analyzer().analyzeKotlin(source.copy(valueAnswer = { start, end -> null.also { asked += start to end } }))
        assertEquals(emptySet(), asked - gathered)
        assertTrue(gathered.isNotEmpty())
    }

    private fun severities(body: String): List<String> {
        val src = dsl + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map {
            "${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    @Test
    fun `an it of an inner lambda is not the element of the outer list`() {
        val tabs = "private val tabs = listOf(\"a\", \"b\")\n"
        val inner = tabs + "fun FlowContent.h(q: String) = tabs.forEach { q.let { a { dataOnClick(\"go('\${it}')\") } } }\n"
        // The text cannot tell what that `it` is: a hint, never the silence of the author's own word.
        assertEquals(listOf("hint \${it}"), severities(inner))
    }

    @Test
    fun `a value the text shows is a String stays a warning`() {
        val shown =
            listOf(
                "q + \"x\"",
                "n!!",
                "q as String",
                "xs[0]",
                "m[\"k\"]",
                "xs.first()",
            )
        val params = "q: String, n: String?, xs: List<String>, m: Map<String, String>"
        // A literal in a template's code takes its own quotes, unescaped, in the string around it.
        for (value in shown) assertEquals(listOf("warning \${$value}"), severities(clicked(params, "go('\${$value}')")), value)
    }

    @Test
    fun `a property is read only of a class of the file that Kotlin means`() {
        val nested = "import com.other.Item\nclass Page { class Item(val id: Long) }\n" + clicked("t: Item", "go('\${t.id}')")
        assertEquals(1, severities(nested).size, "nested")
        val list = "class List(val size: String)\n" + clicked("xs: List", "go('\${xs.size}')")
        assertEquals(listOf("warning \${xs.size}"), severities(list), "own List")
        val qualified = clicked("xs: com.acme.List<String>", "go('\${xs.size}')")
        assertEquals(1, severities(qualified).size, "qualified")
    }

    @Test
    fun `a name or a property the file shows is a String stays a warning`() {
        val shown =
            listOf(
                "class R(val q: String) { val name: String = q.trim() }\n" + clicked("r: R", "go('\${r.name}')"),
                "fun FlowContent.f(xs: List<String>) {\n    val s = xs.first()\n    p { dataOnClick(\"go('\${s}')\") }\n}\n",
                "fun FlowContent.f(q: String) {\n    var m = \"\"\n    m = q\n    p { dataOnClick(\"go('\${m}')\") }\n}\n",
            )
        for (body in shown) assertEquals(1, severities(body).count { it.startsWith("warning") }, body)
        val bodyOnly = "class B { val label: String = System.getenv(\"X\") }\n" + clicked("b: B", "go('\${b.label}')")
        assertEquals(listOf("warning \${b.label}"), severities(bodyOnly), "a class without brackets")
        val template = "class H(val q: String) { val name: String = \"Hi \$q\" }\n" + clicked("t: H", "go('\${t.name}')")
        assertEquals(listOf("warning \${t.name}"), severities(template), "a literal with a template")
        val number = "class N { val id: Long = 1 }\n" + clicked("t: N", "go('\${t.id}')")
        assertEquals(emptyList(), severities(number), "a number of a class without brackets")
    }

    @Test
    fun `the name of a value of an enum the file declares is one of its entries`() {
        val kind = "enum class Kind { SMALL, LARGE }\n"
        assertEquals(emptyList(), severities(kind + clicked("kind: Kind", "go('\${kind.name}')")))
        assertEquals(emptyList(), severities(kind + clicked("kind: Kind", "go('\${kind.name.lowercase()}')")))
    }

    @Test
    fun `the name or a property of a class that is not the file's enum is warned of`() {
        val inner =
            "object O {\n    class K(val name: String, val css: String)\n" +
                "    fun FlowContent.page(k: K) = b { dataOnClick(\"go('\${k.name}')\") }\n}\n"
        // Not the enum's entry, which would be let be: the K the object nests, which the text does not type further.
        assertEquals(listOf("unsafe-interpolation hint \${k.name}"), told("enum class K { A }\n" + inner))
        assertEquals(
            listOf("unsafe-interpolation hint \${k.css}"),
            told("enum class K(val css: String) { A(\"a\") }\n" + inner.replace("k.name", "k.css")),
        )
        // A `K` imported from elsewhere is not the file's enum, and its type is one the file does not show: a hint.
        assertEquals(
            listOf("unsafe-interpolation hint \${k.name}"),
            told("enum class K { A }\n" + clicked("k: K", "go('\${k.name}')"), imports = "import com.acme.K\n"),
        )
        assertEquals(
            listOf("unsafe-interpolation hint \${K.A.name}"),
            told("enum class K { A }\n" + clicked("", "go('\${K.A.name}')"), imports = "import com.acme.K\n"),
        )
    }
}
