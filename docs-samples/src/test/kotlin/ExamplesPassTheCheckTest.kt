import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every Kotlin example the pages show, as this module compiles it, run through the check a build runs, with the types it
 * compiles against: what the documentation teaches gives no `value-as-expression`. A page that wrote an expression the
 * check refuses would teach a reader code their own build then fails.
 */
class ExamplesPassTheCheckTest {
    @Test
    fun `the examples of the documentation give no value-as-expression in the check`() {
        val work = createTempDirectory("examples-check").toFile()
        // One value from outside of its own, so a check that judged nothing is not taken for one that found nothing.
        val canary = work.resolve("canary").apply { mkdirs() }
        canary.resolve("Canary.kt").writeText(
            "import no.sobernetics.streamlord.html.dataText\n\nfun kotlinx.html.HTMLTag.canary(q: String) = dataText(q)\n",
        )
        try {
            val java = File(System.getProperty("java.home"), "bin/java").path
            val command =
                listOf(
                    java,
                    "-Xmx1g",
                    "-cp",
                    System.getProperty("check.program"),
                    "no.sobernetics.streamlord.check.Check",
                    "--source",
                    System.getProperty("check.samples"),
                    "--source",
                    System.getProperty("check.own"),
                    "--source",
                    canary.path,
                    "--classpath",
                    System.getProperty("check.classpath"),
                )
            val out = work.resolve("out.txt")
            val err = work.resolve("err.txt")
            val process = ProcessBuilder(command).directory(work).redirectOutput(out).redirectError(err)
            val exit = process.start().waitFor()
            // 2 is a check that could not run or knew no types: then it said nothing of the examples.
            assertEquals(1, exit, "the check ended with $exit:\n${out.readText()}\n${err.readText()}")
            val refused = out.readLines().filter { "[value-as-expression]" in it }
            val where = refused.map { line -> PLACE.find(line)?.let { "${File(it.groupValues[1]).name}:${it.groupValues[2]}" } ?: line }
            assertEquals(listOf("Canary.kt:3"), where, out.readText())
        } finally {
            work.deleteRecursively()
        }
    }

    private companion object {
        /** The file and line a finding starts with, `path/Page.kt:12:5: warning: ...`. */
        val PLACE = Regex("""^(.+?\.kt):(\d+):\d+: """)
    }
}
