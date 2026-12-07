package io.github.markusaugust.streamlord.semantics

import io.github.markusaugust.streamlord.core.json.JsonParser
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Whose a call is, and whether what a literal is handed to is marked as HTML, held to the calls of `cases/call-resolution.json`,
 * which Kotlin compiled and ran, and to cases of calls that share a name with one of Streamlord's.
 */
class CallAnswersTest {
    private val rows =
        JsonParser
            .parseObject(File("../editors/vscode/test/fixtures/cases/call-resolution.json").readText())
            .array("calls")!!
            .objects()

    /** A call after the mark of a case, and whose it is: somebody else's, Streamlord's, or null where it does not resolve. */
    private val foreign =
        mapOf(
            "fun f(s: DatastarStream) { s./*@*/patchElements(\"x\") }" to false,
            "class Logged(val to: DatastarStream) : DatastarStream by to\nfun f(s: Logged) { s./*@*/patchElements(\"x\") }" to false,
            "fun f(s: Feed) { s./*@*/patchElements(\"x\") }\nclass Feed { fun patchElements(s: String) {} }" to true,
            "interface F { fun patchElements(s: String) }\ninterface A : F\n" +
                "interface B : F { override fun patchElements(s: String) {} }\n" +
                "interface C : A, B\nfun f(s: C) { s./*@*/patchElements(\"x\") }" to true,
            "open class Sink<T> { fun patchElements(s: T) {} }\nclass S : Sink<String>()\nfun f(s: S) { s./*@*/patchElements(\"x\") }" to
                true,
            "fun f(s: io.github.markusaugust.streamlordish.Ish) { s./*@*/patchElements(\"x\") }" to true,
            "fun f() = /*@*/interpolate(\"%s\", 1)\nfun interpolate(a: String, b: Int) = a + b" to true,
            "fun f() = /*@*/Html(\"x\")\nclass Html(val s: String)" to true,
            "fun f() = /*@*/Trusted(\"x\")" to false,
            "fun f() { class L { fun patchElements(s: String) {} }; L()./*@*/patchElements(\"x\") }" to true,
            // One that overrides Streamlord's is called as Streamlord's is.
            "abstract class M : DatastarStream { override suspend fun patchElements(elements: String, selector: String?, " +
                "mode: io.github.markusaugust.streamlord.core.domain.ElementPatchMode, " +
                "namespace: io.github.markusaugust.streamlord.core.domain.ElementNamespace, useViewTransition: Boolean, " +
                "viewTransitionSelector: String?, eventId: String?, retry: kotlin.time.Duration?) {} }\n" +
                "suspend fun f(m: M) = m./*@*/patchElements(\"x\")" to false,
            // What does not resolve is nobody's the host can tell: the text decides.
            "fun f(s: Nowhere) { s./*@*/patchElements(\"x\") }" to null,
            "fun f(s: Feed) { s./*@*/patchElements() }\nclass Feed { fun patchElements(s: String) {} }" to null,
        )

