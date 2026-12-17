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

/**
 * What a value of Java's is answered by, which the shared cases cannot hold: IntelliJ's test project has no JDK. An
 * entry of a Java enum is no constant, as Java's `toString` is the enum's own to write, where an entry of a Kotlin enum,
 * compiled or not, is. A Java getter read as a property is declared by the getter, in Java's package.
 */
class JavaAnswersTest {
    @Test
    fun `a value of Java's is answered by the Java declaration it names`() {
        val dir = createTempDirectory("java").toFile()
        File(dir, "j").mkdir()
        File(dir, "j/Base.java").writeText("package j;\npublic class Base { public String getTitle() { return \"\"; } }\n")
        File(dir, "Page.kt").writeText(
            "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\nimport java.lang.annotation.RetentionPolicy\n" +
                "fun FlowContent.f() = p { dataOnClick(\"go('\${AnnotationRetention.SOURCE}', '\${RetentionPolicy.SOURCE}')\") }\n" +
                // Outside a DSL block, whose receiver would give title a meaning of its own.
                "class Page : j.Base() { fun render(h: HTMLTag) = h.dataOnClick(\"go('\$title')\") }\n",
        )
        val answered =
            inSession(dir, classPath("kotlin-stdlib", "streamlord-core", "streamlord-kotlinx-html", "kotlinx-html")) { _, files ->
                val file = files.single { it.name == "Page.kt" }
                val asked = Analyzer().valueQuestions(Source(file.text, SourceLanguage.KOTLIN))
                val answers = analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) }
                asked.map {
                    val answer = answers[it.start to it.end]
                    "${file.text.substring(it.start, it.end)}=${answer?.constant} ${answer?.declaration?.trim()}"
                }
            }
        assertEquals(
            listOf(
                "\${AnnotationRetention.SOURCE}=true null",
                "\${RetentionPolicy.SOURCE}=false null",
                "\$title=false package j",
            ),
            answered,
        )
    }
}
