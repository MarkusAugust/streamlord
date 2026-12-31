package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Each of these read the source before a call or a value again for every one there is, and took
 * seconds on a file or a string of a few thousand: the declarations before each `dataSignals`, the
 * file lexed again for each call handed a variable, the expression before each value, the arguments
 * of a call from its start for each template in them.
 */
class KotlinFileTimingTest {
    private val analyzer = Analyzer()
    private var copy = 0

    // A package of its own each time, so nothing of an earlier pass is cached for it.
    private fun file(body: (Int) -> String) = { n: Int -> "package p${copy++}\n" + (0 until n).joinToString("\n", transform = body) }

    private fun importing(
        name: String,
        body: (Int) -> String,
    ) = { n: Int -> file { "" }(0) + "import no.sobernetics.streamlord.html.$name\n" + (0 until n).joinToString("\n", transform = body) }

    private fun grows(
        what: String,
        size: Int,
        src: (Int) -> String,
    ) = assertGrowsLinearly(what, size, src) { analyzer.analyzeKotlin(it) }

    @Test
    fun `each dataSignals call is read with the declarations before it, which are read once`() {
        grows("dataSignals calls", 20, file { "fun f$it() = div { val s$it = Form(); dataSignals(codec.toJsonValue(s$it)) }" })
    }

    @Test
    fun `each SSE call's literal arguments are judged without reading the calls before it`() {
        grows(
            "SSE calls with literal arguments",
            40,
            file {
                "suspend fun S.f$it() { patchSignals(\"[$it]\", eventId = \"\"); redirect(\"javascript:$it\"); executeScript(\"x()\", retry = 0.seconds) }"
            },
        )
    }

    @Test
    fun `each element's hidden and novalidate are looked for in the element, not to the end of the file`() {
        grows("elements with dataShow", 60, file { "fun T.f$it() = div { dataShow(\"\\\$n$it\") }" })
        grows(
            "forms with an indicator",
            40,
            file { "fun T.f$it() = form { button { dataIndicator(\"n$it\"); dataOnClick(post(\"/x\")) } }" },
        )
    }

    @Test
    fun `the imports are read once for all the fixes that need them`() {
        grows("hidden elements with dataShow", 60, importing("dataShow") { "fun T.f$it() = div { hidden = true; dataShow(\"\\\$n$it\") }" })
    }

    @Test
    fun `the elements of a marked list and the lambdas a marked parameter is given are found once each`() {
        val list = importing("*") { "fun T.f$it(@DatastarExpression l: List<String>) { l.forEach { div { dataShow(it) } } }" }
        grows("elements of a marked list", 40, list)
        val lambda =
            importing("*") { "fun T.f$it(@DatastarExpression g: () -> String) = dataShow(g())\nfun T.h$it(q: String) { f$it { q } }" }
        grows("lambdas", 40, lambda)
    }

    @Test
    fun `each attributes assignment finds its string without searching the strings before it`() {
        val assignments = file { "fun T.f$it() { attributes[\"data-on:click\"] = \"\\\$n$it++\" }" }
        grows("attributes assignments", 40, assignments)
        // What the IntelliJ plugin's spelling asks of a file.
        assertGrowsLinearly("attributes assignments listed", 40, assignments) { analyzer.attributesIndexes(it, "data-") }
    }

    @Test
    fun `the maps and pairs of expressions are read once each`() {
        val given =
            file {
                "fun T.f$it(q: String) { attributes.put(\"data-text\", q); attributes += Pair(\"data-show\", q)\n" +
                    "dataOnClick(get(\"/a\") { headerExprs = headerExprs + mapOf(\"X\" to q) }) }"
            }
        grows("attributes and headers given in maps", 40, given)
        grows("entries of one map", 60) { n ->
            "package p${copy++}\nfun T.f(q: String) = dataOnClick(get(\"/a\") { headerExprs = mapOf(" +
                (0 until n).joinToString { "\"X$it\" to q" } + ") })"
        }
        grows("maps added together", 40) { n ->
            "package p${copy++}\nfun T.f(q: String) = dataOnClick(get(\"/a\") { headerExprs = headerExprs" +
                (0 until n).joinToString("") { " + (\"X$it\" to q)" } + " })"
        }
        grows("entries of a map being built", 40) { n ->
            "package p${copy++}\nfun T.f(q: String) = dataOnClick(get(\"/a\") { headerExprs = buildMap {" +
                (0 until n).joinToString("\n") { "put(\"X$it\", q)" } + "} })"
        }
    }

