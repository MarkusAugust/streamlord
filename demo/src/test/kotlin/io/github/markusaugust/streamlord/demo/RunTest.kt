package io.github.markusaugust.streamlord.demo

import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Run buttons on the reference pages, against the service as Main.kt assembles it. Every
 * example answers with one patch of `#run-<id>`: what the code rendered, what it put on the wire,
 * or what Streamlord refused.
 */
class RunTest {
    private suspend fun ApplicationTestBuilder.run(
        id: String,
        signals: String,
    ): HttpResponse =
        client.post("/run/$id") {
            contentType(ContentType.Application.Json)
            setBody(signals)
        }

    /** The one frame that patches the example's output, which is what the page shows. */
    private fun report(
        id: String,
        body: String,
    ): String {
        val frames = body.split("\n\n").filter { it.startsWith("event:") }
        val report = frames.single { it.contains("data: selector #run-$id\n") }
        assertTrue(report.contains("data: mode inner"), report)
        return report
    }

    @Test
    fun `every example answers its defaults with a patch of its own output`() =
        testApplication {
            application { live() }

            for (runnable in RUNNABLES) {
                val response = run(runnable.id, "{}")
                assertEquals(HttpStatusCode.OK, response.status, runnable.id)
                val report = report(runnable.id, response.bodyAsText())
                assertTrue(report.contains("run__wire") || report.contains("run__refused"), report)
            }
        }

    @Test
    fun `the examples are seven, and each id is a plain word`() {
        assertEquals(listOf("feed", "escape", "trusted", "onclick", "signals", "redirect", "modes"), RUNNABLES.map { it.id })
        for (runnable in RUNNABLES) assertTrue(runnable.id.matches(Regex("[a-z]+")), runnable.id)
    }

    @Test
    fun `the feed appends the reader's text, escaped, and patches the count`() =
        testApplication {
            application { live() }

            val body = run("feed", """{"run":{"feed":{"text":"<b>Gorvek</b>","heads":41}}}""").bodyAsText()
            val report = report("feed", body)

            assertTrue(report.contains("&lt;b&gt;Gorvek&lt;/b&gt;"), report)
            assertFalse(report.contains("<b>Gorvek"), report)
            assertTrue(report.contains("data: mode append"), report)
            assertTrue(report.contains("&quot;heads&quot;:41"), report)
        }

    @Test
    fun `a name in text is escaped by interpolate`() =
        testApplication {
            application { live() }

            val report = report("escape", run("escape", """{"run":{"escape":{"name":"<b>Merigall</b>"}}}""").bodyAsText())

            // Rendered as text on the page: the tag arrives escaped once more for the frame.
            assertTrue(report.contains("Welcome, &lt;b&gt;Merigall&lt;/b&gt;"), report)
            assertFalse(report.contains("<b>"), report)
        }

    @Test
    fun `the same name in onclick is refused, in a fixed shape`() =
        testApplication {
            application { live() }

            val report = report("onclick", run("onclick", """{"run":{"onclick":{"name":"x'); steal(); ('"}}}""").bodyAsText())

            assertTrue(report.contains("run__refused"), report)
            assertFalse(report.contains("run__wire"), report)
            assertFalse(report.contains("steal(); ('\""), report)
        }

    @Test
    fun `trusted writes a colour from the list unchanged and refuses one that is not`() =
        testApplication {
            application { live() }

            val kept = report("trusted", run("trusted", """{"run":{"trusted":{"color":"teal"}}}""").bodyAsText())
            assertTrue(kept.contains("""<p style="color: teal">Merigall holds the wall</p>"""), kept)

            val hostile = report("trusted", run("trusted", """{"run":{"trusted":{"color":"red\"><script>x()</script>"}}}""").bodyAsText())
            assertTrue(hostile.contains("run__refused"), hostile)
            assertFalse(hostile.contains("<script"), hostile)
            assertFalse(hostile.contains("x()"), hostile)
        }

