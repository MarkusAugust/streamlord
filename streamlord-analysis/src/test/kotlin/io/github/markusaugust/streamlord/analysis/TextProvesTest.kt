package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** By text alone a value is what the file shows it to be, and one of a type the file does not show is a hint, never a warning. */
class TextProvesTest {
    private val ours = "import io.github.markusaugust.streamlord.core.domain.*\n"

    private fun told(
        body: String,
        imports: String = "",
    ): List<String> {
        val src = ours + imports + "class T(val id: Long, val name: String)\n" + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map {
            "${it.code.id} ${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    @Test
    fun `a value of a type the file declares is what that type is`() {
        assertEquals(emptyList(), told("fun a(xs: List<String>, s: String): Html = interpolate { \"<p>\${xs.size} \${s.length}</p>\" }\n"))
        assertEquals(emptyList(), told("fun b(t: T): Html = interpolate { \"<p id=\\\"r-\${t.id}\\\">x</p>\" }\n"))
        val tabs = "private val tabs = listOf(\"a\", \"b\")\n"
        assertEquals(
            emptyList(),
            told(tabs + "fun h() = \"<nav>\${tabs.joinToString(\"\") { \"<a href=\\\"#\${it.lowercase()}\\\">\$it</a>\" }}</nav>\"\n"),
        )
        assertEquals(emptyList(), told("fun c(t: T) = \"\"\"<button data-on:click=\"@delete('/x/\${t.id}')\">x</button>\"\"\"\n"))
    }

    @Test
    fun `a String the file shows is warned of as before`() {
        assertEquals(
            listOf("interpolate-template warning \${t.name}"),
            told("fun d(t: T): Html = interpolate { \"<p>\${t.name}</p>\" }\n"),
        )
        assertEquals(
            listOf("unsafe-interpolation warning \${t.name}"),
            told("fun e(t: T) = \"\"\"<button data-on:click=\"@get('/x/\${t.name}')\">x</button>\"\"\"\n"),
        )
    }

    @Test
    fun `a value of a type the file does not show is a hint`() {
        assertEquals(
            listOf("interpolate-template hint \${o.id}"),
            told("fun f(o: Other): Html = interpolate { \"<p id=\\\"r-\${o.id}\\\">x</p>\" }\n"),
        )
        assertEquals(
            listOf("unsafe-interpolation hint \${o.id}"),
            told("fun g(o: Other) = \"\"\"<button data-on:click=\"@delete('/x/\${o.id}')\">x</button>\"\"\"\n"),
        )
    }

    @Test
    fun `an element of a list that holds anything but words is not the author's own`() {
        val tabs = "private val tabs = listOf(\"a\", \"<b>\")\n"
        assertEquals(
            listOf("unescaped-interpolation hint \$it"),
            told(tabs + "fun h() = \"<nav>\${tabs.joinToString(\"\") { \"<i>\$it</i>\" }}</nav>\"\n"),
        )
    }

    @Test
    fun `with a host a value of a type outside the table stays a warning`() {
        val src = ours + "fun g(c: Char): Html = interpolate { \"<p id=\\\"r-\${c}\\\" data-on:click=\\\"go('\$c')\\\">x</p>\" }\n"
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
        val body =
            "private val pages = listOf(\"a\", \"b\")\n" +
                "fun f(q: String) = \"<ul>\${pages.joinToString(\"\") { \"<li>\$it</li>\" }}</ul>\"\n"
        val source = Source(ours + body, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)
        val gathered = Analyzer().valueQuestions(source).map { it.start to it.end }.toSet()
        val asked = HashSet<Pair<Int, Int>>()
        Analyzer().analyzeKotlin(source.copy(valueAnswer = { start, end -> null.also { asked += start to end } }))
        assertEquals(emptySet(), asked - gathered)
    }

    private fun severities(body: String): List<String> {
        val src = ours + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map {
            "${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    @Test
    fun `an it of an inner lambda is not the element of the outer list`() {
        val tabs = "private val tabs = listOf(\"a\", \"b\")\n"
        val inner = tabs + "fun h(q: String) = tabs.joinToString(\"\") { q.let { \"\"\"<a data-on:click=\"go('\${it}')\">x</a>\"\"\" } }\n"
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
        for (value in shown) {
            val body = "fun f($params) = \"\"\"<p data-on:click=\"go('\${$value}')\">x</p>\"\"\"\n"
            assertEquals(listOf("warning \${$value}"), severities(body), value)
        }
    }

    @Test
    fun `a property is read only of a class of the file that Kotlin means`() {
        val nested =
            "import com.other.Item\nclass Page { class Item(val id: Long) }\n" +
                "fun a(t: Item) = \"\"\"<p data-on:click=\"go('\${t.id}')\">x</p>\"\"\"\n"
        assertEquals(1, severities(nested).size, "nested")
        val list = "class List(val size: String)\nfun b(xs: List) = \"\"\"<p data-on:click=\"go('\${xs.size}')\">x</p>\"\"\"\n"
        assertEquals(listOf("warning \${xs.size}"), severities(list), "own List")
        val qualified = "fun c(xs: com.acme.List<String>) = \"\"\"<p data-on:click=\"go('\${xs.size}')\">x</p>\"\"\"\n"
        assertEquals(1, severities(qualified).size, "qualified")
    }

    @Test
    fun `a name or a property the file shows is a String stays a warning`() {
        val shown =
            listOf(
                "class R(val q: String) { val name: String = q.trim() }\nfun f(r: R) = \"\"\"<p data-on:click=\"go('\${r.name}')\">x</p>\"\"\"\n",
                "fun f(xs: List<String>): String {\n    val s = xs.first()\n    return \"\"\"<p data-on:click=\"go('\${s}')\">x</p>\"\"\"\n}\n",
                "fun f(q: String): String {\n    var m = \"\"\n    m = q\n    return \"\"\"<p data-on:click=\"go('\${m}')\">x</p>\"\"\"\n}\n",
            )
        for (body in shown) assertEquals(1, severities(body).count { it.startsWith("warning") }, body)
        val bodyOnly =
            "class B { val label: String = System.getenv(\"X\") }\n" +
                "fun g(b: B) = \"\"\"<p data-on:click=\"go('\${b.label}')\">x</p>\"\"\"\n"
        assertEquals(listOf("warning \${b.label}"), severities(bodyOnly), "a class without brackets")
        val template =
            "class H(val q: String) { val name: String = \"Hi \$q\" }\n" +
                "fun h(t: H) = \"\"\"<p data-on:click=\"go('\${t.name}')\">x</p>\"\"\"\n"
        assertEquals(listOf("warning \${t.name}"), severities(template), "a literal with a template")
        val number = "class N { val id: Long = 1 }\nfun n(t: N) = \"\"\"<p data-on:click=\"go('\${t.id}')\">x</p>\"\"\"\n"
        assertEquals(emptyList(), severities(number), "a number of a class without brackets")
    }

    @Test
    fun `a library's attributes beside a table read as beside any other tag`() {
        val body =
            "import no.lotek.Lt\nclass Order(val id: Long)\n" +
                "fun table(orders: List<Order>): Html =\n" +
                "    interpolate { \"\"\"<table \${+Lt.table()} id=\"o\"><caption \${+Lt.srOnly()}>x</caption></table>\"\"\" }\n" +
                "fun heading(): Html = interpolate { \"\"\"<h1 \${+Lt.heading()}>x</h1>\"\"\" }\n"
        assertEquals(emptyList(), severities(body))
        val extension =
            "import no.lotek.Lt\nfun Lt.table(): Html = Html(\"\")\n" +
                "fun t(): Html = interpolate { \"\"\"<table \${+Lt.table()}>x</table>\"\"\" }\n"
        assertEquals(1, severities(extension).size, "the file's own function on a receiver")
    }

    @Test
    fun `a value of a type the file does not show is a hint in a style too`() {
        assertEquals(
            listOf("hint \${o.amount}"),
            severities("fun f(o: Other) = \"\"\"<td style=\"width: \${o.amount}px\">x</td>\"\"\"\n"),
        )
    }

    @Test
    fun `the name of a value of an enum the file declares is one of its entries`() {
        val kind = "enum class Kind { SMALL, LARGE }\n"
        assertEquals(emptyList(), severities(kind + "fun f(kind: Kind) = \"\"\"<span class=\"\${kind.name.lowercase()}\">x</span>\"\"\"\n"))
        assertEquals(emptyList(), severities(kind + "fun g(kind: Kind) = \"\"\"<p data-on:click=\"go('\${kind.name}')\">x</p>\"\"\"\n"))
    }

    @Test
    fun `the name or a property of a class that is not the file's enum is warned of`() {
        val inner = "object O {\n    class K(val name: String, val css: String)\n    fun page(k: K) = \"<b class=\${k.name}>x</b>\"\n}\n"
        assertEquals(listOf("unsafe-interpolation warning \${k.name}"), told("enum class K { A }\n" + inner))
        assertEquals(
            listOf("unsafe-interpolation warning \${k.css}"),
            told("enum class K(val css: String) { A(\"a\") }\n" + inner.replace("k.name", "k.css")),
        )
        assertEquals(
            listOf("unsafe-interpolation warning \${k.name}"),
            told("enum class K { A }\nfun page(k: K) = \"<b class=\${k.name}>x</b>\"\n", imports = "import com.acme.K\n"),
        )
        assertEquals(
            listOf("unsafe-interpolation warning \${K.A.name}"),
            told("enum class K { A }\nfun page() = \"<b class=\${K.A.name}>x</b>\"\n", imports = "import com.acme.K\n"),
        )
    }
}
