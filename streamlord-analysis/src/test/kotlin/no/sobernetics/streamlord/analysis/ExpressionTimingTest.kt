package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test

/** An expression of a few thousand action calls is judged in time that grows with its length. */
class ExpressionTimingTest {
    private val analyzer = Analyzer()

    @Test
    fun `an expression of many action calls`() {
        assertGrowsLinearly(
            "action calls",
            20,
            { n -> (0 until n).joinToString("; ") { "@get('/x/$it')" } },
        ) { analyzer.validateExpression(it) }
    }

    // The parser reads the arguments, the options and the values below: each grows with its text.
    @Test
    fun `an action call with many arguments and an options object of many keys`() {
        assertGrowsLinearly(
            "arguments and option keys",
            20,
            { n -> "<div data-on:click=\"@post('/x', {" + (0 until n).joinToString(", ") { "retry$it: [1, {a: 'b'}]" } + "})\"></div>" },
        ) { analyzer.analyzeHtml(it) }
    }

    // A value read from where it starts reads nothing of the line before it.
    @Test
    fun `each value of a long object on one line, read where it starts`() {
        assertGrowsLinearly(
            "values read where they start",
            20,
            { n -> "k: 1,".repeat(n) },
        ) { body -> for (i in 0 until body.length / 5) JsParser.expression(body, i * 5 + 3) }
    }

    @Test
    fun `a computed object of many values and a filter of many keys`() {
        assertGrowsLinearly(
            "computed values and filter keys",
            20,
            { n ->
                "<div data-computed=\"{" + (0 until n).joinToString(", ") { "v$it: [1, 2 + \$a]" } + "}\" data-json-signals=\"{" +
                    (0 until n).joinToString(", ") { "include$it: /a/" } + "}\"></div>"
            },
        ) { analyzer.analyzeHtml(it) }
    }

    @Test
    fun `an expression written as one value with many commas`() {
        assertGrowsLinearly(
            "comma operator",
            20,
            { n ->
                "import no.sobernetics.streamlord.html.*\nfun f() = div { dataOnClick(postExpr(\"'/a', " +
                    (0 until n).joinToString(", ") { "\$x$it" } +
                    "\")) }"
            },
        ) { analyzer.analyzeKotlin(it) }
    }

    @Test
    fun `an expression of many values, each looked at beside the text before and after it`() {
        for (one in listOf("\$open_\$id", "a && \${set(\"x\", 1)}")) {
            assertGrowsLinearly(
                one,
                40,
                { n ->
                    "import no.sobernetics.streamlord.html.*\nfun DIV.f(id: Int) { dataOnClick(\"${(0 until n).joinToString(
                        "; ",
                    ) { one }}\") }"
                },
            ) { analyzer.analyzeKotlin(it) }
        }
    }

    @Test
    fun `a datastar-fetch handler of many switches over the event's type`() {
        assertGrowsLinearly(
            "switches over evt.detail.type",
            20,
            { n ->
                "<div data-on:datastar-fetch=\"" + (0 until n).joinToString("; ") { "switch (evt.detail.type) { case 'nope$it': 1 }" } +
                    "\"></div>"
            },
        ) { analyzer.analyzeHtml(it) }
    }

    // Each `//` after the await could start a comment of its own or be the last one's text: read with a pattern, the
    // ways multiplied on JavaScript's engine, and VS Code stopped for 44 s at twenty.
    @Test
    fun `an await before an error, after many line comments`() {
        assertGrowsLinearly(
            "line comments after an await",
            20,
            { n -> "<div data-on:click=\"await " + "// ".repeat(n) + "\n x 1\"></div>" },
        ) { analyzer.analyzeHtml(it) }
    }

    @Test
    fun `an expression of many action calls with options`() {
        assertGrowsLinearly(
            "action calls with options",
            20,
            { n -> (0 until n).joinToString("; ") { "@post('/x', {retry: 'never', retryInterval: $it, filterSignals: {include: /a/}})" } },
        ) { analyzer.validateExpression(it) }
    }

    @Test
    fun `a computed of many assignments and updates`() {
        assertGrowsLinearly(
            "computed side effects",
            20,
            { n -> "<div data-computed:a=\"" + (0 until n).joinToString(" + ") { "(\$b$it = 1) + ++  \$c$it" } + "\"></div>" },
        ) { analyzer.analyzeHtml(it) }
    }

    @Test
    fun `a tag of many plain attributes under an alias, and an indicator after an init`() {
        assertGrowsLinearly(
            "attributes under an alias",
            20,
            { n ->
                "<div data-init=\"@get('/x')\" " + (0 until n).joinToString(" ") { "data-on:e$it=\"\$a$it\" data-text=\"\$b\"" } +
                    " data-indicator:i></div>"
            },
        ) { analyzer.analyzeHtml(Source(it, SourceLanguage.HTML, "data-star-")) }
    }

    @Test
    fun `a file of DSL calls with modifiers`() {
        assertGrowsLinearly(
            "modifier lambdas",
            20,
            { n ->
                "import no.sobernetics.streamlord.html.*\nfun DIV.f() {\n" +
                    (0 until n).joinToString(
                        "\n",
                    ) { "    dataOnInterval(\"@get('/t')\") { leading = true; viewTransition = \"x\" == \"y\" }" } +
                    "\n}"
            },
        ) { analyzer.analyzeKotlin(it) }
    }

    @Test
    fun `an init of many functions nested in one another, before an indicator`() {
        assertGrowsLinearly(
            "function bodies",
            20,
            { n -> "<div data-init=\"" + "f(() => ".repeat(n) + "@get('/x')" + ")".repeat(n) + "\" data-indicator=\"busy\"></div>" },
        ) { analyzer.analyzeHtml(it) }
    }
}
