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

/** The name of an enum is a word of its author's, whichever entry it is, and so is what is made of it; a `name` of anything else is not. */
class EnumNamesTest {
    @Test
    fun `the name of an enum value is the author's own`() {
        val dir = createTempDirectory("enums").toFile()
        File(dir, "Shop.kt").writeText(
            "package shop\nenum class Status { OPEN, PAID }\nclass Order(val status: Status, val name: String, val maybe: Status?)\n" +
                "class Named(val name: String)\n",
        )
        val own =
            listOf("o.status.name", "o.status.name.lowercase()", "s.name", "java.time.DayOfWeek.of(1).name", "o.maybe!!.name")
        val text = listOf("o.name", "o.name.lowercase()", "n.name", "o.status.toString() + o.name")
        File(dir, "Page.kt").writeText(
            "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\nimport shop.*\n" +
                "fun FlowContent.f(o: Order, s: Status, n: Named) = p {\n" +
                (own + text).joinToString("") { "    dataOnClick(\"go('x-\${$it}')\")\n" } + "}\n",
        )
        val warned =
            inSession(dir, classPath("kotlin-stdlib", "streamlord-core", "streamlord-kotlinx-html", "kotlinx-html")) { _, files ->
                val file = files.single { it.name == "Page.kt" }
                val source = Source(file.text, SourceLanguage.KOTLIN)
                val answers = Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
                Analyzer()
                    .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                    .sortedBy { it.start }
                    .map { file.text.substring(it.start, it.end) }
            }
        assertEquals(text.map { "\${$it}" }, warned)
    }
}
