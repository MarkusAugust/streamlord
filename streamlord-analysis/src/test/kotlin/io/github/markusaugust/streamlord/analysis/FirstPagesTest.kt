package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * What a first page is told, written as anybody would write it: with the attributes a component library gives as a `String`,
 * `<button ${Lt.button().toHtml()}>`, and with a class chosen from the author's own words. Each is judged as IntelliJ has it,
 * with the type of every value, and as VS Code has it, by the text alone.
 */
class FirstPagesTest {
    private val analyzer = Analyzer()

    /** Every value is a String but the numbers, `n` and what ends in `id` or `size`. */
    private fun typed(src: String): (Int, Int) -> ValueAnswer? =
        { start, end ->
            val value = src.substring(start, end).trim('$', '{', '}', '+')
            val type =
                when {
                    value.startsWith("Trusted(") -> {
                        "io.github.markusaugust.streamlord.core.domain.Trusted"
                    }

                    value == "n" -> {
                        "kotlin.Int"
                    }

                    value.startsWith("Own(") || (value == "held" && "val held = Own(" in src) -> {
                        "Own"
                    }

                    value.startsWith("mapOf(") || (value == "held" && "val held = mapOf(" in src) -> {
                        "kotlin.collections.Map<kotlin.String,kotlin.String>"
                    }

                    else -> {
                        "kotlin.String"
                    }
                }
            // As the editor finds it: a function of a library, of Kotlin's own, or of this file.
            val name = Regex("""(\w+)\([^()]*\)(?: \{.*\})?$""").find(value)?.groupValues?.get(1)
            val from =
                when (name) {
                    null, "own", "Own", "mapOf" -> null
                    in kotlins -> "package kotlin.text\n"
                    else -> "package com.acme\n"
                }
            val here = if (name == "own") "fun own" else "val $value ="
            ValueAnswer(type, declaration = from, declaredAt = src.indexOf(here).takeIf { it >= 0 }?.let { it + 4 })
        }

    private val kotlins =
        setOf(
            "trim",
            "listOf",
            "requireNotNull",
            "elementAt",
            "firstOrNull",
            "encode",
            "replace",
            "joinToString",
            "first",
            "let",
            "format",
            "plus",
            "ifBlank",
            "lines",
        )

    private fun source(
        body: String,
        types: Boolean,
    ): Source {
        val src =
            "import io.github.markusaugust.streamlord.core.domain.*\n" +
                "class Own(val x: String) { override fun toString() = \"title='\" + x + \"'\" }\n" +
                "fun f(a: Attributes, q: String, names: List<String>, attrs: String, late: Boolean, n: Int): Any {\n$body\n}\n"
        return Source(src, SourceLanguage.KOTLIN, valueAnswer = if (types) typed(src) else null)
    }

    private fun told(
        body: String,
        types: Boolean = true,
    ): List<String> {
        val source = source(body, types)
        return analyzer.analyzeKotlin(source).sortedBy { it.start }.map { "${it.code.id} ${source.text.substring(it.start, it.end)}" }
    }

    @Test
    fun `a value after the attributes Trusted gives is judged where it stands`() {
        for (types in listOf(true, false)) {
            assertEquals(
                emptyList(),
                told(
                    "    return interpolate { \"\"\"<p \${+Trusted(a.toHtml())} title=\"\${+q}\">\${+q}</p><i \${+Trusted(a.b())}>\${+q}</i>\"\"\" }",
                    types,
                ),
            )
            assertEquals(emptyList(), told("    return interpolate(\"<p %s>%s</p>\", Trusted(a.toHtml()), q)", types))
            // A tag's name and an attribute's name decide what the value after them is.
            for (place in listOf(
                "<\${+Trusted(a.tag())}>\${+q}</p>",
                "<p \${+Trusted(a.name())}=\"\${+q}\">x</p>",
                "<p x=\${+Trusted(a.v())}>\${+q}</p>",
            )) {
                val found = told("    return interpolate { \"\"\"$place\"\"\" }", types)
                assertEquals(listOf("unsafe-interpolation \${+q}"), found, place)
            }
        }
    }

