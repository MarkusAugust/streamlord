package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * By text alone a cast gives its value the type it writes, as Kotlin's grammar does (`x as T` is a T), and a number marked as
 * HTML is no markup, as with types.
 */
class TextCastsAndNumbersTest {
    private val ours = "import io.github.markusaugust.streamlord.core.domain.*\nimport org.intellij.lang.annotations.Language\n"

    private fun told(
        body: String,
        imports: String = "",
    ): List<String> {
        val src = ours + imports + body
        return Analyzer().analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map {
            "${it.code.id} ${it.severity.name.lowercase()} ${src.substring(it.start, it.end)}"
        }
    }

    @Test
    fun `a cast to a Map stands among a tag's attributes`() {
        assertEquals(emptyList(), told("fun castOne(any: Any): Html = interpolate(\"<b %s>Pay</b>\", any as Map<String, String>)\n"))
        assertEquals(emptyList(), told("fun castTwo(any: Any): Html = interpolate(\"<b %s>Pay</b>\", any as? Map<String, String>)\n"))
        assertEquals(
            emptyList(),
            told("fun castThree(any: Any): Html = interpolate { \"<b \${+(any as Map<String, String>)}>Pay</b>\" }\n"),
        )
    }

    @Test
    fun `a cast to a String among a tag's attributes is refused as a String is`() {
        assertEquals(
            listOf("unsafe-interpolation error %s"),
            told("fun castFour(any: Any): Html = interpolate(\"<b %s>Pay</b>\", any as String)\n"),
        )
    }

    @Test
    fun `a String cast to a String in brackets is still text from outside in Trusted`() {
        for (value in listOf("q as String", "(q as String)")) {
            assertEquals(
                listOf("trusted-outside-text warning Trusted($value)"),
                told("fun shown(q: String): Html = interpolate(\"<p>%s</p>\", Trusted($value))\n"),
                value,
            )
        }
    }

    @Test
    fun `a cast to a String by its name in full or an alias is still text from outside in Trusted`() {
        assertEquals(
            listOf("trusted-outside-text warning Trusted(q as kotlin.String)"),
            told("fun shown(q: String): Html = interpolate(\"<p>%s</p>\", Trusted(q as kotlin.String))\n"),
        )
        assertEquals(
            listOf("trusted-outside-text warning Trusted(q as Text)"),
            told(
                "fun shown(q: String): Html = interpolate(\"<p>%s</p>\", Trusted(q as Text))\n",
                imports = "import kotlin.String as Text\n",
            ),
        )
    }

    @Test
    fun `a cast to a class of the file stands among a tag's attributes, safe or not, and one to another class does not`() {
        val attributes = "class Attributes : HashMap<String, String>()\n"
        for (cast in listOf("as", "as?")) {
            assertEquals(
                emptyList(),
                told(attributes + "fun castFive(any: Any): Html = interpolate(\"<b %s>Pay</b>\", any $cast Attributes)\n"),
                cast,
            )
        }
        assertEquals(
            listOf("unsafe-interpolation warning %s"),
            told("fun castSeven(any: Any): Html = interpolate(\"<b %s>x</b>\", any as Serializable)\n"),
        )
        assertEquals(
            listOf("unsafe-interpolation error %s"),
            told(
                "fun castSix(any: Any): Html = interpolate(\"<b %s>Pay</b>\", any as? Text)\n",
                imports = "import kotlin.String as Text\n",
            ),
        )
    }

    @Test
    fun `a number marked as HTML is no markup`() {
        for (type in listOf("java.math.BigDecimal", "Number", "Int", "Boolean", "java.math.BigInteger")) {
            val value =
                if (type == "Boolean") {
                    "true"
                } else if (type == "Int" || type == "Number") {
                    "1"
                } else {
                    "$type.ONE"
                }
            assertEquals(
                emptyList(),
                told("@Language(\"HTML\") val price: $type = $value\nfun shown(): Html = interpolate(\"<div>%s</div>\", price)\n"),
                type,
            )
        }
        val bare = "@Language(\"HTML\") val price: BigDecimal = BigDecimal.ONE\nfun shown(): Html = interpolate(\"<div>%s</div>\", price)\n"
        assertEquals(emptyList(), told(bare, imports = "import java.math.BigDecimal\n"))
        assertEquals(emptyList(), told(bare.replace("BigDecimal", "Money"), imports = "import java.math.BigDecimal as Money\n"))
        assertEquals(
            emptyList(),
            told("@Language(\"HTML\") val price: Number? = 1\nfun shown(): Html = interpolate(\"<div>%s</div>\", price)\n"),
        )
    }

    @Test
    fun `a property of a type the file imports, or an alias of one, is of that type`() {
        val body = "class T(val price: BigDecimal)\nfun shown(t: T): String = \"<div style=\\\"width: \${t.price}px\\\"></div>\"\n"
        assertEquals(emptyList(), told(body.replace("BigDecimal", "java.math.BigDecimal")))
        assertEquals(emptyList(), told(body, imports = "import java.math.BigDecimal\n"))
        assertEquals(
            listOf("trusted-outside-text warning Trusted(t.name)"),
            told(
                "class T(val name: Text)\nfun shown(t: T): Html = interpolate(\"<p>%s</p>\", Trusted(t.name))\n",
                imports = "import kotlin.String as Text\n",
            ),
        )
    }

    @Test
    fun `a bare name no import of it alone gives is not known to be a number`() {
        val bare = "@Language(\"HTML\") val price: BigDecimal = BigDecimal.ONE\nfun shown(): Html = interpolate(\"<div>%s</div>\", price)\n"
        // A class of the file's own package named BigDecimal would win over the star import.
        assertEquals(listOf("interpolate-template warning %s"), told(bare, imports = "import java.math.*\n"))
        assertEquals(listOf("interpolate-template warning %s"), told(bare))
    }

    @Test
    fun `a String marked as HTML is still printed as text`() {
        assertEquals(
            listOf("interpolate-template warning %s"),
            told("@Language(\"HTML\") val price: String = \"<b>1</b>\"\nfun shown(): Html = interpolate(\"<div>%s</div>\", price)\n"),
        )
    }

    @Test
    fun `Java's String the file imports is a String`() {
        assertEquals(
            listOf("unescaped-interpolation warning \$s"),
            told(
                "fun f(q: String): String {\n    val s: String = q\n    return \"<div>\$s</div>\"\n}\n",
                imports = "import java.lang.String\n",
            ),
        )
    }

    @Test
    fun `a class of the file takes the name of Kotlin's`() {
        assertEquals(
            listOf("interpolate-template warning %s"),
            told("class Number\n@Language(\"HTML\") val s: Number = Number()\nfun shown(): Html = interpolate(\"<div>%s</div>\", s)\n"),
        )
    }
}
