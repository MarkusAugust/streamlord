package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * By text alone a cast gives its value the type it writes, as Kotlin's grammar does (`x as T` is a T), and a type the file
 * imports or aliases is that type: what a value in a Datastar expression is judged by.
 */
class TextCastsAndNumbersTest {
    private val dsl = "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n"

    private fun told(
        body: String,
        imports: String = "",
    ): List<String> {
        val src = dsl + imports + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map {
            "${it.code.id} ${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    /** A function of [params] whose button runs an action with [value] in its URL. */
    private fun clicked(
        params: String,
        value: String,
    ) = "fun FlowContent.f($params) = button { dataOnClick(\"@get('/x/\${$value}')\") }\n"

    @Test
    fun `a cast to a String is a String`() {
        assertEquals(listOf("unsafe-interpolation warning \${any as String}"), told(clicked("any: Any", "any as String")))
    }

    @Test
    fun `a cast to a String by its name in full or an alias is a String`() {
        assertEquals(listOf("unsafe-interpolation warning \${q as kotlin.String}"), told(clicked("q: Any", "q as kotlin.String")))
        assertEquals(
            listOf("unsafe-interpolation warning \${q as Text}"),
            told(clicked("q: Any", "q as Text"), imports = "import kotlin.String as Text\n"),
        )
    }

    @Test
    fun `a property of a type the file imports, or an alias of one, is of that type`() {
        val body = "class T(val price: BigDecimal)\n" + clicked("t: T", "t.price")
        assertEquals(emptyList(), told(body.replace("BigDecimal", "java.math.BigDecimal")))
        assertEquals(emptyList(), told(body, imports = "import java.math.BigDecimal\n"))
        assertEquals(emptyList(), told(body.replace("BigDecimal", "Money"), imports = "import java.math.BigDecimal as Money\n"))
        assertEquals(
            listOf("unsafe-interpolation warning \${t.name}"),
            told("class T(val name: Text)\n" + clicked("t: T", "t.name"), imports = "import kotlin.String as Text\n"),
        )
    }

    @Test
    fun `a bare name no import of it alone gives is not known to be a number`() {
        val bare = "val price: BigDecimal = BigDecimal.ONE\n" + clicked("", "price")
        // A class of the file's own package named BigDecimal would win over the star import: a type the text cannot tell, a hint.
        assertEquals(listOf("unsafe-interpolation hint \${price}"), told(bare, imports = "import java.math.*\n"))
        assertEquals(listOf("unsafe-interpolation hint \${price}"), told(bare))
    }

    @Test
    fun `Java's String the file imports is a String`() {
        assertEquals(
            listOf("unsafe-interpolation warning \$s"),
            told(
                "fun FlowContent.f(q: String) {\n    val s: String = q\n    button { dataOnClick(\"@get('/x/\$s')\") }\n}\n",
                imports = "import java.lang.String\n",
            ),
        )
    }

    @Test
    fun `a class of the file takes the name of Kotlin's`() {
        assertEquals(
            listOf("unsafe-interpolation warning \${s}"),
            told("class Number\nval s: Number = Number()\n" + clicked("", "s")),
        )
    }
}
