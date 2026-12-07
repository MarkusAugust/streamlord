package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which literals a mark makes HTML, where the host resolves the code and says it ([Source.markedHtml]). */
class MarkedHtmlTest {
    private val src =
        "import org.intellij.lang.annotations.Language\n" +
            "fun f(q: String) {\n    page = \"one <b>\$q</b>\"\n    log(\"two <b>\$q</b>\")\n    // language=HTML\n    val x = \"three <b>\$q</b>\"\n}\n"

    private fun judged(marked: (Int) -> Boolean?) =
        Analyzer()
            .analyzeKotlin(Source(src, SourceLanguage.KOTLIN, markedHtml = marked))
            .filter { it.code == IssueCode.UNESCAPED_INTERPOLATION }
            .map { src.substring(0, it.start).substringAfterLast('"').substringBefore(' ') }

    @Test
    fun `the text decides where the host says nothing`() = assertEquals(listOf("three"), judged { null })

    @Test
    fun `the host decides where it answers, for and against`() {
        assertEquals(listOf("one", "three"), judged { at -> true.takeIf { at == src.indexOf("\"one") } })
        assertEquals(emptyList(), judged { false })
    }

    @Test
    fun `a literal that opens with a tag is HTML whatever the host says`() {
        val tag = "fun f(q: String) = \"<b>\$q</b>\"\n"
        assertEquals(1, Analyzer().analyzeKotlin(Source(tag, SourceLanguage.KOTLIN, markedHtml = { false })).size)
    }

    @Test
    fun `colours and signals are read by the same answer`() {
        val text = "fun f() { page = \"one <b data-text='\\\$count'></b>\" }\n"
        val at = text.indexOf("\"one")
        val source = Source(text, SourceLanguage.KOTLIN, markedHtml = { start -> true.takeIf { start == at } })
        assertEquals(listOf(at), Analyzer().datastarStrings(source).filterIsInstance<DatastarString.Html>().map { it.string.start })
        assertEquals(listOf("count"), Analyzer().signalReferences(source).map { it.name })
        assertEquals(emptyList(), Analyzer().signalReferences(source.copy(markedHtml = { null })).map { it.name })
    }
}
