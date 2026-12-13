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
 * Whose a call is, held to cases of calls that share a name with one of Streamlord's.
 */
class CallAnswersTest {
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

    @Test
    fun `a call is whose its declaration is`() {
        val dir = createTempDirectory("calls").toFile()
        val imports =
            "import org.intellij.lang.annotations.Language\nimport io.github.markusaugust.streamlord.core.port.driving.DatastarStream\n"

        fun write(
            name: String,
            source: String,
            imports: String = "import org.intellij.lang.annotations.Language\n",
        ) = File(dir, "$name.kt").writeText("package $name\n$imports$source\n")
        foreign.keys.forEachIndexed { k, source -> write("foreign$k", source, imports) }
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
                foreign.entries.mapIndexedNotNull { k, (source, want) ->
                    "foreign is not $want: $source".takeIf { told("foreign$k") { file, at -> foreign(file, at) } != want }
                }
            }
        assertEquals("", wrong.joinToString("\n\n"))
    }
}
