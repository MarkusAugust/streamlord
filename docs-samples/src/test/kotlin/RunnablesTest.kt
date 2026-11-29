import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.demo.RUNNABLES
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The Run buttons against the code they run: the fence on the page is the region in the demo's
 * Runnable.kt, the region is the whole of the code its own example runs, and the recorded wall is
 * the one the browser would show.
 */
class RunnablesTest {
    private val demoSource = File("../demo/src/main/kotlin/io/github/markusaugust/streamlord/demo/Runnable.kt")
    private val pages = File("../docs/src/content/docs")

    @Test
    fun `a region is the whole body of its own example's code, dedented`() {
        val source =
            """
            |Runnable("gate", Gate(), Gate.serializer(), Shows.BLOCK) { (name) ->
            |    // run:gate
            |    patchElements(selector = "#gate") {
            |        p { +name }
            |    }
            |
            |    // end run
            |},
            """.trimMargin()

        assertEquals(
            mapOf("gate" to "patchElements(selector = \"#gate\") {\n    p { +name }\n}\n"),
            runRegions(source),
        )
    }

    @Test
    fun `two examples' markers swapped fail, though each region still has a name`() {
        val source = demoSource.readText()
        val swapped =
            source
                .replace("// run:escape", "// run:SWAP")
                .replace("// run:signals", "// run:escape")
                .replace("// run:SWAP", "// run:signals")

        val failure = assertFailsWith<IllegalStateException> { runRegions(swapped) }
        assertTrue(failure.message!!.contains("run:signals sits in Runnable(\"escape\""), failure.message)
    }

    @Test
    fun `a line of the example outside its region fails`() {
        val source =
            """
            |Runnable("gate", Gate(), Gate.serializer(), Shows.BLOCK) { (name) ->
            |    val hidden = name.uppercase()
            |    // run:gate
            |    patchElements(selector = "#gate") { p { +hidden } }
            |    // end run
            |},
            """.trimMargin()

        val failure = assertFailsWith<IllegalStateException> { runRegions(source) }
        assertTrue(failure.message!!.contains("run:gate does not start where its code does"), failure.message)
    }

    @Test
    fun `a region outside every example fails`() {
        val source = "// run:loose\nx()\n// end run\n"

        val failure = assertFailsWith<IllegalStateException> { runRegions(source) }
        assertTrue(failure.message!!.contains("run:loose is in no Runnable"), failure.message)
    }

    @Test
    fun `a region after the last example is in no Runnable`() {
        val source =
            """
            |val all = listOf(
            |    Runnable("gate", Gate(), Gate.serializer(), Shows.BLOCK) { (name) ->
            |        // run:gate
            |        x(name)
            |        // end run
            |    },
            |)
            |
            |fun later() = run { ->
            |    // run:loose
            |    y()
            |    // end run
            |}
            """.trimMargin()

        val failure = assertFailsWith<IllegalStateException> { runRegions(source) }
        assertTrue(failure.message!!.contains("run:loose is in no Runnable"), failure.message)
    }

    @Test
    fun `a fence markdown does not read as one is not a Run fence`() {
        val page =
            """
            |Text.
            |
            |    ```kotlin run=indented
            |    old()
            |    ```
            |
            |<!--
            |```kotlin run=commented
            |old()
            |```
            |-->
            |
            |```kotlin run=gate
            |old()
            |```
            """.trimMargin()

        assertEquals(listOf("gate"), runFences(page).map { it.id })

        val (synced, problems) = syncRunFences(page, mapOf("gate" to "a()"))

        assertEquals(emptyList(), problems)
        assertEquals(page.replace("```kotlin run=gate\nold()", "```kotlin run=gate\na()"), synced)
    }