    @Test
    fun `the parts of a destructuring are found without reading the file again`() {
        val parts = importing("*") { "fun T.f$it() { val (a, b) = Pair(signal(\"a\"), signal(\"b\")); dataShow(\"\$a && \$b\") }" }
        grows("destructured pairs", 40, parts)
    }

    @Test
    fun `each value a var is given is found without reading the file again`() {
        val one = importing("*") { "fun T.f$it(c: Boolean) { var e = signal(\"a\"); if (c) e = not(\"a\"); e += \" && b\"; dataShow(e) }" }
        grows("vars given values", 40, one)
        grows("values one var is given", 40) { n ->
            "package p${copy++}\nimport no.sobernetics.streamlord.html.*\nfun T.f() { var e = signal(\"a\")\n" +
                (0 until n).joinToString("\n") { "e += \" && b\"" } + "\ndataShow(e) }"
        }
        grows("a var beside lambdas and arguments of its name", 40) { n ->
            "package p${copy++}\nimport no.sobernetics.streamlord.html.*\nfun T.f(l: List<String>) { var e = signal(\"a\")\n" +
                (0 until n).joinToString("\n") { "l.forEach { e -> println(e) }\ngo(e = \"x\"); dataShow(e)" } + " }"
        }
    }

    @Test
    fun `a map many options are given is read once, and one left open is not read to the end for each`() {
        grows("options given one map", 40) { n ->
            "package p${copy++}\nval H = mapOf(" + (0 until n).joinToString { "\"X$it\" to readln()" } + ")\n" +
                (0 until n).joinToString("\n") { "fun T.f$it() = dataOnClick(get(\"/a\") { headerExprs = H })" }
        }
        grows("pairs left open", 40, file { "fun T.f$it(q: String) { attributes += \"data-text\" to js(q" })
    }

    @Test
    fun `the strings that are datastar's are named without reading the file again for each`() {
        val lines =
            file {
                "fun T.f$it() { dataOnClick(\"\\\$n$it++\"); dataBind(\"s$it\"); attributes[\"data-text\"] = \"\\\$n$it\"; " +
                    "dataShow(\"\\\$n$it\"); val s = \"plain $it\" }"
            }
        assertGrowsLinearly("datastar strings named", 40, lines) { src ->
            analyzer.datastarStrings(Source(src, SourceLanguage.KOTLIN, modules = Modules.known(true, true)))
        }
    }

    @Test
    fun `a call handed a variable does not lex the file again`() {
        grows(
            "patchElements calls with a mode and no selector",
            20,
            file {
                "fun f$it(h: String) = sse.patchElements(h, mode = ElementPatchMode.INNER)"
            },
        )
    }

    @Test
    fun `a call with a mode and no selector is told so without reading the file before it`() {
        grows(
            "patchElements calls that need a selector",
            20,
            file {
                "fun f$it() = sse.patchElements(\"<p>x</p>\", mode = ElementPatchMode.INNER)"
            },
        )
    }

    @Test
    fun `each value in one expression is told whether it stands in a string without reading the expression again`() {
        grows("values in a DSL expression", 20) { n ->
            "package p${copy++}\nfun f(a: String) = div { dataOnClick(\"" + "\$a + ".repeat(n) +
                "1\") }"
        }
    }

    // A function of the DSL with the calls a page has: actions, one with options, a template, an assignment and an HTML string.
    private fun page(i: Int) =
        """
        fun FlowContent.f$i(id: String) {
            div {
                dataSignals("{count$i: 0}")
                button { dataOnClick("@get('/x', {retry: 'error'})") }
                button { dataOnClick("@post('/x/${'$'}{id}')") }
                span { dataText("\${'$'}count$i + 1") }
                input { attributes["data-bind:name$i"] = "" }
                unsafe { +"<p data-on:click=\"@delete('/y')\">${'$'}id</p>" }
            }
        }
        """.trimIndent()

    @Test
    fun `a file of functions with DSL calls is read in a time that grows with the file`() {
        grows("functions with DSL calls", 20, file(::page))
    }

    @Test
    fun `each template inside a call's arguments is placed without reading the call from its start again`() {
        grows("DSL calls inside the arguments of one call", 100) { n ->
            "package p${copy++}\nsuspend fun f(sse: S, id: String) = sse.patchElements(createHTML().div {\n" +
                (0 until n).joinToString("\n") { "    button { dataOnClick(\"@get('/x/\${id}', {retry: 'error'})\") }" } + "\n})\n"
        }
    }
}
