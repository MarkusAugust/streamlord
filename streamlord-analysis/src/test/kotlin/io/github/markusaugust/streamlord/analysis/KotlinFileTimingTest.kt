package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test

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

    private fun grows(
        what: String,
        size: Int,
        src: (Int) -> String,
    ) = assertGrowsLinearly(what, size, src) { analyzer.analyzeKotlin(it) }

    @Test
    fun `each Trusted of what a lambda or a loop is given finds the lambda or the loop without reading the file before it again`() {
        grows(
            "Trusted of a lambda's value",
            250,
            file {
                "fun f$it(names: List<String>) = names.map { interpolate(\"<li>%s</li>\", Trusted(it)) }"
            },
        )
        grows(
            "Trusted of a loop's value",
            250,
            file {
                "fun f$it(ns: List<String>) { for (x in ns) println(interpolate(\"<li>%s</li>\", Trusted(x))) }"
            },
        )
    }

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
    fun `each attributes assignment finds its string without searching the strings before it`() {
        val assignments = file { "fun T.f$it() { attributes[\"data-on:click\"] = \"\\\$n$it++\" }" }
        grows("attributes assignments", 40, assignments)
        // What the IntelliJ plugin's spelling asks of a file.
        assertGrowsLinearly("attributes assignments listed", 40, assignments) { analyzer.attributesIndexes(it) }
    }

    @Test
    fun `the strings that are datastar's are named without reading the file again for each`() {
        val lines =
            file {
                "fun T.f$it() { dataOnClick(\"\\\$n$it++\"); dataBind(\"s$it\"); attributes[\"data-text\"] = \"\\\$n$it\"; " +
                    "patchElements(\"<p id=\\\"p$it\\\" data-show=\\\"\\\$n$it\\\">x</p>\"); val s = \"plain $it\" }"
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
        grows("values in an expression attribute", 20) { n ->
            "package p${copy++}\nfun f(a: String) = \"<div data-text=\\\"" +
                "\$a + ".repeat(n) +
                "1\\\"></div>\""
        }
    }

    @Test
    fun `each value without quotes is offered its quotes without reading the markup before it again`() {
        grows("unquoted values", 250) { n -> "package p${copy++}\nfun f(a: String) = \"<p>" + "<b title=\$a>x</b>".repeat(n) + "</p>\"" }
    }

    // The same, where interpolate is imported.
    private fun withInterpolate(body: (Int) -> String) =
        { n: Int -> "package p${copy++}\nimport $DOMAIN.Trusted\nimport $DOMAIN.interpolate\n" + body(n) }

    @Test
    fun `each literal of a block is told whether it stands in a marked value without going through every literal of the file`() {
        grows(
            "functions with a block of literals each",
            125,
            withInterpolate { n ->
                val vals = "val a = \"a\"; val b = \"b\"; val c = \"c\"; val d = \"d\""
                (0 until n).joinToString("\n") { "fun f$it(x: String) = interpolate { $vals; \"<p>\${+x}</p>\" }" }
            },
        )
    }

    @Test
    fun `each value a block marks finds the call the block is handed to without reading the block again`() {
        grows(
            "values marked in one literal of a block",
            50,
            withInterpolate { n -> "fun f(name: String) = interpolate { \"<p>" + "<b>\${+name}</b>".repeat(n) + "</p>\" }" },
        )
    }

    @Test
    fun `each val of a block finds the call the block is handed to without reading the block again`() {
        grows(
            "vals of a block that mark a value each",
            50,
            withInterpolate { n ->
                val vals = (1..n).joinToString("") { "    val v$it = \"<i>\${+x}</i>\"\n" }
                "fun f(x: String) = interpolate {\n$vals    \"<p>\$v1</p>\"\n}\n"
            },
        )
    }

    // Functions of one line each, the line written by [line] for the function's number, each with literals of its own
    // after it, [padding] of them, which every lookup over the whole file would go through.
    // The sizes below fail on the JVM without an index of the file, but the last grows only about five times without that of
    // markedTrustedLiteral; on JS, where each call costs more, they guard against growth only.
    private fun functions(
        padding: Int,
        line: (Int) -> String,
    ) = withInterpolate { n -> (0 until n).joinToString("\n") { line(it) + "\nval s$it = listOf(${"\"a\", ".repeat(padding)})" } }

    @Test
    fun `each literal is told whether it stands in a Trusted without going through every Trusted and block of the file`() {
        grows(
            "functions with a block and Trusted calls each",
            96,
            functions(0) {
                "fun f$it(x: String) = interpolate { \"<p>\${+x}</p>\" } + Trusted(\"<p>\$x</p>\").text + listOf(" +
                    "Trusted(\"a\"), ".repeat(16) + ")"
            },
        )
    }

    @Test
    fun `each placeholder call in a block, and each value handed to it, finds what it reads without going through the file`() {
        grows(
            "functions with a placeholder call in a block each",
            64,
            functions(128) { "fun f$it(x: String) = interpolate { \"<p>\${interpolate(\"<b>%s %s %s %s</b>\", x, x, x, x)}</p>\" }" },
        )
    }

    @Test
    fun `each Trusted handed to a placeholder call in a block finds its literal without going through the file`() {
        grows(
            "functions with a marked Trusted handed to a placeholder call in a block each",
            96,
            functions(64) { "fun f$it(x: String) = interpolate { \"<p>\${interpolate(\"<i>%s</i>\", Trusted(\"<b>\${+x}</b>\"))}</p>\" }" },
        )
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