    @Test
    fun `patchSignals writes the reader's value as JSON`() =
        testApplication {
            application { live() }

            val report = report("signals", run("signals", """{"run":{"signals":{"hero":"Gorvek \"the\" Red"}}}""").bodyAsText())

            assertTrue(report.contains("datastar-patch-signals"), report)
            assertTrue(report.contains("""Gorvek \&quot;the\&quot; Red"""), report)
        }

    @Test
    fun `redirect quotes a path and refuses javascript`() =
        testApplication {
            application { live() }

            val kept = report("redirect", run("redirect", """{"run":{"redirect":{"url":"/quests/7"}}}""").bodyAsText())
            assertTrue(kept.contains("datastar-patch-elements"), kept)
            assertTrue(kept.contains("/quests/7"), kept)

            val refused = report("redirect", run("redirect", """{"run":{"redirect":{"url":"javascript:alert(1)"}}}""").bodyAsText())
            assertTrue(refused.contains("run__refused"), refused)
            assertFalse(refused.contains("run__wire"), refused)
        }

    @Test
    fun `each of the eight modes goes out as itself, and the wall is applied in the browser`() =
        testApplication {
            application { live() }

            for (mode in listOf("outer", "inner", "replace", "prepend", "append", "before", "after", "remove")) {
                val body = run("modes", """{"run":{"modes":{"mode":"$mode"}}}""").bodyAsText()
                val report = report("modes", body)
                assertTrue(report.contains("""id="stone""""), report)

                // The example's own patch, sent after the report, so the browser applies it to the wall.
                // Outer is the default, and the encoder leaves a default mode off the wire.
                val frames = body.split("\n\n").filter { it.startsWith("event:") }
                assertEquals(2, frames.size, body)
                assertTrue(frames[1].contains("data: selector #stone"), frames[1])
                if (mode == "outer") {
                    assertFalse(frames[1].contains("data: mode"), frames[1])
                } else {
                    assertTrue(frames[1].contains("data: mode $mode"), frames[1])
                    assertTrue(report.contains("data: elements data: mode $mode"), "$mode: $report")
                }
            }
        }

    @Test
    fun `a mode that is not one of the eight is refused and nothing is applied`() =
        testApplication {
            application { live() }

            val body = run("modes", """{"run":{"modes":{"mode":"<i>sideways</i>"}}}""").bodyAsText()
            val frames = body.split("\n\n").filter { it.startsWith("event:") }

            assertEquals(1, frames.size, body)
            assertTrue(frames[0].contains("run__refused"), body)
            assertFalse(body.contains("<i>"), body)
        }

    @Test
    fun `a value too long for the box is refused before the example runs`() =
        testApplication {
            application { live() }

            val long = "M".repeat(RUN_VALUE_MAX + 1)
            val report = report("escape", run("escape", """{"run":{"escape":{"name":"$long"}}}""").bodyAsText())

            assertTrue(report.contains("run__refused"), report)
            assertFalse(report.contains(long), report)
        }

    @Test
    fun `an example that does not exist is a 404 with a fixed text`() =
        testApplication {
            application { live() }

            val response = run("<script>", "{}")

            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals("No such example", response.bodyAsText())
        }

    @Test
    fun `signals past the plugin's limit are a 413`() =
        testApplication {
            application { live() }

            val response = run("escape", """{"run":{"escape":{"name":"${"M".repeat(5000)}"}}}""")

            assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
            assertEquals("Signals too large", response.bodyAsText())
        }

    @Test
    fun `the recording is the same every time`() =
        runTest {
            for (runnable in RUNNABLES) {
                assertEquals(recordedOutput(runnable), recordedOutput(runnable), runnable.id)
            }
        }

    @Test
    fun `the recording is what the route patches into the output`() =
        testApplication {
            application { live() }

            for (runnable in RUNNABLES) {
                val report = report(runnable.id, run(runnable.id, "{}").bodyAsText())
                val elements =
                    report.lines().filter { it.startsWith("data: elements ") }.joinToString("\n") { it.removePrefix("data: elements ") }
                assertEquals(recordedOutput(runnable), elements, runnable.id)
            }
        }
}
