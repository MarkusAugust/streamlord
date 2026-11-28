import io.github.markusaugust.streamlord.demo.RUNNABLES
import io.github.markusaugust.streamlord.demo.recordedOutput
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Run buttons against the code they run: the fence on the page is the region in the demo's
 * Runnable.kt, and the panel the site is built with is the one this build records.
 */
class RunnablesTest {
    private val demoSource = File("../demo/src/main/kotlin/io/github/markusaugust/streamlord/demo/Runnable.kt")
    private val pages = File("../docs/src/content/docs")
    private val panels = File("../docs/src/generated/run")

    @Test
    fun `a region is the code between its markers, dedented to the marker`() {
        val source =
            """
            |fun x() {
            |    // run:gate
            |    patchElements(selector = "#gate") {
            |        p { +"Merigall" }
            |    }
            |
            |    // end run
            |}
            """.trimMargin()

        assertEquals(
            mapOf("gate" to "patchElements(selector = \"#gate\") {\n    p { +\"Merigall\" }\n}\n"),
            runRegions(source),
        )
    }

    @Test
    fun `a fence that differs from its region is rewritten, and one with an unknown id is a problem`() {
        val page =
            """
            |Text.
            |
            |```kotlin sample=none run=gate
            |patchElements(selector = "#old")
            |```
            |
            |```kotlin sample=none run=nowhere
            |x()
            |```
            |
            |```kotlin sample=stream
            |untouched()
            |```
            """.trimMargin()

        val (synced, problems) = syncRunFences(page, mapOf("gate" to "a()\nb()"), mapOf("gate" to "0123456789ab"))

        assertTrue(synced.contains("```kotlin sample=none run=gate recorded=0123456789ab\na()\nb()\n```"), synced)
        assertTrue(synced.contains("```kotlin sample=none run=nowhere\nx()\n```"), synced)
        assertTrue(synced.contains("untouched()"), synced)
        assertEquals(1, problems.size, problems.toString())
        assertTrue(problems.single().contains("no runnable is named 'nowhere'"), problems.single())
    }

    @Test
    fun `a run fence must say sample=none`() {
        val (_, problems) = syncRunFences("```kotlin run=gate\na()\n```", mapOf("gate" to "a()"))

        assertTrue(problems.single().contains("needs sample=none"), problems.toString())
    }

    @Test
    fun `every fence on the pages is its region, and every example is shown once`() {
        val regions = runRegions(demoSource.readText())
        assertEquals(RUNNABLES.map { it.id }.toSet(), regions.keys)
        val digests = RUNNABLES.associate { it.id to runDigest(runPanel(it, runBlocking { recordedOutput(it) }) + "\n") }

        val shown = mutableMapOf<String, Int>()
        for (page in pages.walkTopDown().filter { it.extension == "md" }) {
            val text = page.readText()
            val (synced, problems) = syncRunFences(text, regions, digests)
            assertEquals(emptyList(), problems, page.name)
            assertEquals(text, synced, "${page.name} shows a Run example that is not the demo's code")
            for (fence in runFences(text)) shown[fence.id] = (shown[fence.id] ?: 0) + 1
        }
        assertEquals(RUNNABLES.associate { it.id to 1 }, shown)
    }

    @Test
    fun `the panels the site is built with are the ones recorded now`() {
        for (runnable in RUNNABLES) {
            val panel = runPanel(runnable, runBlocking { recordedOutput(runnable) }) + "\n"
            assertEquals(panel, File(panels, "${runnable.id}.html").readText(), "generated/run/${runnable.id}.html is stale")
        }
        assertEquals(RUNNABLES.map { "${it.id}.html" }.toSet(), panels.list().orEmpty().toSet())
    }

    @Test
    fun `a panel is the same every time, namespaced, and asks for its own signals only`() {
        for (runnable in RUNNABLES) {
            val id = runnable.id
            val recorded = runBlocking { recordedOutput(runnable) }
            val panel = runPanel(runnable, recorded)

            assertEquals(panel, runPanel(runnable, runBlocking { recordedOutput(runnable) }))
            assertTrue(panel.contains("""id="run-$id" aria-live="polite">$recorded</div>"""), panel)
            assertTrue(panel.contains("@post('__SERVICE__/run/$id', {filterSignals: {include: /^run\\.$id\\./}"), panel)
            assertTrue(panel.contains("data-signals=\"{run: {$id: {"), panel)
            for (input in runnable.inputs) assertTrue(panel.contains("""data-bind="run.$id.${input.name}""""), panel)
        }
    }
}
