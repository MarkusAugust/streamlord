package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** A var given another value is not followed to where it goes: what it is first set to need not be what it gives (#436). */
class VarGivenAgainTest {
    private val language = "import org.intellij.lang.annotations.Language\n"

    /** Each literal of [src] the text reads as HTML, by its first word. */
    private fun html(src: String): List<String> =
        lexKotlin(src).strings.filter { isHtmlString(src, it) }.map { src.substring(it.start + 1, it.end).substringBefore(' ') }

    @Test
    fun `the first value of a var given another one is not HTML by the mark of what returns it`() {
        val src =
            language +
                "@Language(\"HTML\")\nfun a(): String {\n    var s = \"first x\"\n    s = \"later x\"\n    return s\n}\n" +
                "@Language(\"HTML\")\nfun b(): String {\n    var s = \"kept x\"\n    s += \"more\"\n    return s\n}\n" +
                "@Language(\"HTML\")\nfun c(): String {\n    var s = \"alone x\"\n    return s\n}\n" +
                "@Language(\"HTML\")\nfun d(): String {\n    val s = \"value x\"\n    return s\n}\n"
        assertEquals(listOf("kept", "alone", "value"), html(src))
    }

    @Test
    fun `a value given in a branch of when without braces counts`() {
        val src =
            language +
                "@Language(\"HTML\")\nfun a(n: Int): String {\n    var s = \"one x\"\n    when (n) { 1 -> s = \"y\" }\n    return s\n}\n" +
                "@Language(\"HTML\")\nfun b(n: Int): String {\n    var s = \"two x\"\n    when {\n        n > 1 ->\n            s = \"y\"\n        else -> s = \"z\"\n    }\n    return s\n}\n"
        assertEquals(emptyList(), html(src).filter { it == "one" || it == "two" })
    }
}
