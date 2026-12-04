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

/** A value that is a Map by its type, a component library's class of attributes among them, is told to be one. */
class AttributeSetsTest {
    @Test
    fun `a Map is told of by its type, whatever the class is named`() {
        val dir = createTempDirectory("sets").toFile()
        File(dir, "Library.kt").writeText(
            "package library\nclass Attributes(m: Map<String, String>) : Map<String, String> by m\nclass Row\n" +
                "fun button() = Attributes(mapOf(\"class\" to \"b\"))\nfun maybe(): Attributes? = null\nfun row() = Row()\nfun text() = button().toString()\n",
        )
        val maps =
            listOf(
                "button()",
                "a",
                "mapOf(\"id\" to \"x\")",
                "a + mapOf(\"id\" to \"x\")",
                "java.util.HashMap<String, String>()",
                "System.getenv()",
            )
        val others = listOf("maybe()", "row()", "text()")
        File(dir, "Page.kt").writeText(
            "import library.*\nimport io.github.markusaugust.streamlord.core.domain.*\nfun f(a: Attributes) = interpolate { \"\"\"" +
                (maps + others).joinToString("") { "<p \${+(" + it + ")}>x</p>" } + "\"\"\" }\n",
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
        assertEquals(others.map { "\${+($it)}" }, warned)
    }
}