    @Test
    fun `the attributes a call gives are the author's own in a string too, and the value beside them has a fix`() {
        val page = "    return \"\"\"<button \${a.toHtml()} id=\"b-\${n}\">\${q}</button>\"\"\""
        for (types in listOf(true, false)) {
            assertEquals(listOf("unescaped-interpolation \${q}"), told(page, types))
            val source = source(page, types)
            val fix =
                analyzer
                    .analyzeKotlin(source)
                    .single()
                    .fixes
                    .first()
            val fixed = fix.apply(source.text)
            assertContains(fixed, "interpolate { \"\"\"<button \${a.toHtml()} id=\"b-")
            assertContains(fixed, "\">\${+q}</button>\"\"\" }.text")
            val after = Source(fixed, SourceLanguage.KOTLIN, valueAnswer = if (types) typed(fixed) else null)
            assertEquals(emptyList(), analyzer.analyzeKotlin(after).map { it.message })
        }
        assertEquals(emptyList(), told("    val held = a.toHtml()\n    return \"\"\"<button \$held>x</button>\"\"\""))
        // What the file shows the making of, and what Kotlin's own functions make of a text, is told as before.
        for (value in listOf(
            "own(q)",
            "q.let { it }",
            "a.name.replace(\"a\", \"b\")",
            "a.name.trim()",
            "a.name.ifBlank { q }",
            "a.name.lines().first()",
            "names.joinToString(\" \")",
            "a.entries.joinToString(\" \") { it.b() }",
            "names.first()",
            "q.plus(a.name)",
            "\"title='%s'\".format(q)",
            "q + a.b()",
            "Own(q)",
            "mapOf(\"title\" to q)",
            "mapOf(\"title\" to \"x\")",
            "listOf(q)",
            "requireNotNull(q)",
            "names.elementAt(1)",
            "names.firstOrNull()",
            "java.net.URLEncoder.encode(q)",
        )) {
            for (types in listOf(true, false)) {
                val own = "    fun own(x: String) = \"title='\$x'\"\n"
                assertEquals(1, told("$own    return \"\"\"<button \${$value}>x</button>\"\"\"", types).size, "$value $types")
                assertEquals(
                    1,
                    told("$own    val held = $value\n    return \"\"\"<button \$held>x</button>\"\"\"", types).size,
                    "held $value $types",
                )
            }
        }
        // In the placeholder form Kotlin writes the attributes into the format, where a %s of theirs is a placeholder.
        assertEquals(listOf("interpolate-template \${a.toHtml()}"), told("    return interpolate(\"<p \${a.toHtml()}>%s</p>\", q)"))
        // What may come from outside, and what is no list of attributes, is told as before.
        for (place in listOf(
            "<button \$attrs>x</button>",
            "<button \${attrs.trim()}>x</button>",
            "<\${a.tag()}>x</p>",
            "<p x=\${a.v()}>x</p>",
            "<p \${a.k()}=\"1\">x</p>",
            "<p \${a.k()} = \"1\">x</p>",
            "<p \${a.k()}\n=\"1\">x</p>",
            "<p\u00A0\${a.b()}>x</p>",
            "<p \${a.b()}\u2003>x</p>",
        )) {
            assertEquals(1, told("    return \"\"\"$place\"\"\"").size, place)
        }
    }

    @Test
    fun `attributes that may be null are left as they are, and the fix says nothing of them`() {
        fun page(call: String) =
            analyzer.analyzeKotlin(source("    return \"\"\"<button \${$call}>\${q}</button>\"\"\"", types = false)).single()
        val (maybe, never) = page("a?.toHtml()") to page("a.toHtml()")
        assertEquals(never.message, maybe.message)
        assertEquals(never.fixes.map { it.preferred }, maybe.fixes.map { it.preferred })
    }

    @Test
    fun `a val set to a sum of a text from outside is no word of the author's in Trusted either`() {
        for (types in listOf(true, false)) {
            for (value in listOf("q + a.b()", "\"title='%s'\".format(q)")) {
                val body = "    val held = $value\n    return interpolate { \"<b>\${+Trusted(held)}</b>\" }"
                assertEquals(listOf("trusted-outside-text Trusted(held)"), told(body, types), "$value $types")
            }
            assertEquals(emptyList(), told("    val held = a.b()\n    return interpolate { \"<b>\${+Trusted(held)}</b>\" }", types))
        }
    }

