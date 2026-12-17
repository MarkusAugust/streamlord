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
 * A value whose text Kotlin says can only be the author's words and digits gets no message in a Datastar expression: a text of
 * words and numbers and a Kotlin enum that writes its entry's name. A date or a time of java.time is told of there.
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

    /** Each value in a file of its own, written into an action's URL, and the issues of that file. */
    private val pages: Map<String, List<String>> =
        mapOf(
            "\${t.priority}" to emptyList(),
            // A date is written as digits and dashes, but in an expression only a number, a boolean or a constant is let be.
            "\${t.opened}', '\${t.at}" to listOf("unsafe-interpolation \${t.opened}", "unsafe-interpolation \${t.at}"),
            "\${t.maybe}" to emptyList(),
            "\${loud}" to listOf("unsafe-interpolation \${loud}"),
            "\${entry}" to listOf("unsafe-interpolation \${entry}"),
            "\${Loud.A}" to listOf("unsafe-interpolation \${Loud.A}"),
            "\${Handed.A}" to listOf("unsafe-interpolation \${Handed.A}"),
            "\${io.github.markusaugust.streamlord.semantics.CompiledPriority.LOW}" to emptyList(),
            "\${io.github.markusaugust.streamlord.semantics.CompiledLoud.B}" to
                listOf("unsafe-interpolation \${io.github.markusaugust.streamlord.semantics.CompiledLoud.B}"),
        )

    /** Values set to a val first, read where the val is written. */
    private val vals: Map<String, List<String>> =
        mapOf(
            "\"row-\${row.id}-\${row.done}-\${row.share}\"" to emptyList(),
            "\"row-\${row.name}\"" to listOf("unsafe-interpolation \$id"),
            // Markup is words like any other inside an expression.
            "\"<b>\${row.id}\"" to emptyList(),
            "\"\\u003cb>\${row.id}\"" to emptyList(),
            "\"row-\${t.priority}\"" to emptyList(),
        )

    @Test
    fun `a text that can only be words, numbers or a date gets no message`() {
        val dir = createTempDirectory("safe").toFile()
        File(dir, "Safe.kt").writeText(declarations)
        val bodies =
            pages.mapKeys { (value, _) -> "p { dataOnClick(\"go('$value')\") }" } +
                vals.mapKeys { (value, _) -> "run { val id = $value; div { dataOnClick(\"go('\$id')\") } }" }
        bodies.keys.forEachIndexed { k, body ->
            File(dir, "Page$k.kt").writeText(
                "package p$k\nimport io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\nimport m.*\n" +
                    "fun FlowContent.f(t: Ticket, row: Row, loud: Loud, entry: Entry) = $body\n",
            )
        }
        val found =
            inSession(
                dir,
                classPath(
                    "kotlin-stdlib",
                    "org.jetbrains/annotations",
                    "streamlord-core",
                    "streamlord-semantics",
                    "streamlord-kotlinx-html",
                    "kotlinx-html",
                ),
            ) { _, files ->
                bodies.keys.withIndex().associate { (k, page) ->
                    val file = files.single { it.name == "Page$k.kt" }
                    val source = Source(file.text, SourceLanguage.KOTLIN, modules = Modules.known(core = true, htmlDsl = true))
                    val answers =
                        Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
                    page to
                        Analyzer()
                            .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                            .sortedBy { it.start }
                            .map { "${it.code.id} ${file.text.substring(it.start, it.end)}" }
                }
            }
        assertEquals(emptyList(), bodies.keys.filter { found[it] != bodies[it] }.map { "$it: ${found[it]}, not ${bodies[it]}" })
    }
}
