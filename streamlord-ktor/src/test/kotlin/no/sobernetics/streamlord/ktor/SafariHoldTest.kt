package no.sobernetics.streamlord.ktor

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import no.sobernetics.streamlord.wire.LOOPBACK
import org.junit.jupiter.api.Assumptions.abort
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The trailing comment in real Safari, driven by safaridriver: the only proof that it releases what
 * Safari 26.4 to 27.2 holds back (WebKit bug 322545). Run by hand, on a Mac whose Safari has the bug,
 * with Safari's Allow Remote Automation on, and without touching Safari while it runs:
 *
 * ```sh
 * STREAMLORD_SAFARI=1 ./gradlew :streamlord-ktor:test --tests '*SafariHoldTest*' --rerun -i
 * ```
 *
 * Each run opens a fresh stream on a page that Datastar reads it into. The page asks for a run; the
 * server sends a script that keeps the page busy for a while, then two patches 20 ms apart, so both
 * arrive while the page is busy. When it is free again, the first answers the read Datastar has
 * waiting, and the second, the one that is measured, arrives before Datastar has asked for the next:
 * Safari keeps it until a further piece arrives. Then the server is silent. The time is the page's
 * own, from asking to seeing the patch in the DOM. Without the trailing comment the patch waits for a
 * piece that never comes; with it, it lands a moment after the page is free. One patch alone, or two
 * on a page that is not busy, Safari lets through; and a Safari without the bug holds nothing back,
 * so the test then says it cannot judge rather than pass.
 */
class SafariHoldTest {
    private val runs = 12
    private val held = 5.seconds

    private class Arm(
        val name: String,
        val trailing: Boolean,
        val busyMs: Int,
    )

    /** A server whose streams have the trailing comment on or off, and the queue of runs it answers. */
    private fun module(
        trailing: Boolean,
        goes: Channel<Int>,
    ): Application.() -> Unit =
        {
            install(StreamlordPlugin) {
                heartbeat = null
                trailingComment = if (trailing) 150.milliseconds else null
            }
            routing {
                get("/page") {
                    val busy = call.request.queryParameters["busy"]!!.toInt()
                    call.respondText(page(busy), ContentType.Text.Html)
                }
                get("/go") {
                    goes.send(call.request.queryParameters["seq"]!!.toInt())
                    call.respond(HttpStatusCode.NoContent)
                }
                get("/feed") {
                    val busy = call.request.queryParameters["busy"]!!.toInt()
                    call.respondDatastar {
                        patchElements("""<div id="ready" data-ready="1"></div>""")
                        val seq = goes.receive()
                        executeScript("const end = performance.now() + $busy; while (performance.now() < end) {}")
                        delay(20)
                        patchElements("""<div id="first" data-seq="$seq">${"y".repeat(3_000)}</div>""")
                        delay(20)
                        patchElements("""<div id="probe" data-seq="$seq">${"x".repeat(3_000)}</div>""")
                        awaitCancellation()
                    }
                }
            }
        }

    // One run per page: ask once the stream is open, and note when the patch lands, or that it did not.
    private fun page(busy: Int): String =
        """
        <!doctype html>
        <html><head><meta charset="utf-8">
        <script type="module" src="https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js"></script>
        </head><body>
        <div data-init="@get('/feed?busy=$busy')"></div>
        <div id="ready" data-ready="0"></div>
        <div id="first" data-seq="0"></div>
        <div id="probe" data-seq="0"></div>
        <script>
          const seq = 1;
          let t0 = 0;
          new MutationObserver(() => {
            const probe = document.getElementById('probe');
            if (t0 && probe && probe.dataset.seq === String(seq) && !window.result) {
              window.result = 'applied ' + (performance.now() - t0).toFixed(0);
            }
            const ready = document.getElementById('ready');
            if (!t0 && ready && ready.dataset.ready === '1') {
              t0 = performance.now();
              fetch('/go?seq=' + seq);
              setTimeout(() => { if (!window.result) window.result = 'held'; }, ${held.inWholeMilliseconds});
            }
          }).observe(document.body, { subtree: true, childList: true, attributes: true });
        </script>
        </body></html>
        """.trimIndent()