    @Test
    fun `a val that is one of the author's own words is as safe as they are`() {
        val page = "    return \"\"\"<tr class=\"\$css\">x</tr>\"\"\""
        for (types in listOf(true, false)) {
            for (set in listOf("if (late) \"row late\" else \"row\"", "when { late -> \"row late\"\n else -> \"row\" }", "\"row\"")) {
                assertEquals(emptyList(), told("    val css = $set\n$page", types), set)
            }
            for (set in listOf("val css = if (late) \"row late\" else q", "var css = if (late) \"row late\" else \"row\"", "val css = q")) {
                assertEquals(listOf("unescaped-interpolation \$css"), told("    $set\n$page", types), set)
            }
        }
        assertEquals(listOf("unescaped-interpolation \$css"), told("    val css = \"5\\\" tall\"\n$page"))
        // In the placeholder form a %s of theirs is a placeholder.
        assertEquals(
            1,
            told("    val css = if (late) \"100%s\" else \"b\"\n    return interpolate(\"<p title=\\\"\$css\\\">%s</p>\", q)").size,
        )
        // Markup is no word: the fix must not escape it.
        val source = source("    val css = \"<b>x</b>\"\n    return \"<p>\$css \$q</p>\"", types = false)
        assertEquals(emptyList(), analyzer.analyzeKotlin(source).flatMap { it.fixes }.map { it.title })
    }