    /** A literal after the mark of a case, and what is told of it. */
    private val literals =
        mapOf(
            "fun f() = show(/*@*/\"x\")\nfun show(@Language(\"HTML\") s: String) = s" to true,
            "fun f() = show(/*@*/\"x\" + 1)\nfun show(@Language(\"HTML\") s: String) = s" to true,
            "fun f() = show(b = /*@*/\"x\", a = \"y\")\nfun show(@Language(\"HTML\") a: String, b: String) = a + b" to false,
            "fun f() = Row(/*@*/\"x\")\nclass Row(@Language(\"HTML\") val cell: String)" to true,
            "fun f() { page = /*@*/\"x\" }\n@Language(\"HTML\") var page = \"\"" to true,
            "fun f() = show(/*@*/\"x\")\nfun show(@Language(\"JSON\") s: String) = s" to false,
            "fun f() = show(/*@*/\"x\")\nfun show(s: String) = s" to false,
            // A comment marks the literal itself, which the text reads.
            "fun f() = show(/* language=HTML */ /*@*/\"x\")\nfun show(s: String) = s" to null,
            "fun f(): String {\n    // language=HTML\n    return show(/*@*/\"x\")\n}\nfun show(s: String) = s" to null,
            "fun f() { page = /*@*/\"x\" }\nvar page = \"\"" to false,
            // So does a mark on what it stands in, which may be more than a function or a property.
            "@Language(\"HTML\") fun f() = show(/*@*/\"x\")\nfun show(s: String) = s" to null,
            "class P { val b: String\n init {\n // language=HTML\n b = show(/*@*/\"x\") } }\nfun show(s: String) = s" to null,
            "open class A(s: String)\n// language=HTML\nclass B : A(/*@*/\"x\")" to null,
            // Trimmed markup is the markup it was.
            "fun f() = show(/*@*/\"\"\"x\"\"\".trimIndent())\nfun show(@Language(\"HTML\") s: String) = s" to true,
            "fun f() { page = /*@*/\"\"\"|x\"\"\".trimMargin() }\n@Language(\"HTML\") var page = \"\"" to true,
            "fun f() = show(/*@*/\"\"\"x\"\"\".trim())\nfun show(@Language(\"HTML\") s: String) = s" to null,
            "fun f() = show(/*@*/\$\$\"x\")\nfun show(@Language(\"HTML\") s: String) = s" to true,
            "val a = /*@*/\"x\"" to null,
            "fun f() = nowhere(/*@*/\"x\")" to null,
        )

    @Test
    fun `a call is whose its declaration is, and a literal is marked as what it is handed to is`() {
        val dir = createTempDirectory("calls").toFile()
        val imports =
            "import org.intellij.lang.annotations.Language\nimport io.github.markusaugust.streamlord.core.port.driving.DatastarStream\n" +
                "import io.github.markusaugust.streamlord.core.domain.Trusted\n"

        fun write(
            name: String,
            source: String,
            imports: String = "import org.intellij.lang.annotations.Language\n",
        ) = File(dir, "$name.kt").writeText("package $name\n$imports$source\n")
        rows.forEachIndexed { k, row -> write("row$k", row.string("source")!!) }
        foreign.keys.forEachIndexed { k, source -> write("foreign$k", source, imports) }
        literals.keys.forEachIndexed { k, source -> write("literal$k", source) }
        File(dir, "Other.kt").writeText("package other\nfun show(h: String) = \"imported\"\n")
        File(dir, "Ish.kt").writeText("package io.github.markusaugust.streamlordish\nclass Ish { fun patchElements(s: String) {} }\n")
        val wrong =
            inSession(dir, classPath("kotlin-stdlib", "org.jetbrains/annotations", "streamlord-core", "coroutines")) { _, files ->
                val byName = files.associateBy { it.name.removeSuffix(".kt") }

                fun <T> told(
                    name: String,
                    read: KaSession.(KtFile, Int) -> T,
                ): T {
                    val file = byName.getValue(name)
                    return analyze(file) { contextOf<KaSession>().read(file, file.text.indexOf("/*@*/") + "/*@*/".length) }
                }
                rows.mapIndexedNotNull { k, row ->
                    val html = told("row$k") { file, at -> markedHtml(file, file.text.indexOf('"', at)) }
                    "html is $html: ${row.string("source")}".takeIf { (html == true) != row.boolean("html") }
                } +
                    foreign.entries.mapIndexedNotNull { k, (source, want) ->
                        "foreign is not $want: $source".takeIf { told("foreign$k") { file, at -> foreign(file, at) } != want }
                    } +
                    literals.entries.mapIndexedNotNull { k, (source, want) ->
                        val got = told("literal$k") { file, at -> markedHtml(file, at) }
                        "literal is $got, not $want: $source".takeIf { got != want }
                    }
            }
        assertEquals("", wrong.joinToString("\n\n"))
    }
}
