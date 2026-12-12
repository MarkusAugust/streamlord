package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * HTML written in a Kotlin string is not checked, but the signals it reads are found, so a rename and an unknown signal reach
 * them: in a literal that opens with a tag, and by the text alone in one a mark of the language reaches, `@Language("HTML")` or
 * `// language=HTML`, or one handed to a parameter so marked. An annotation's arguments hold no markup.
 */
class MarkedLiteralSignalsTest {
    private fun read(src: String): List<String> = Analyzer().signalReferences(Source(src, SourceLanguage.KOTLIN)).map { it.name }

    @Test
    fun `a literal a mark of the language reaches is searched by the text alone`() {
        val src =
            "import org.intellij.lang.annotations.Language\n" +
                "// language=HTML\nval a = \"text <b data-text='\\\$first'></b>\"\n" +
                "@Language(\"HTML\")\nval b = \"text <b data-text='\\\$second'></b>\"\n" +
                "val c = \"text <b data-text='\\\$unmarked'></b>\"\n"
        assertEquals(listOf("first", "second"), read(src))
    }

    @Test
    fun `a literal handed to a parameter marked as HTML is searched`() {
        val src =
            "import org.intellij.lang.annotations.Language\n" +
                "fun show(@Language(\"HTML\") html: String) = html\n" +
                "val a = show(\"text <b data-text='\\\$shown'></b>\")\n"
        assertEquals(listOf("shown"), read(src))
    }

    @Test
    fun `an annotation's arguments hold no markup`() {
        assertEquals(emptyList(), read("@Deprecated(\"<b data-text='\\\$old'></b>\")\nfun f() = Unit\n"))
    }
}
