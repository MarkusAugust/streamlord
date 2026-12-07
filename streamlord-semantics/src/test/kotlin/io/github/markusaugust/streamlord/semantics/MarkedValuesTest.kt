package io.github.markusaugust.streamlord.semantics

import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.Modules
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** The mark of a value is what Kotlin resolves it to, whatever the text of the declaration shows (#435). */
class MarkedValuesTest {
    private val declarations =
        """
        package m
        import io.github.markusaugust.streamlord.core.domain.Html
        import io.github.markusaugust.streamlord.core.domain.Trusted
        import io.github.markusaugust.streamlord.core.domain.interpolate
        import org.intellij.lang.annotations.Language
        const val HTML_NAME = "HTML"
        @Language("HTML") const val FIXED = "<b>x</b>"
        @Language("HTML") const val NUMBER = 3
        @Language("HTML") val builder = StringBuilder(readln())
        @Language("HTML") val html: Html = interpolate("<b>%s</b>", readln())
        @Language("HTML") val noHtml: Html? = null
        @Language("HTML") val trusted: Trusted = Trusted("<b>x</b>")
        @Language("HTML") val parts: List<Html> = listOf(html)
        @Language("HTML") fun elsewhere(): String = readln()
        @Language(HTML_NAME) fun byConstant(): String = readln()
        @Language("HT" + "ML") fun byConcatenation(): String = readln()
        val typed: String @Language("HTML") get() = readln()
        @Language("HTML") fun maybe(): String? = readlnOrNull()
        @Language("HTML") fun String.wrapped(): String = this
        class Row(@Language("HTML") val cell: String, @param:Language("HTML") val given: String, val plain: String)
        val row = Row("", "", "")
        @get:Language("HTML") val got: String get() = readln()
        @delegate:Language("HTML") val late: String by lazy { readln() }
        interface Part { @Language("HTML") fun body(): String; fun bare(): String }
        abstract class Own : Part
        lateinit var own: Own
        class Cells {
            @Language("HTML") operator fun get(i: Int): String = readln()
            @Language("HTML") operator fun invoke(): String = readln()
        }
        @set:Language("HTML") var setterOnly: String = readln()
        @Language("HTML") val giver: () -> String = { readln() }
        @Language("JSON") fun json(): String = readln()
        @Language("HTML") fun one(a: Int): String = readln()
        data class Pair(@Language("HTML") val left: String, val right: String)
        val pair = Pair("", "")
        @receiver:Language("HTML") fun String.received(): String = this
        @Language("HTML") val price: java.math.BigDecimal = java.math.BigDecimal.ONE
        @Language("HTML") val count: Number = 3
        @Language("HTML") val maybeCount: Number? = 3
        """.trimIndent()

    private val marked =
        listOf("elsewhere()", "byConstant()", "byConcatenation()", "typed", "maybe()!!", "c[0]", "c()", "\"x\".wrapped()") +
            listOf("row.cell", "row.given", "got", "late", "own.body()", "(elsewhere())", "m.elsewhere()", "j.Shop().banner()") +
            // A call that is not whole yet, as while it is typed.
            listOf("one", "one()", "one(1, 2)", "one(\"x\")", "one(b = 1)", "pair.component1()", "builder")
    private val text =
        // A lambda that returns from elsewhere too gives more than its last value (#438).
        listOf("run { if (c[0] == \"\") return@run readln(); elsewhere() }") +
            listOf("setterOnly", "giver()", "json()", "row.plain", "own.bare()", "pair.component2()", "\"x\".received()", "o.other()")

    /** Each value in a file of its own, by what it stands in, and the issues of that file. */
    private val pages: Map<String, List<String>> =
        buildMap {
            for (v in marked + text) {
                val shown = v in marked
                put("\"\"\"<div>\${$v}</div>\"\"\"", if (shown) emptyList() else listOf("unescaped-interpolation \${$v}"))
                put("interpolate(\"<div>%s</div>\", $v)", if (shown) listOf("interpolate-template %s") else emptyList())
                put("interpolate { \"<div>\${+$v}</div>\" }", if (shown) listOf("interpolate-template \${+$v}") else emptyList())
            }
            // What Kotlin says the value is of: a cast, or a function that gives its receiver or its lambda's value (#438).
            for (v in listOf(
                "elsewhere() as String",
                "elsewhere() as? String",
                "elsewhere().also { }",
                "run { elsewhere() }",
            )) {
                put("\"\"\"<div>\${$v}</div>\"\"\"", emptyList())
                put("interpolate(\"<div>%s</div>\", $v)", listOf("interpolate-template %s"))
                put("interpolate { \"<div>\${+($v)}</div>\" }", listOf("interpolate-template \${+($v)}"))
            }
            // What a destructuring declaration names is what the component it calls gives (#438).
            put(
                "pair.let { _ -> val (left, right) = pair; \"\"\"<div>\${left}\${right}</div>\"\"\" }",
                listOf("unescaped-interpolation \${right}"),
            )
            // A constant is the author's own, and its tags are printed as text all the same.
            put("\"\"\"<div>\${FIXED}</div>\"\"\"", emptyList())
            put("interpolate(\"<div>%s</div>\", FIXED)", listOf("interpolate-template %s"))
            // What a `val` is set to is what gives its value.
            put("elsewhere().let { _ -> val v = elsewhere(); interpolate(\"<div>%s</div>\", v) }", listOf("interpolate-template %s"))
            put("json().let { _ -> val v = json(); interpolate(\"<div>%s</div>\", v) }", emptyList())
            put("interpolate(\"<div>%s</div>\", NUMBER)", emptyList())
            // A number is no markup, marked or not (#438).
            put("interpolate(\"<div>%s</div>\", price)", emptyList())
            put("interpolate(\"<div>%s</div>\", count)", emptyList())
            put("interpolate(\"<div>%s</div>\", maybeCount)", emptyList())
            // An Html a function of the same file gives is markup however it is made (#438).
            put(
                "0\nfun makeHtml() = interpolate(\"<b>%s</b>\", readln())\nfun g() = makeHtml().let { _ -> val uh = makeHtml(); interpolate(\"<div>%s</div>\", uh) }",
                emptyList(),
            )
            // An Html and a Trusted are written as the markup they are, marked or not.
            for (v in listOf("html", "noHtml", "noHtml!!", "noHtml ?: \"\"", "if (c[0] == \"\") html else \"\"", "trusted", "parts")) {
                put("interpolate(\"<div>%s</div>\", $v)", emptyList())
            }
            put("interpolate { \"<div>\${+html}</div>\" }", emptyList())
            put("html.let { _ -> val v = html; interpolate(\"<div>%s</div>\", v) }", emptyList())
            put("FIXED.let { _ -> val v = FIXED; \"\"\"<div>\${v}</div>\"\"\" }", emptyList())
            // A mark in the same file says no less, whatever the type of the value.
            val here =
                "0\n@Language(\"HTML\") val chars: CharSequence = readln()\n@Language(\"HTML\") fun <T> given(t: T): T = t\nfun g() = "
            for (v in listOf("chars", "given(readln())", "given(chars)")) {
                put("$here\"\"\"<div>\${$v}</div>\"\"\"", emptyList())
                put("${here}interpolate(\"<div>%s</div>\", $v)", listOf("interpolate-template %s"))
                put("${here}interpolate { \"<div>\${+$v}</div>\" }", listOf("interpolate-template \${+$v}"))
            }
            // Both messages read one mark: what the first tells to escape, the second does not call markup.
            val setter = "0\n@set:Language(\"HTML\") var own: String = readln()\nfun g() = "
            put("$setter\"\"\"<div>\${own}</div>\"\"\"", listOf("unescaped-interpolation \${own}"))
            put("${setter}interpolate(\"<div>%s</div>\", own)", emptyList())
            put("${setter}interpolate { \"<div>\${+own}</div>\" }", emptyList())
        }

    @Test
    fun `a value is markup where what it names is marked as HTML`() {
        val dir = createTempDirectory("marks").toFile()
        File(dir, "Marks.kt").writeText(declarations)
        File(dir, "Other.kt").writeText(
            "package o\nannotation class Language(val value: String)\n@Language(\"HTML\") fun other(): String = readln()\n",
        )
        File(dir, "j").mkdir()
        File(dir, "j/Shop.java").writeText(
            "package j;\npublic class Shop {\n    @org.intellij.lang.annotations.Language(\"HTML\") public String banner() { return \"\"; }\n}\n",
        )
        pages.keys.forEachIndexed { k, page ->
            File(dir, "Page$k.kt").writeText(
                "package p$k\nimport io.github.markusaugust.streamlord.core.domain.interpolate\nimport m.*\n" +
                    "import org.intellij.lang.annotations.Language\nfun f(c: Cells) = $page\n",
            )
        }
        val found =
            inSession(dir, classPath("kotlin-stdlib", "org.jetbrains/annotations", "streamlord-core")) { _, files ->
                pages.keys.withIndex().associate { (k, page) ->
                    val file = files.single { it.name == "Page$k.kt" }
                    val source = Source(file.text, SourceLanguage.KOTLIN, modules = Modules.known(core = true, htmlDsl = false))
                    val answers =
                        Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
                    page to
                        Analyzer()
                            .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                            .sortedBy { it.start }
                            .map { "${it.code.id} ${file.text.substring(it.start, it.end)}" }
                }
            }
        assertEquals(emptyList(), pages.keys.filter { found[it] != pages[it] }.map { "$it: ${found[it]}, not ${pages[it]}" })
    }
}