    /** The W3C WebDriver protocol over safaridriver, as little of it as this needs. */
    private class Safari(
        port: Int,
    ) : AutoCloseable {
        private val base = "http://127.0.0.1:$port"
        private val http = HttpClient.newHttpClient()
        private val process = ProcessBuilder("safaridriver", "-p", "$port").redirectErrorStream(true).start()
        val session: String
        val version: String

        init {
            try {
                // Ready once its status answers; one session then, since a second is refused while the first pairs.
                val started = TimeSource.Monotonic.markNow()
                while (runCatching { get("/status") }.getOrNull()?.contains("\"ready\":true") != true) {
                    check(started.elapsedNow() < 10.seconds) { "safaridriver did not start" }
                    Thread.sleep(200)
                }
                val answer = post("/session", """{"capabilities":{"alwaysMatch":{"browserName":"safari"}}}""")
                session = checkNotNull(Regex(""""sessionId":"([^"]+)"""").find(answer)) { answer }.groupValues[1]
                version = Regex(""""browserVersion":"([^"]+)"""").find(answer)?.groupValues?.get(1) ?: "unknown"
            } catch (e: Throwable) {
                process.destroy()
                throw e
            }
        }

        private fun get(path: String): String =
            http.send(HttpRequest.newBuilder(URI("$base$path")).GET().build(), HttpResponse.BodyHandlers.ofString()).body()

        private fun post(
            path: String,
            body: String,
        ): String =
            http
                .send(
                    HttpRequest
                        .newBuilder(URI("$base$path"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                ).body()

        fun open(url: String) {
            post("/session/$session/url", """{"url":"$url"}""")
        }

        /** What the page noted, once it has. */
        fun result(): String {
            val started = TimeSource.Monotonic.markNow()
            while (started.elapsedNow() < 15.seconds) {
                val answer = post("/session/$session/execute/sync", """{"script":"return window.result || null","args":[]}""")
                Regex(""""value":"([^"]+)"""").find(answer)?.let { return it.groupValues[1] }
                Thread.sleep(100)
            }
            return "no answer"
        }

        override fun close() {
            runCatching {
                http.send(HttpRequest.newBuilder(URI("$base/session/$session")).DELETE().build(), HttpResponse.BodyHandlers.discarding())
            }
            process.destroy()
        }
    }

    @Test
    fun `in real Safari the trailing comment lets go of a patch that arrived while the page was busy`() {
        assumeTrue(System.getenv("STREAMLORD_SAFARI") == "1", "set STREAMLORD_SAFARI=1 to drive real Safari")
        val off = Channel<Int>(Channel.UNLIMITED)
        val on = Channel<Int>(Channel.UNLIMITED)
        val arms = listOf(Arm("off", false, 80), Arm("on", true, 80), Arm("on, page busy 300 ms", true, 300))
        val results = arms.associate { it.name to mutableListOf<String>() }
        serving(CIO, module(trailing = false, off)) { offPort ->
            serving(CIO, module(trailing = true, on)) { onPort ->
                Safari(ServerSocket(0).use { it.localPort }).use { safari ->
                    println("Safari ${safari.version}")
                    repeat(runs) { run ->
                        for (arm in arms) {
                            val port = if (arm.trailing) onPort else offPort
                            safari.open("http://$LOOPBACK:$port/page?busy=${arm.busyMs}&run=$run")
                            results.getValue(arm.name) += safari.result()
                        }
                    }
                }
            }
        }
        for ((name, got) in results) println("$name: $got")

        fun applied(
            name: String,
            within: Int,
        ) = results.getValue(name).count { it.startsWith("applied ") && it.removePrefix("applied ").toInt() <= within }

        val heldOff = results.getValue("off").count { it == "held" }
        if (heldOff <
            runs * 3 / 4
        ) {
            abort<Unit>("this Safari held back $heldOff of $runs without the comment, so it may have the fix: cannot judge")
        }
        assertTrue(applied("on", 600) == runs, "with the comment, not every patch landed within 600 ms: $results")
        assertTrue(
            applied("on, page busy 300 ms", 1_500) == runs,
            "with the comment and a page busy 300 ms, not every patch landed within 1.5 s: $results",
        )
    }
}
