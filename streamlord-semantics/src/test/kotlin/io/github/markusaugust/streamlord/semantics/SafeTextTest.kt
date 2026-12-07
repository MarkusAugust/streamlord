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

/**
 * A value whose text Kotlin says can only be the author's words, digits and the punctuation of a number or a date gets no message:
 * a text of words and numbers, a Kotlin enum that writes its entry's name, and a date or a time of java.time.
 */
class SafeTextTest {
    private val declarations =
        """
        package m
        import java.time.LocalDate
        import java.time.Instant
        enum class Priority { LOW, HIGH }
        enum class Loud { A; override fun toString() = readln() }
        enum class Entry { B { override fun toString() = readln() } }
        class Row(val id: Long, val name: String, val done: Boolean, val share: Double)
        interface Shown { override fun toString(): String }
        class Said(val text: String) : Shown { override fun toString() = text }
        enum class Handed(shown: Shown) : Shown by shown { A(Said(readln())) }
        class Ticket(val priority: Priority, val opened: LocalDate, val at: Instant, val maybe: Priority?)
        """.trimIndent()

    /** Each page in a file of its own, by what it stands in, and the issues of that file. */
    private val pages: Map<String, List<String>> =
        mapOf(
            "\"\"\"<p>\${t.priority}</p>\"\"\"" to emptyList(),
            "\"\"\"<p>\${t.opened} \${t.at}</p>\"\"\"" to emptyList(),
            "\"\"\"<p>\${t.maybe}</p>\"\"\"" to emptyList(),
            "\"\"\"<p>\${loud}</p>\"\"\"" to listOf("unescaped-interpolation \${loud}"),
            "\"\"\"<p>\${entry}</p>\"\"\"" to listOf("unescaped-interpolation \${entry}"),
            "run { val id = \"row-\${row.id}-\${row.done}-\${row.share}\"; \"\"\"<div id=\"\$id\"></div>\"\"\" }" to emptyList(),
            "run { val id = \"row-\${row.id}\"; interpolate { \"<p>\${+Trusted(\"<i id=\\\"\$id\\\"></i>\")}</p>\" } }" to emptyList(),
            "run { val id = \"row-\${row.name}\"; \"\"\"<div id=\"\$id\"></div>\"\"\" }" to listOf("unescaped-interpolation \$id"),
            "run { val id = \"<b>\${row.id}\"; \"\"\"<div title=\"\$id\"></div>\"\"\" }" to listOf("unescaped-interpolation \$id"),
            "run { val id = \"\\u003cb>\${row.id}\"; \"\"\"<div title=\"\$id\"></div>\"\"\" }" to listOf("unescaped-interpolation \$id"),
            "run { val id = \"row-\${t.priority}\"; \"\"\"<div id=\"\$id\"></div>\"\"\" }" to emptyList(),
            "\"\"\"<ul>\${listOf(\"row-\${row.id}\", \"b\").joinToString(\"\") { \"<li>\$it</li>\" }}</ul>\"\"\"" to emptyList(),
            "\"\"\"<p>\${Loud.A}</p>\"\"\"" to listOf("unescaped-interpolation \${Loud.A}"),
            "\"\"\"<p>\${Handed.A}</p>\"\"\"" to listOf("unescaped-interpolation \${Handed.A}"),
            "\"\"\"<p>\${io.github.markusaugust.streamlord.semantics.CompiledPriority.LOW}</p>\"\"\"" to emptyList(),
            "\"\"\"<p>\${io.github.markusaugust.streamlord.semantics.CompiledLoud.B}</p>\"\"\"" to
                listOf("unescaped-interpolation \${io.github.markusaugust.streamlord.semantics.CompiledLoud.B}"),
            "\"\"\"<p style=\"width: \${t.opened}\"></p>\"\"\"" to listOf("unsafe-interpolation \${t.opened}"),
        )

    @Test
    fun `a text that can only be words, numbers or a date gets no message`() {
        val dir = createTempDirectory("safe").toFile()
        File(dir, "Safe.kt").writeText(declarations)
        pages.keys.forEachIndexed { k, page ->
            File(dir, "Page$k.kt").writeText(
                "package p$k\nimport io.github.markusaugust.streamlord.core.domain.Trusted\n" +
                    "import io.github.markusaugust.streamlord.core.domain.interpolate\nimport m.*\n" +
                    "fun f(t: Ticket, row: Row, loud: Loud, entry: Entry) = $page\n",
            )
        }
        val found =
            inSession(dir, classPath("kotlin-stdlib", "org.jetbrains/annotations", "streamlord-core", "streamlord-semantics")) { _, files ->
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
