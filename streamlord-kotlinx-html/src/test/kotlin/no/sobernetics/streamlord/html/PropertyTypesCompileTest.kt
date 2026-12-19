package no.sobernetics.streamlord.html

import kotlinx.html.TagConsumer
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the property helpers promise is a compile error, so the Kotlin compiler is the oracle: each call is
 * compiled against this module, and a value of another type, a number helper on a string, or a path
 * through a class the step before does not hold, must not compile.
 */
class PropertyTypesCompileTest {
    private val classpath =
        listOf(Casing::class.java, ElementPatchMode::class.java, TagConsumer::class.java, KotlinVersion::class.java)
            .map {
                File(
                    it.protectionDomain.codeSource.location
                        .toURI(),
                ).path
            }.distinct()
            .joinToString(File.pathSeparator)

    /** The errors the compiler gives for [body] in a function with a tag in scope; none where it compiles. */
    private fun errors(body: String): List<String> {
        val dir = Files.createTempDirectory("property-types").toFile()
        val source =
            File(dir, "Probe.kt").apply {
                writeText(
                    """
                    import kotlinx.html.*
                    import no.sobernetics.streamlord.html.*

                    enum class Mood { CALM, ANGRY }
                    data class Address(val city: String = "", val zip: Int = 0)
                    data class S(
                        val title: String = "",
                        val count: Int = 0,
                        val total: Long = 0,
                        val price: Double = 0.0,
                        val open: Boolean = false,
                        val mood: Mood = Mood.CALM,
                        val note: String? = null,
                        val address: Address = Address(),
                        val draft: Address? = null,
                        val tags: List<String> = emptyList(),
                    )

                    fun FlowContent.probe() {
                        $body
                    }
                    """.trimIndent(),
                )
            }
        val out = ByteArrayOutputStream()
        K2JVMCompiler().exec(
            PrintStream(out),
            "-no-stdlib",
            "-no-reflect",
            "-classpath",
            classpath,
            "-d",
            File(dir, "out").path,
            source.path,
        )
        dir.deleteRecursively()
        return out.toString().lines().filter { "error:" in it }
    }

    @Test
    fun `a value of the property's type compiles, through a path too`() {
        assertEquals(
            emptyList(),
            errors(
                """
                set(S::title, "x"); set(S::count, 3); set(S::total, 3L); set(S::price, 2.5); set(S::open, true)
                set(S::mood, Mood.ANGRY); set(S::note, "n"); setExpr(S::tags, "[]")
                increment(S::count); decrement(S::price); toggle(S::open); not(S::open)
                signal(S::address then Address::city); signal(S::draft then Address::zip)
                set(S::address then Address::city, "Bonereach"); increment(S::address then Address::zip)
                input { dataBind(S::title) }; button { dataIndicator(S::open) }
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `a value of another type, a helper of another kind or a path that does not hold does not compile`() {
        for (call in listOf(
            "set(S::count, \"ten\")",
            "set(S::title, 3)",
            "set(S::open, \"yes\")",
            "set(S::price, 3)",
            "set(S::mood, \"CALM\")",
            "set(S::tags, listOf(\"a\"))",
            "increment(S::title)",
            "decrement(S::open)",
            "toggle(S::count)",
            "not(S::title)",
            "button { dataIndicator(S::title) }",
            "signal(S::address then S::title)",
            "set(S::address then Address::zip, \"x\")",
            "signal(S::misspelled)",
        )) {
            assertTrue(errors(call).isNotEmpty(), "$call compiles")
        }
    }
}
