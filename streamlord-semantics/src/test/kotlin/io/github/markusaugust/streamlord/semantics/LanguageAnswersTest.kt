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
 * A value whose declaration is marked `@Language("HTML")` is markup, whether that is written in Kotlin, in Java, or
 * compiled (#430). One without the mark, or marked as another language, is text.
 */
class LanguageAnswersTest {
    @Test
    fun `a mark on a declaration of Java's or a compiled one says the value is markup`() {
        val dir = createTempDirectory("marks").toFile()
        // A package by a keyword of Kotlin's, as Java may name one.
        File(dir, "j/fun").mkdirs()
        File(dir, "j/fun/Shop.java").writeText(
            """
            package j.fun;
            import org.intellij.lang.annotations.Language;
            public class Shop {
                @Language("HTML") public String banner() { return ""; }
                @Language("HTML") public static String shared() { return ""; }
                @Language(value = "html", prefix = "<p>") public String getBody() { return ""; }
                @Language("HTML") public String field = "";
                @Language("JavaScript") public String script() { return ""; }
                public String text() { return ""; }
                public String getOwner() { return ""; }
                public String plain = "";
                @Language("HTML") public kotlin.jvm.functions.Function0<String> maker;
                @Language("HTML") public kotlin.jvm.functions.Function0<String> getGiver() { return maker; }
            }
            """.trimIndent(),
        )
        File(dir, "j/Own.java").writeText("package j;\npublic class Own extends j.fun.Shop {}\n")
        val marked =
            "s.banner() Shop.shared() s.body s.getBody() s.field o.banner() compiledBanner() c.body c.own c.late".split(" ")
        val text =
            listOf(
                "s.script() s.text() s.owner s.plain compiledScript() compiledText() c.text c.given c.escaped compiledOdd()",
                // The mark of what is called is not one of what the call gives.
                "c.giver() c.view() h.held() s.maker() s.giver()",
            ).flatMap { it.split(" ") }
        File(dir, "Page.kt").writeText(
            "import io.github.markusaugust.streamlord.semantics.*\nimport j.`fun`.Shop\n" +
                "fun f(s: Shop, o: j.Own, c: Compiled, h: Held<() -> String>) = " +
                "\"\"\"<div>${(marked + text).joinToString(" ") { "\${$it}" }}</div>\"\"\"\n",
        )
        val warned =
            inSession(dir, classPath("kotlin-stdlib", "annotations", "streamlord-semantics")) { _, files ->
                val file = files.single { it.name == "Page.kt" }
                val source = Source(file.text, SourceLanguage.KOTLIN)
                val answers =
                    Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
                Analyzer()
                    .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                    .sortedBy { it.start }
                    .map { file.text.substring(it.start, it.end) }
            }
        assertEquals(text.map { "\${$it}" }, warned)
    }
}
