package io.github.markusaugust.streamlord.semantics

import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** Attributes another file's function gives are the author's own; what Kotlin's own functions make of a text is as it was. */
class OwnAttributesTest {
    @Test
    fun `whose function gives a tag's attributes decides what is said of them`() {
        val dir = createTempDirectory("own").toFile()
        File(dir, "Library.kt").writeText(
            "package library\nclass Attributes {\n  fun toHtml() = \"\"\n  fun first() = \"\"\n}\n" +
                "object Lib { fun button(s: String = \"\") = Attributes() }\n" +
                "class Order(val name: String)\nfun attributes() = \"\"\nfun String.asAttributes() = \"\"\n",
        )
        val own =
            listOf(
                "a.toHtml()",
                "a.first()",
                "Lib.button().toHtml()",
                "Lib.button(q).toHtml()",
                "attributes()",
                "q.asAttributes()",
                "a?.toHtml()",
                "if (late) a.toHtml() else attributes()",
            )
        val told =
            listOf(
                "here(q)",
                "o.name",
                "o.name.trim()",
                "o.name.replace(\"a\", \"b\")",
                "o.name.ifBlank { q }",
                "o.name.lines().first()",
                "q.let { it }",
                "q.plus(o.name)",
                "names.first()",
                "names.joinToString(\" \")",
                "names.joinToString(\" \") { it + a.toHtml() }",
                "q.uppercase(java.util.Locale.ROOT)",
                "java.lang.String.valueOf(q)",
                "System.getProperty(q)",
                "if (late) a.toHtml() else q",
            )
        File(dir, "Page.kt").writeText(
            "import library.*\nfun here(x: String) = \"title='\" + x + \"'\"\n" +
                "fun f(a: Attributes, o: Order, q: String, names: List<String>, late: Boolean) = \"\"\"" +
                (own + told).joinToString("") { "<p \${$it}>x</p>" } + "\"\"\"\n",
        )
        val warned =
            inSession(dir, classPath("kotlin-stdlib")) { _, files ->
                val file = files.single { it.name == "Page.kt" }
                val source = Source(file.text, SourceLanguage.KOTLIN)
                val answers = Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
                Analyzer()
                    .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                    .sortedBy { it.start }
                    .map { file.text.substring(it.start, it.end) }
            }
        assertEquals(told.map { "\${$it}" }, warned)
    }
}