    @Test
    fun `a map among a tag's attributes is let in, and a String there is still refused`() {
        val sets =
            listOf(
                "<button \${+a} id=\"b\">\${+q}</button>",
                "<input \${+a.b()}>",
                "<input \${+a.b()}/>",
                "<p\n \${+a.b()}\n \${+held}\n>x</p>",
            )
        val map = { start: Int, end: Int -> ValueAnswer("com.acme.Attributes", map = true) }
        for (place in sets) {
            val body = "    val held = a.b()\n    return interpolate { \"\"\"$place\"\"\" }"
            val source = source(body, types = false)
            assertEquals(emptyList(), analyzer.analyzeKotlin(source.copy(valueAnswer = map)).map { it.message }, place)
            // The text does not show what a call of another file gives.
            if ("+a}" !in place) assertEquals(emptyList(), told(body, types = false), place)
        }
        assertEquals(
            emptyList(),
            told("    val m: Map<String, String> = load()\n    return interpolate { \"<p \${+m}>x</p>\" }", types = false),
        )
        for (type in listOf("List<String>", "Any")) {
            assertEquals(1, told("    val m: $type = load()\n    return interpolate { \"<p \${+m}>x</p>\" }", types = false).size, type)
        }
        assertEquals(emptyList(), told("    return interpolate { \"<p \${+mapOf(\"id\" to q)}>x</p>\" }", types = false))
        assertEquals(emptyList(), told("    return interpolate(\"<p %s>x</p>\", a.b())", types = false))
        // A type the editor knows to be none, one that may be null among them.
        for (type in listOf("com.acme.Row", "kotlin.collections.Map<kotlin.String,kotlin.String>?")) {
            val source = source("    return interpolate { \"<p \${+a.b()}>x</p>\" }", types = false)
            assertEquals(1, analyzer.analyzeKotlin(source.copy(valueAnswer = { _, _ -> ValueAnswer(type) })).size, type)
        }
        val refused = source("    return interpolate { \"<p \${+a.toHtml()}>x</p>\" }", types = true)
        val issue = analyzer.analyzeKotlin(refused).single()
        assertEquals(Severity.ERROR, issue.severity)
        assertContains(issue.message, "mark a Map of them with +")
        // In a string Kotlin writes the map itself: a library's class may write attributes, and Kotlin's own map writes {id=x}.
        for ((type, count) in listOf("com.acme.Attributes" to 0, "kotlin.collections.Map<kotlin.String,kotlin.String>" to 1)) {
            val source = source("    return \"<p \${a.b()}>x</p>\"", types = false)
            assertEquals(count, analyzer.analyzeKotlin(source.copy(valueAnswer = { _, _ -> ValueAnswer(type, map = true) })).size, type)
        }
        // By the text alone a class of another file may be a map, and so may what is made of one.
        for (value in listOf(
            "a",
            "(a + mapOf(\"id\" to q))",
            "buildMap { put(\"id\", q) }",
            "mutableMapOf<String, Any?>()",
            "a.b().orEmpty()",
        )) {
            assertEquals(emptyList(), told("    return interpolate { \"\"\"<p \${+$value}>x</p>\"\"\" }", types = false), value)
        }
        // A type parameter bound to a map has no class of its own.
        val bound = source("    return interpolate { \"<p \${+(a as T)}>x</p>\" }", types = false)
        assertEquals(
            emptyList(),
            analyzer
                .analyzeKotlin(
                    bound.copy(valueAnswer = {
                        _,
                        _,
                        ->
                        ValueAnswer(null, map = true)
                    }),
                ).map { it.message },
        )
        // A mark in the map's value is lost, and interpolate throws.
        for (set in listOf("+mapOf(\"title\" to +q)", "+Trusted(q)".replace("Trusted(q)", "mapOf(\"id\" to \"a\", \"title\" to +q)"))) {
            val body = "    return interpolate { \"\"\"<p \${$set}>x</p>\"\"\" }"
            assertEquals(1, told(body, types = false).size, set)
            val source = source(body, types = false)
            assertEquals(1, analyzer.analyzeKotlin(source.copy(valueAnswer = map)).size, set)
        }
        // The mark is named as it is written, without the bracket of the map or the pair after it.
        for ((set, value) in listOf("mapOf(\"title\" to +q)" to "q", "mapOf(\"title\" to +a.b(q), \"id\" to n)" to "a.b(q)")) {
            val source = source("    return interpolate { \"\"\"<p \${+$set}>x</p>\"\"\" }", types = true)
            val issue = analyzer.analyzeKotlin(source.copy(valueAnswer = null)).single()
            assertEquals("+$value", source.text.substring(issue.start, issue.end))
            assertContains(issue.message, "the value of $value would be lost")
            assertEquals(if (value == "q") Severity.ERROR else Severity.WARNING, issue.severity)
        }
        // Half typed there is no value to name yet.
        val typing = source("    return interpolate { \"\"\"<p \${+mapOf(\"title\" to +)}>x</p>\"\"\" }", types = true)
        assertEquals(emptyList(), analyzer.analyzeKotlin(typing.copy(valueAnswer = null)).filter { "would be lost" in it.message })
        // In a comment interpolate refuses it, as it does anywhere that is no tag.
        val comment = source("    return interpolate { \"<!-- <p \${+a.b()}>x</p> -->\" }", types = false)
        assertEquals(1, analyzer.analyzeKotlin(comment.copy(valueAnswer = map)).size)
        // The fix of a string beside a map marks the map too, and one left unmarked in a block has a fix.
        val beside = source("    return \"<p \${a.b()}>\${q}</p>\"", types = false)
        val kotlins = { start: Int, end: Int ->
            val value = beside.text.substring(start, end)
            if ("a.b" in
                value
            ) {
                ValueAnswer("kotlin.collections.Map<kotlin.String,kotlin.String>", map = true)
            } else {
                ValueAnswer("kotlin.String")
            }
        }
        val fix =
            analyzer
                .analyzeKotlin(beside.copy(valueAnswer = kotlins))
                .last()
                .fixes
                .first()
        assertContains(fix.apply(beside.text), "interpolate { \"<p \${+a.b()}>\${+q}</p>\" }.text")
        val unmarked = source("    return interpolate { \"<p \${a.b()}>x</p>\" }", types = false)
        val told =
            analyzer
                .analyzeKotlin(
                    unmarked.copy(valueAnswer = {
                        _,
                        _,
                        ->
                        ValueAnswer("kotlin.collections.Map<kotlin.String,kotlin.String>", map = true)
                    }),
                ).single()
        assertContains(told.fixes.single().apply(unmarked.text), "<p \${+a.b()}>")
        // A map anywhere else in a tag is refused as any value is.
        for (place in listOf(
            "<\${+a.b()}>x</p>",
            "<p x=\${+a.b()}>x</p>",
            "<p \${+a.b()}=\"1\">x</p>",
            "<p \${+a.b()} = \"1\">x</p>",
            "<p x\${+a.b()}>x</p>",
        )) {
            val source = source("    return interpolate { \"\"\"$place\"\"\" }", types = false)
            assertEquals(1, analyzer.analyzeKotlin(source.copy(valueAnswer = map)).size, place)
            assertEquals(1, analyzer.analyzeKotlin(source).size, place)
        }
    }
}