    @Test
    fun `fences are found as markdown finds them, indented or with tildes`() {
        val page =
            """
            |Text.
            |
            |  ```kotlin run=gate
            |  old()
            |  ```
            |
            |~~~kotlin run=wall
            |```
            |still inside
            |~~~
            |
            |````kotlin sample=stream
            |untouched()
            |````
            """.trimMargin()

        assertEquals(listOf("gate", "wall"), runFences(page).map { it.id })

        val (synced, problems) = syncRunFences(page, mapOf("gate" to "a()\nb()", "wall" to "c()"))

        assertEquals(emptyList(), problems)
        assertTrue(synced.contains("  ```kotlin run=gate\n  a()\n  b()\n  ```"), synced)
        assertTrue(synced.contains("~~~kotlin run=wall\nc()\n~~~"), synced)
        assertTrue(synced.contains("untouched()"), synced)
    }

    @Test
    fun `a fence naming an example that does not exist is a problem`() {
        val (_, problems) = syncRunFences("```kotlin run=nowhere\nx()\n```", mapOf("gate" to "a()"))

        assertTrue(problems.single().contains("no runnable is named 'nowhere'"), problems.toString())
    }

    @Test
    fun `every fence on the pages is its region, and every example is shown once`() {
        val regions = runRegions(demoSource.readText())
        assertEquals(RUNNABLES.map { it.id }.toSet(), regions.keys)

        val shown = mutableMapOf<String, Int>()
        for (page in pages.walkTopDown().filter { it.extension == "md" }) {
            val text = page.readText()
            val (synced, problems) = syncRunFences(text, regions)
            assertEquals(emptyList(), problems, page.name)
            assertEquals(text, synced, "${page.name} shows a Run example that is not the demo's code")
            for (fence in runFences(text)) shown[fence.id] = (shown[fence.id] ?: 0) + 1
        }
        assertEquals(RUNNABLES.associate { it.id to 1 }, shown)
    }

    @Test
    fun `the recorded wall is the patch applied as the browser applies each mode`() {
        val wall = """<div id="wall"><p>a</p><p class="s" id="stone">The stone</p><p>b</p></div>"""
        val new = "<p>M</p>"

        fun after(mode: ElementPatchMode) =
            applyPatch(
                wall,
                if (mode == ElementPatchMode.REMOVE) PatchElements.remove("#stone") else PatchElements(new, "#stone", mode),
            )

        val stone = """<p class="s" id="stone">The stone</p>"""
        assertEquals(wall.replace(stone, new), after(ElementPatchMode.OUTER))
        assertEquals(wall.replace(stone, new), after(ElementPatchMode.REPLACE))
        assertEquals(wall.replace("The stone", new), after(ElementPatchMode.INNER))
        assertEquals(wall.replace(">The stone", ">${new}The stone"), after(ElementPatchMode.PREPEND))
        assertEquals(wall.replace("The stone<", "The stone$new<"), after(ElementPatchMode.APPEND))
        assertEquals(wall.replace(stone, new + stone), after(ElementPatchMode.BEFORE))
        assertEquals(wall.replace(stone, stone + new), after(ElementPatchMode.AFTER))
        assertEquals(wall.replace(stone, ""), after(ElementPatchMode.REMOVE))
    }

    @Test
    fun `the pages each example is on are listed by page, as the site's formatter writes JSON`() {
        assertEquals(
            "{\n  \"a.md\": [\"y\", \"z\"],\n  \"b.md\": [\"x\"]\n}",
            runPages(mapOf("b.md" to listOf("x"), "a.md" to listOf("y", "z"))),
        )
    }

    @Test
    fun `a panel asks for its own signals only, and binds each input under its id`() {
        for (runnable in RUNNABLES) {
            val id = runnable.id
            val panel = runPanel(runnable, "")

            assertTrue(panel.contains("@post('__SERVICE__/run/$id', {filterSignals: {include: /^run\\.$id\\./}"), panel)
            assertTrue(panel.contains("data-signals=\"{run: {$id: {"), panel)
            for (input in runnable.inputs) assertTrue(panel.contains("""data-bind="run.$id.${input.name}""""), panel)
        }
    }
}
