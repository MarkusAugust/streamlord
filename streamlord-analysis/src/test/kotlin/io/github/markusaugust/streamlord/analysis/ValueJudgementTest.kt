package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the corpus cannot hold: the editor's own facts about a placeholder, and the time a large file
 * takes.
 */
class ValueJudgementTest {
    private val analyzer = Analyzer()

    private fun interpolation(
        src: String,
        opts: Source,
    ) = analyzer.analyzeKotlin(opts.copy(text = src)).filter { it.code == IssueCode.UNESCAPED_INTERPOLATION }.map { it.severity }

    /** Each issue on [src] as its code, its severity and the first line of what it is said of, given the editor's [answer]. */
    private fun shown(
        src: String,
        answer: ((Int, Int) -> ValueAnswer?)?,
    ) = analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, valueAnswer = answer)).map {
        "${it.code.id} ${it.severity} ${src.substring(it.start, it.end).substringBefore('\n')}"
    }

    @Test
    fun `a value looked up in a map may be null, so marking it is offered and not preferred, and the message says why`() {
        // A template writes null for a key the map does not hold, and interpolate writes nothing.
        for (type in listOf("Map<String, String>", "MutableMap<String, String>", "HashMap<String, String>")) {
            val src = "fun f(m: $type) = \"<p title=\\\"\${m[\"k\"]}\\\">x</p>\""
            val issue = analyzer.analyzeKotlin(src).single()
            val rewrite = issue.fixes.single { it.title.startsWith("Mark the values with +") }
            assertEquals(false, rewrite.preferred, type)
            assertTrue("interpolate writes nothing for" in issue.message, issue.message)
        }
        // An index into a list is no lookup that may miss.
        val list = "fun f(m: List<String>) = \"<p title=\\\"\${m[0]}\\\">x</p>\""
        assertEquals(
            true,
            analyzer
                .analyzeKotlin(list)
                .single()
                .fixes
                .single()
                .preferred,
        )
    }

    @Test
    fun `a block written in the parentheses of interpolate is read as a block`() {
        val head = "import io.github.markusaugust.streamlord.core.domain.interpolate\n\n"
        val unmarked = head + "fun f(name: String) = interpolate({ \"<p title=\\\"\$name\\\">x</p>\" })"
        val issue = analyzer.analyzeKotlin(unmarked).single()
        assertEquals(IssueCode.INTERPOLATE_TEMPLATE, issue.code)
        assertEquals(
            head + "fun f(name: String) = interpolate({ \"<p title=\\\"\${+name}\\\">x</p>\" })",
            issue.fixes.single().apply(unmarked),
        )
        val refused = head + "fun f(name: String) = interpolate( { \"<p data-text=\\\"\${+name}\\\"></p>\" } )"
        assertEquals(
            listOf(IssueCode.UNSAFE_INTERPOLATION to Severity.ERROR),
            analyzer.analyzeKotlin(refused).map { it.code to it.severity },
        )
        val marked = head + "fun f(name: String) = interpolate({ \"<p title=\\\"\${+name}\\\">x</p>\" })"
        assertEquals(emptyList(), analyzer.analyzeKotlin(marked))
    }

    @Test
    fun `a this in a template of a string in a value, or after a quote character, keeps the string out of a block`() {
        val nested = "class Row(val name: String) {\n    fun cell() = \"<p title=\\\"\${\"Hi \${this.name}\".trim()}\\\">x</p>\"\n}"
        val quoted =
            "class Row(val a: String) {\n    fun cell(c: Char) = \"<p title=\\\"\${if (c == '\"') this.a else \"x\"}\\\">y</p>\"\n}"
        for (src in listOf(nested, quoted)) {
            val issues = analyzer.analyzeKotlin(src)
            assertEquals(emptyList(), issues.flatMap { it.fixes }.filter { it.title.startsWith("Mark the values with +") }, src)
            assertTrue(issues.any { "are the block's" in it.message }, issues.map { it.message }.toString())
        }
    }

    @Test
    fun `a name set to a mark is the mark where it is written, whatever letters it has`() {
        val head = "import io.github.markusaugust.streamlord.core.domain.interpolate\n\n"
        val src = head + "fun f(year: String) = interpolate {\n    val år = +year\n    \"<p title=\\\"\$år\\\">x</p>\"\n}"
        assertEquals(emptyList(), analyzer.analyzeKotlin(src).map { it.message })
    }

    @Test
    fun `a block after the prefixes in the parentheses, or passed by name, is read as a block`() {
        val head = "import io.github.markusaugust.streamlord.core.domain.interpolate\n\n"
        val after = head + "fun f(name: String) = interpolate(listOf(\"data-x-\"), { \"<p data-x-text=\\\"\${+name}\\\"></p>\" })"
        assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION to Severity.ERROR), analyzer.analyzeKotlin(after).map { it.code to it.severity })
        val named = head + "fun f(name: String) = interpolate(block = { \"<p title=\\\"\$name\\\">x</p>\" })"
        assertEquals(listOf(IssueCode.INTERPOLATE_TEMPLATE), analyzer.analyzeKotlin(named).map { it.code })
    }

    @Test
    fun `a name the editor resolves to no constant is none, and markup is markup whatever its type`() {
        // The text takes both for the author's own: a literal of markup, a workspace constant.
        val src = "fun f(b: Boolean) = \"<p>\${if (b) \"<b>x</b>\" else \"<i>y</i>\"} \$LABEL</p>\""
        val text = Source("", SourceLanguage.KOTLIN, constants = setOf("LABEL"))
        assertEquals(emptyList(), interpolation(src, text))
        val typed = text.copy(valueAnswer = { _, _ -> answerGiving(ValueFact.STRING) })
        assertEquals(listOf("\$LABEL"), analyzer.analyzeKotlin(typed.copy(text = src)).map { src.substring(it.start, it.end) })
    }

    @Test
    fun `what a value is built on is what the editor says it is, whatever its declaration reads as`() {
        // A star import can make `Html` another package's, which the text cannot see.
        val src = "import com.acme.*\nfun f(items: List<Html>, h: Html) = \"<ul>\${items.joinToString(\"\")} \${h.text}</ul>\""
        val shown = { items: String, h: String ->
            val types = mapOf("items" to items, "h" to h)
            val answered =
                Source(src, SourceLanguage.KOTLIN, valueAnswer = { s, e -> ValueAnswer(types[src.substring(s, e)] ?: "kotlin.String") })
            analyzer.analyzeKotlin(answered).map { src.substring(it.start, it.end) }
        }
        val core = "io.github.markusaugust.streamlord.core.domain.Html"
        assertEquals(emptyList(), shown("kotlin.collections.List<$core>", core))
        assertEquals(listOf("\${items.joinToString(\"\")}", "\${h.text}"), shown("kotlin.collections.List<com.acme.Html>", "com.acme.Html"))
    }

    @Test
    fun `the text of a val set to a block is read as the block's, in both editors`() {
        // `h.text` is the text of the block `h` is set to: raw where it gives a name, escaped markup where it gives a literal.
        val src =
            """
            import io.github.markusaugust.streamlord.core.domain.interpolate
            fun raw(name: String): String {
                val h = interpolate { name }
                return "<p>${'$'}{h.text}</p>"
            }
            fun written(): String {
                val h = interpolate { "<b>x</b>" }
                return "<p>${'$'}{h.text}</p>"
            }
            """.trimIndent()

        // IntelliJ answers core's Html for `h`, and the String of `name`.
        fun ide(
            s: Int,
            e: Int,
        ) = ValueAnswer(if (src.substring(s, e) == "h") CORE_HTML else "kotlin.String")
        assertEquals(listOf("unescaped-interpolation WARNING \${h.text}"), shown(src, ::ide))
        assertEquals(listOf("unescaped-interpolation HINT \${h.text}"), shown(src, null))
    }

    @Test
    fun `a when branch that is an if over several lines is taken apart`() {
        val src =
            """
            import io.github.markusaugust.streamlord.core.domain.interpolate
            fun choice(c: Boolean, d: Boolean, label: String) =
                "<p>${'$'}{interpolate {
                    when {
                        c ->
                            if (d)
                                label
                            else
                                "<b>x</b>"
                        else -> "<i>y</i>"
                    }
                }.text}</p>"
            fun written(c: Boolean, d: Boolean) =
                "<p>${'$'}{interpolate {
                    when {
                        c ->
                            if (d)
                                "<b>a</b>"
                            else
                                "<b>x</b>"
                        else -> "<i>y</i>"
                    }
                }.text}</p>"
            """.trimIndent()

        // IntelliJ answers core's Html for each block. `written`'s branches give only literals, so nothing is said of it.
        fun ide(
            s: Int,
            e: Int,
        ) = ValueAnswer(if (src.substring(s, e).trimStart('(').startsWith("interpolate {")) CORE_HTML else "kotlin.String")
        // The branch may give `label`, a String: raw markup, which IntelliJ's answer of core's Html does not make safe.
        assertEquals(listOf("unescaped-interpolation WARNING \${interpolate {"), shown(src, ::ide))
        assertEquals(listOf("unescaped-interpolation HINT \${interpolate {"), shown(src, null))
    }

    @Test
    fun `the text of a block that gives a value of its own is raw though the editor says it is core's Html`() {
        // Core takes `name` as the markup itself; the type says only whose Html it is.
        val src =
            """
            import io.github.markusaugust.streamlord.core.domain.interpolate
            fun raw(name: String) = "<p>${'$'}{interpolate { name }.text}</p>"
            fun nested(title: String) = interpolate { "<p>${'$'}{interpolate { title }.text}</p>" }
            fun bracketed(id: String) = "<p>${'$'}{(interpolate { id }).text}</p>"
            fun sum(tag: String) = "<p>${'$'}{interpolate { "<b>" + tag }.text}</p>"
            fun ok(x: String) = "<p>${'$'}{interpolate { "<b>${'$'}{+x}</b>" }.text}</p>"
            fun branch(c: Boolean) = "<p>${'$'}{interpolate { if (c) "<b>a</b>" else "<i>b</i>" }.text}</p>"
            fun choice(c: Boolean) = "<p>${'$'}{interpolate { when { c -> "<b>a</b>"; else -> "<i>b</i>" } }.text}</p>"
            fun ran(x: String) = "<p>${'$'}{interpolate { run { "<b>${'$'}{+x}</b>" } }.text}</p>"
            fun trimmed(x: String) = "<p>${'$'}{interpolate { ""${'"'}<b>${'$'}{+x}</b>""${'"'}.trimIndent() }.text}</p>"
            fun arrow(x: String) = "<p>${'$'}{interpolate { -> "<b>${'$'}{+x}</b>" }.text}</p>"
            fun lines(c: Boolean, label: String) =
                "<p>${'$'}{interpolate {
                    if (c)
                        label
                    else
                        "<b>x</b>"
                }.text}</p>"
            fun entries(c: Boolean) =
                "<p>${'$'}{interpolate {
                    when {
                        c ->
                            "<b>a</b>"
                        else -> "<i>b</i>"
                    }
                }.text}</p>"
            fun steps(c: Boolean) = "<p>${'$'}{interpolate { if (c) { val a = 1; "<b>x</b>" } else "<i>y</i>" }.text}</p>"
            fun wrapped() = "<p>${'$'}{(interpolate { "<b>x</b>" }).text}</p>"
            const val HEADER = "<b>h</b>"
            fun header() = "<p>${'$'}{interpolate { HEADER }.text}</p>"
            """.trimIndent()
        val core = "io.github.markusaugust.streamlord.core.domain.Html"

        fun shown(answer: ((Int, Int) -> ValueAnswer?)?) =
            analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, valueAnswer = answer)).map {
                "${it.code.id} ${it.severity} ${src.substring(it.start, it.end)}"
            }

        // Where the editor knows the value is a String, an unescaped one is a warning; where nothing is known, a hint.
        fun expected(unescaped: Severity) =
            listOf(
                "unescaped-interpolation $unescaped \${interpolate { name }.text}",
                "interpolate-template WARNING \${interpolate { title }.text}",
                "unescaped-interpolation $unescaped \${(interpolate { id }).text}",
                "unescaped-interpolation $unescaped \${interpolate { \"<b>\" + tag }.text}",
                "interpolate-template WARNING tag",
                "unescaped-interpolation $unescaped \${interpolate {\n        if (c)\n            label\n        else\n            \"<b>x</b>\"\n    }.text}",
            )
        // The editor answers core's Html for each block, as IntelliJ does; VS Code answers nothing.
        val ide = {
            s: Int,
            e: Int,
            ->
            ValueAnswer(if (src.substring(s, e).trimStart('(').startsWith("interpolate {")) core else "kotlin.String")
        }
        assertEquals(expected(Severity.WARNING), shown(ide))
        // The text alone cannot tell what HEADER holds.
        assertEquals(expected(Severity.HINT) + "unescaped-interpolation HINT \${interpolate { HEADER }.text}", shown(null))
    }

    @Test
    fun `a declaration the editor found in another file is read as one of this file is`() {
        val src = "fun f() = \"<p>\${badge()}</p>\""
        val shown = { declaration: String? ->
            val answered =
                Source(src, SourceLanguage.KOTLIN, valueAnswer = {
                    _,
                    _,
                    ->
                    ValueAnswer("kotlin.String", declaration = declaration)
                })
            analyzer.analyzeKotlin(answered).map { it.severity }
        }
        assertEquals(listOf(Severity.WARNING), shown(null))
        assertEquals(emptyList(), shown("fun badge(): String = \"<b>new</b>\""))
        assertEquals(emptyList(), shown("private val badge = \"<b>new</b>\""))
        assertEquals(emptyList(), shown("fun badge(): String {\n    if (open) return \"<b>a</b>\"\n    return \"<i>b</i>\"\n}"))
        assertEquals(emptyList(), shown("fun <T> List<T>.badge() = \"<p>\" + this + \"</p>\""))
        assertEquals(listOf(Severity.WARNING), shown("fun badge(): String = load()"))
        assertEquals(listOf(Severity.WARNING), shown("fun badge(q: String): String {\n    if (open) return \"<b>a</b>\"\n    return q\n}"))
        assertEquals(listOf(Severity.WARNING), shown("class Badge"))
    }

    @Test
    fun `a message that advises interpolate without offering the rewrite says why`() {
        val src = "fun card(title: String) = \"<h2>\${title.escaped()}</h2>\""
        val issue = analyzer.analyzeKotlin(src).single()
        assertTrue("with + in interpolate { }" in issue.message, issue.message)
        assertEquals(emptyList(), issue.fixes.filter { it.title.startsWith("Mark the values with +") })
        assertTrue("No quick fix" in issue.message, issue.message)
    }

    @Test
    fun `a value whose shape says it is a number or a boolean gets the rewrite and is never marked as markup`() {
        // Trusted takes a String, so Trusted(n.dec()) does not compile for an Int; interpolate writes a number as it is.
        val values =
            listOf(
                "n.dec()",
                "n.inc()",
                "xs.count()",
                "xs.count { it.isEmpty() }",
                "x * 7 % 13",
                "-n",
                "!flag",
                "s.isEmpty()",
                "xs.indexOf(s)",
            )
        val declared = "n: Int, a: Int, b: Int, flag: Boolean, s: String, xs: List<String>, x: Any"
        for (value in values) {
            val src = "fun f($declared) = \"<td>\${$value}</td>\""
            val titles =
                analyzer
                    .analyzeKotlin(src)
                    .single()
                    .fixes
                    .map { it.title }
            assertTrue(titles.any { it.startsWith("Mark the values with +") }, "$value: $titles")
            assertTrue(titles.none { it.endsWith(" as markup") }, "$value: $titles")
        }
        // A comparison or a test is a Boolean whatever it compares, arithmetic of numbers the text shows is a number, and so is the
        // size of a collection or a String the file declares.
        for (value in listOf("a == b", "a < b", "s in xs", "n * 7 % 13", "a - b", "n.toInt() / 2", "xs.size", "s.length")) {
            assertEquals(emptyList(), analyzer.analyzeKotlin("fun f($declared) = \"<td>\${$value}</td>\""), value)
        }
        // A generic call is no comparison, and a call of the author's may still give markup.
        val generic = "fun <T> foo(a: T) = \"\$a\"\nfun f(a: String) = \"<td>\${foo<String>(a)}</td>\""
        assertTrue(
            analyzer
                .analyzeKotlin(generic)
                .single()
                .fixes
                .none { it.title.startsWith("Mark the values with +") },
        )
    }

    /** The issues on [src] where the editor says the last [value] in it is [fact], as code and the text they cover. */
    private fun told(
        src: String,
        value: String,
        fact: ValueFact,
    ): List<Pair<IssueCode, String>> {
        val at = src.lastIndexOf(value)
        val opts =
            Source(src, SourceLanguage.KOTLIN, valueAnswer = { start, end ->
                answerGiving(fact).takeIf {
                    start == at &&
                        end == at + value.length
                }
            })
        return analyzer.analyzeKotlin(opts).map { it.code to src.substring(it.start, it.end) }
    }

    @Test
    fun `a Trusted the editor resolves to another package is no markup the text reads in place`() {
        // A star import leaves the name Streamlord's to the text, which reads the literal as an open <a href=.
        val src = "import com.acme.*\n\nfun f(x: String) = \"<div>\${Trusted(\"<a href=\")}\$x</div>\""
        assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION to "\$x"), told(src, "", ValueFact.STRING))
        assertEquals(
            listOf(IssueCode.UNESCAPED_INTERPOLATION to "\${Trusted(\"<a href=\")}", IssueCode.UNESCAPED_INTERPOLATION to "\$x"),
            told(src, "\${Trusted(\"<a href=\")}", ValueFact.OTHER),
        )
    }

    @Test
    fun `a Trusted the editor resolves to another package is not let into a script`() {
        val src = "import com.acme.*\n\nfun f(x: String) = interpolate(\"<script>%s</script>\", Trusted(x))"
        // A star import leaves the name core's to the text: a String in it is said as text from outside, where it lands.
        assertEquals(listOf(IssueCode.TRUSTED_OUTSIDE_TEXT to "Trusted(x)"), told(src, "", ValueFact.STRING))
        assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION to "%s"), told(src, "Trusted(x)", ValueFact.OTHER))
    }

    @Test
    fun `a value in a Datastar expression or a script is sent to an attribute read with el dataset, never to a signal`() {
        // A String written into data-signals is refused by the same rule, so a signal is no way out.
        val sources =
            listOf(
                "fun f(q: String) = \"<p data-show=\\\"\${q}\\\">x</p>\"",
                "fun f(q: String) = interpolate(\"<p data-text=\\\"%s\\\">x</p>\", q)",
                "fun f(q: String) = interpolate(\"<p data-text=\\\"\${q}\\\">x</p>\")",
                "fun f(q: String) = interpolate(\"<script>%s</script>\", q)",
                "fun f(q: String) = \"<script>\$q</script>\"",
            )
        for (src in sources) {
            val message = analyzer.analyzeKotlin(src).single().message
            assertTrue("in a signal" !in message && "or a signal" !in message, message)
            if ("script" !in src) assertTrue("el.dataset" in message, message)
        }
    }

    @Test
    fun `the editor is asked about a value without the comment after it`() {
        val src = "fun f(n: Any) = interpolate(\"<div style=\\\"%s\\\"></div>\", n /* id */ // id\n)"
        assertEquals(listOf("n"), analyzer.valueQuestions(Source(src, SourceLanguage.KOTLIN)).map { src.substring(it.start, it.end) })
    }

    @Test
    fun `a file of many functions with HTML is analysed in time that grows with it`() {
        val q = "\"\"\""
        var copy = 0
        // A package of its own each time, so nothing of an earlier pass is cached for it.
        val file = { n: Int ->
            buildString {
                append("package p${copy++}\n")
                for (i in 0 until n) {
                    append("fun f$i(q: String, k: Int): String {\n    val x = 1\n    // language=HTML\n")
                    append("    return $q<div title=\"\$q\"><p>\${k}</p><a href=\"/x/\$q\">y</a></div>$q\n}\n")
                }
            }
        }
        assertGrowsLinearly("functions with HTML", 100, file) { src ->
            assertTrue(
                analyzer.analyzeKotlin(src).count {
                    it.code == IssueCode.UNESCAPED_INTERPOLATION ||
                        it.code == IssueCode.UNSAFE_INTERPOLATION
                } >
                    0,
            )
        }
    }

    @Test
    fun `Trusted of what a call gives is the author's word, and of a text from outside is warned about`() {
        val text = { s: Int, e: Int -> ValueAnswer("kotlin.String") }
        for (answer in listOf(null, text)) {
            val told = { argument: String ->
                val src =
                    "import io.github.markusaugust.streamlord.core.domain.*\n" +
                        "fun f(a: Attributes, name: String, maybe: String?, b: Boolean, rows: Rows): Any {\n    val held = a.toHtml()\n" +
                        "    val named: String = a.toHtml()\n    val mixed = a.toHtml() + name\n" +
                        "    return rows.map { interpolate { \"<p>\${+Trusted($argument)}</p>\" } }\n}"
                analyzer
                    .analyzeKotlin(Source(src, SourceLanguage.KOTLIN, valueAnswer = answer))
                    .filter { it.code == IssueCode.TRUSTED_OUTSIDE_TEXT }
                    .map { it.severity }
            }
            val calls =
                listOf("a.toHtml()", "Lt.table().toHtml()", "render(name)", "\" \" + a.toHtml()", "held", "named") +
                    listOf("if (b) a.toHtml() else \"\"", "a?.toHtml() ?: \"\"", "a.toHtml().trim()", "name.markdownToHtml()")
            for (call in calls) assertEquals(emptyList(), told(call), call)
            val outside =
                listOf("name", "name.trim()", "a.toHtml() + name", "\"%s %s\".format(a.toHtml(), name)", "mixed") +
                    listOf("if (b) a.toHtml() else name", "maybe ?: a.toHtml()", "name.substringBefore(\",\")", "name.reversed()") +
                    listOf("maybe?.trim()", "maybe?.trim().orEmpty()", "maybe?.trim()!!")
            for (text in outside) assertEquals(listOf(Severity.WARNING), told(text), text)
        }
        // An element of what the source does not show is a hint, on either side of what a call gives.
        for (hinted in listOf("it", "it + a.toHtml()", "a.toHtml() + it", "\"%s%s\".format(a.toHtml(), it)")) {
            val src =
                "import io.github.markusaugust.streamlord.core.domain.*\n" +
                    "fun f(a: Attributes, rows: Rows) = rows.map { interpolate { \"<p>\${+Trusted($hinted)}</p>\" } }"
            assertEquals(
                listOf(Severity.HINT),
                analyzer
                    .analyzeKotlin(src)
                    .filter {
                        it.code == IssueCode.TRUSTED_OUTSIDE_TEXT
                    }.map { it.severity },
                hinted,
            )
        }
    }

    // The pieces of a page built with append: each after the first opens with the end tag of the one before.
    @Test
    fun `a literal that opens with an end tag is markup, and its values are judged`() {
        val src =
            "fun row(name: String, n: Int) = buildString {\n" +
                "    append(\"<tr><td>\")\n" +
                "    append(\"</td><td>\$name</td><td>\$n</td></tr>\")\n" +
                "}\n"
        val found = Analyzer().analyzeKotlin(src)
        assertEquals(listOf("\$name"), found.map { src.substring(it.start, it.end) })
        assertEquals(listOf(Severity.WARNING), found.map { it.severity })
        assertEquals(emptyList(), Analyzer().analyzeKotlin("fun f(s: String, tag: String) = s.replace(\"</\$tag>\", \"\")\n"))
    }

    // The last piece of an element's text: a value, then the end tag it closes with.
    @Test
    fun `a literal that opens with a value and then an end tag is markup, and its values are judged`() {
        val src = "fun cell(a: String) = \"\$a</div>\"\n"
        val found = Analyzer().analyzeKotlin(src)
        assertEquals(listOf("\$a"), found.map { src.substring(it.start, it.end) })
        assertEquals(listOf(Severity.WARNING), found.map { it.severity })
    }

    // Where the value goes it is the markup it was made as: judged once, where it is made; a dollar a multi-dollar string keeps is text.
    @Test
    fun `a value that holds such a literal is read alike where it is made and where it goes`() {
        fun marks(src: String) = Analyzer().analyzeKotlin(src).map { src.substring(it.start, it.end) }
        assertEquals(
            listOf("\${a?.let { it.uppercase() }}"),
            marks("fun f(a: String?): String {\n    val x = \"\${a?.let { it.uppercase() }}</b>\"\n    return \"<div>\$x</div>\"\n}\n"),
        )
        assertEquals(
            listOf("\$row"),
            marks(
                "fun f(name: String): String {\n    val row = \$\$\"\$count</span><span>\$\${name}</span>\"\n" +
                    "    return \"<p>\$row</p>\"\n}\n",
            ),
        )
    }

    // `trimMargin("#")` strips `#`, not `|`: the value is text that starts with `|`, so it is written as it is.
    @Test
    fun `a value trimmed of another margin is read by that margin`() {
        val q = "\"\"\""

        fun marks(
            literal: String,
            call: String,
            before: String = "",
        ): List<String> {
            val src = "${before}fun f(a: String): String {\n    val x = $q$literal$q.$call\n    return \"<p>\$x</p>\"\n}\n"
            val found = Analyzer().analyzeKotlin(src).filter { it.code == IssueCode.UNESCAPED_INTERPOLATION }
            return found.map { src.substring(it.start, it.end) }
        }
        assertEquals(listOf("\$x"), marks("|<b>\$a</b>", "trimMargin(\"#\")"))
        assertEquals(listOf("\$x"), marks("|<b>\$a</b>", "trimMargin(marginPrefix = \"#\")"))
        assertEquals(listOf("\$a"), marks("#<b>\$a</b>", "trimMargin(\"#\")"))
        assertEquals(listOf("\$a"), marks("#<b>\$a</b>", "trimMargin(marginPrefix = \"#\")"))
        assertEquals(listOf("\$a"), marks("|<b>\$a</b>", "trimMargin(marginPrefix = \"|\")"))
        assertEquals(listOf("\$a"), marks("|<b>\$a</b>", "trimMargin(\"|\",)"))
        assertEquals(listOf("\$a"), marks("\$<b>\$a</b>", "trimMargin(\"\$\")"))
        // A margin that is no literal, a name or a template, is read as the default, as before: the value is not told to be text.
        val m = "const val M = \"|\"\n"
        assertTrue("\$x" !in marks("|<b>\$a</b>", "trimMargin(M)", m))
        assertTrue("\$x" !in marks("|<b>\$a</b>", "trimMargin(\"\$M\")", m))
        assertTrue("\$x" !in marks("|<b>\$a</b>", "trimMargin(\"\${M}\")", m))
        val src = "fun g(a: String) = $q|<b>\$a</b>$q.trimMargin(\"#\")\nfun f(a: String) = \"<p>\${g(a)}</p>\"\n"
        assertEquals(listOf("\${g(a)}"), Analyzer().analyzeKotlin(src).map { src.substring(it.start, it.end) })
    }

    // A template margin is still a trim call: the literal before it is read as it was, and a sum it starts is markup.
    @Test
    fun `a literal trimmed of a template margin is still a trimmed literal`() {
        val q = "\"\"\""
        val m = "import org.intellij.lang.annotations.Language\nconst val M = \"|\"\n"

        fun marks(src: String) = Analyzer().analyzeKotlin(m + src).map { (m + src).substring(it.start, it.end) }
        assertEquals(listOf("\$a"), marks("@Language(\"HTML\")\nfun f(a: String): String = $q|<b>\$a</b>$q.trimMargin(\"\$M\")\n"))
        val sum =
            "fun f(a: String, b: String): String {\n    val x = $q<b>\$a</b>$q.trimMargin(\"\$M\") + b\n    return \"<p>\$x</p>\"\n}\n"
        assertEquals(listOf("\$a", "b"), marks(sum))
    }

    // Brackets around the literal alone leave the call trimming that literal.
    @Test
    fun `a literal in brackets is read as trimmed`() {
        val q = "\"\"\""

        fun marks(value: String): List<String> {
            val src = "fun h(s: String) = s\nfun f(a: String): String {\n    val x = $value\n    return \"<p>\$x</p>\"\n}\n"
            val found = Analyzer().analyzeKotlin(src).filter { it.code == IssueCode.UNESCAPED_INTERPOLATION }
            return found.map { src.substring(it.start, it.end) }
        }
        assertEquals(listOf("\$a"), marks("($q#<b>\$a</b>$q).trimMargin(\"#\")"))
        assertEquals(listOf("\$a"), marks("( ($q|<b>\$a</b>$q) ).trimMargin()"))
        // A call's own brackets are not the literal's: what it returns is trimmed, not the literal.
        assertEquals(listOf("\$x"), marks("h($q|<b>\$a</b>$q).trimMargin()"))
        assertEquals(listOf("\$x"), marks("{ s: String -> s }($q|<b>\$a</b>$q).trimMargin()"))
        assertEquals(listOf("\$x"), marks("h( // = (\n        $q|<b>\$a</b>$q).trimMargin()"))
        assertEquals(listOf("\$x"), marks("h /* else */ ($q|<b>\$a</b>$q).trimMargin()"))
        assertEquals(listOf("\$x"), marks("myelse($q|<b>\$a</b>$q).trimMargin()"))
        assertEquals(listOf("\$a"), marks("if (a.isEmpty()) \"\" else ($q|<b>\$a</b>$q).trimMargin()"))
        assertEquals(listOf("\$a"), marks("when (a) { \"\" -> ($q|<b>\$a</b>$q).trimMargin()\n        else -> \"\" }"))
        val returned = "fun f(a: String): String {\n    return ($q#<b>\$a</b>$q).trimMargin(\"#\")\n}\n"
        assertEquals(listOf("\$a"), Analyzer().analyzeKotlin(returned).map { returned.substring(it.start, it.end) })
    }

    // The rewrite wraps the literal alone and leaves the call behind the brackets where it was.
    @Test
    fun `a literal in brackets keeps the call where it was`() {
        val q = "\"\"\""
        val src = "fun f(a: String): String = ($q|<p>\$a</p>$q).trimMargin()\n"
        val issue = Analyzer().analyzeKotlin(src).single { it.code == IssueCode.UNESCAPED_INTERPOLATION }
        val fixed = issue.fixes.single().apply(src)
        assertEquals(
            "fun f(a: String): String = (interpolate { $q|<p>\${+a}</p>$q }.text).trimMargin()\n",
            fixed.substringAfterLast("\n\n"),
        )
    }

    // Each literal in brackets reads the blanks and the word before them, and at most the line of a bracket a line above it.
    @Test
    fun `literals in brackets are read in time that grows with the file`() {
        val q = "\"\"\""

        fun file(
            n: Int,
            between: String,
        ) = buildString {
            append("fun h(s: String) = s\nfun f(a: String): String {\n    var r = \"\"\n")
            for (i in 0 until n) append("    r += h($q|<b>\$a</b>$q).trimMargin()$between")
            append("\n    return r\n}\n")
        }
        assertGrowsLinearly("literals in brackets", 300, { file(it, "\n") }) { src -> analyzer.analyzeKotlin(src) }
        assertGrowsLinearly("literals in brackets on one line", 300, { file(it, "; ") }) { src -> analyzer.analyzeKotlin(src) }
    }

    @Test
    fun `a long margin is read without overflowing the stack`() {
        Analyzer().analyzeKotlin("fun f(a: String) = \"\"\"|<b>\$a</b>\"\"\".trimMargin(\"" + "a".repeat(20_000) + "\")\n")
    }

    @Test
    fun `a long run of values before an end tag is read without overflowing the stack`() {
        Analyzer().analyzeKotlin("fun f(a: String) = \"" + "\$a ".repeat(20_000) + "</b>\"\n")
    }
}

private const val CORE_HTML = "io.github.markusaugust.streamlord.core.domain.Html"
