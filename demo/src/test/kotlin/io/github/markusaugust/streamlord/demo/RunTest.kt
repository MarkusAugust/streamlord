package io.github.markusaugust.streamlord.demo

import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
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
    private companion object {
        const val FOLDED = "<details class=\"runnable__wire\"><summary>"
        const val OPEN = "<details class=\"runnable__wire\" open=\"\"><summary>"
    }

    private suspend fun ApplicationTestBuilder.run(
        id: String,
        signals: String,
    ): HttpResponse =
        client.post("/run/$id") {
            contentType(ContentType.Application.Json)
            setBody(signals)
        }

    /** The markup patched into the example's output, as the browser receives it. */
    private fun report(
        id: String,
        body: String,
    ): String {
        val frames = body.split("\n\n").filter { it.startsWith("event:") }
        val report = frames.single { it.contains("data: selector #run-$id\n") }
        assertTrue(report.contains("data: mode inner"), report)
        return report.lines().filter { it.startsWith("data: elements ") }.joinToString("\n") { it.removePrefix("data: elements ") }
    }

    private suspend fun ApplicationTestBuilder.refusal(
        id: String,
        signals: String,
    ): String {
        val response = run(id, signals)
        assertEquals(HttpStatusCode.OK, response.status, signals)
        val report = report(id, response.bodyAsText())
        assertTrue(report.contains("runnable__refused"), report)
        assertFalse(report.contains("runnable__wire"), report)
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
                assertTrue(report.contains("runnable__wire") || report.contains("runnable__refused"), report)
            }
        }

    @Test
    fun `the feed appends the reader's text, escaped, and patches the count`() =
        testApplication {
            application { live() }

            val report = report("feed", run("feed", """{"run":{"feed":{"text":"<b>Gorvek</b>","heads":41}}}""").bodyAsText())

            assertTrue(report.contains("<ul class=\"runnable__rendered\"><li>&lt;b&gt;Gorvek&lt;/b&gt;</li></ul>"), report)
            assertTrue(report.contains("data: mode append"), report)
            assertTrue(report.contains("&quot;heads&quot;:41"), report)
        }

    @Test
    fun `a count that is not a whole number in the box's range is refused by the example, not by the plugin`() =
        testApplication {
            application { live() }

            for (heads in listOf("1.5", "\"x\"", "1e30", "${HEADS_MAX + 1}", "-1", "null")) {
                refusal("feed", """{"run":{"feed":{"text":"x","heads":$heads}}}""")
            }
        }

    @Test
    fun `a name in text is escaped by interpolate`() =
        testApplication {
            application { live() }

            val report = report("escape", run("escape", """{"run":{"escape":{"name":"<b>Merigall</b>"}}}""").bodyAsText())

            assertTrue(report.contains("Welcome, &lt;b&gt;Merigall&lt;/b&gt;"), report)
            assertFalse(report.contains("<b>"), report)
        }

    @Test
    fun `the same name in onclick is refused`() =
        testApplication {
            application { live() }

            val report = refusal("onclick", """{"run":{"onclick":{"name":"x'); steal(); ('"}}}""")

            assertTrue(report.contains("onclick"), report)
        }

    @Test
    fun `trusted writes a colour from the list unchanged and refuses one that is not`() =
        testApplication {
            application { live() }

            val kept = report("trusted", run("trusted", """{"run":{"trusted":{"color":"teal"}}}""").bodyAsText())
            assertTrue(kept.contains("""<p style="color: teal">Merigall holds the wall</p>"""), kept)

            val hostile = refusal("trusted", """{"run":{"trusted":{"color":"red\"><script>x()</script>"}}}""")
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
    fun `the recording folds the frames under rendered elements, and shows the others open`() {
        val wire =
            RUNNABLES.associate { runnable ->
                val recorded = runBlocking { recordedEvents(runnable) }.first() as PatchElements
                val elements = checkNotNull(recorded.elements)
                runnable.id to
                    when {
                        elements.contains(FOLDED) -> "folded"
                        elements.contains(OPEN) -> "open"
                        else -> "none"
                    }
            }

        assertEquals(
            mapOf(
                "feed" to "folded",
                "escape" to "folded",
                "trusted" to "folded",
                "onclick" to "none",
                "signals" to "open",
                "redirect" to "open",
                "modes" to "open",
            ),
            wire,
        )
    }

    @Test
    fun `a run answers with the frames open`() =
        testApplication {
            application { live() }

            for (runnable in RUNNABLES) {
                val report = report(runnable.id, run(runnable.id, "{}").bodyAsText())
                // onclick's default is the hostile name, which is refused, and a refusal has no frames.
                val expected = if (runnable.id == "onclick") "runnable__refused" else OPEN
                assertTrue(report.contains(expected), "${runnable.id}: $report")
            }
        }

    @Test
    fun `a frame is shown without the blank line that ends it`() =
        testApplication {
            application { live() }

            val report = report("feed", run("feed", "{}").bodyAsText())

            assertTrue(report.contains("<pre class=\"wire__frame\">event: datastar-patch-elements"), report)
            assertFalse(report.contains("\n</pre>"), report)
        }

    @Test
    fun `redirect quotes a path and refuses javascript`() =
        testApplication {
            application { live() }

            val kept = report("redirect", run("redirect", """{"run":{"redirect":{"url":"/quests/7"}}}""").bodyAsText())
            assertTrue(kept.contains("/quests/7"), kept)

            refusal("redirect", """{"run":{"redirect":{"url":"javascript:alert(1)"}}}""")
        }

    @Test
    fun `each of the eight modes is sent on for the browser to apply, under a label naming it`() =
        testApplication {
            application { live() }

            for (mode in listOf("outer", "inner", "replace", "prepend", "append", "before", "after", "remove")) {
                val body = run("modes", """{"run":{"modes":{"mode":"$mode"}}}""").bodyAsText()
                val report = report("modes", body)
                assertTrue(report.contains("""id="stone""""), report)
                assertTrue(report.contains("After <code>mode $mode</code>"), report)

                // Outer is the default, and the encoder leaves a default mode off the wire.
                val frames = body.split("\n\n").filter { it.startsWith("event:") }
                assertEquals(2, frames.size, body)
                assertTrue(frames[1].contains("data: selector #stone"), frames[1])
                assertEquals(mode != "outer", frames[1].contains("data: mode $mode"), frames[1])
            }
        }

    @Test
    fun `a mode that is not one of the eight is refused and nothing is applied`() =
        testApplication {
            application { live() }

            val body = run("modes", """{"run":{"modes":{"mode":"<i>sideways</i>"}}}""").bodyAsText()

            assertEquals(1, body.split("\n\n").count { it.startsWith("event:") }, body)
            assertTrue(report("modes", body).contains("runnable__refused"), body)
            assertFalse(body.contains("<i>"), body)
        }

    @Test
    fun `a value too long for the box is refused before the example runs`() =
        testApplication {
            application { live() }

            val long = "M".repeat(RUN_VALUE_MAX + 1)
            val report = refusal("escape", """{"run":{"escape":{"name":"$long"}}}""")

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
    fun `the recording is what the route sends for the defaults, but for the frames being open`() =
        testApplication {
            application { live() }

            for (runnable in RUNNABLES) {
                val report = report(runnable.id, run(runnable.id, "{}").bodyAsText())
                val recorded = runBlocking { recordedEvents(runnable) }.first() as PatchElements
                assertEquals(recorded.elements!!.replace(FOLDED, OPEN), report.replace(FOLDED, OPEN), runnable.id)
            }
        }

    @Test
    fun `each input is named and defaulted by the example's own class`() {
        val feed = RUNNABLES.single { it.id == "feed" }.inputs

        assertEquals(listOf("text", "heads"), feed.map { it.name })
        assertEquals(listOf<Any>(FeedRun().text, FeedRun().heads), feed.map { it.default })
        assertEquals(0..HEADS_MAX, feed[1].range)
    }
}
