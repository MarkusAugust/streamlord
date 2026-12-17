package io.github.markusaugust.streamlord.demo

import io.github.markusaugust.streamlord.core.JsonParseException
import io.github.markusaugust.streamlord.core.SignalsDecodeException
import io.github.markusaugust.streamlord.core.SignalsMediaTypeException
import io.github.markusaugust.streamlord.core.SignalsTooLargeException
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.protocol.SseEncoder
import io.github.markusaugust.streamlord.html.elements
import io.github.markusaugust.streamlord.html.patchElements
import io.github.markusaugust.streamlord.json.kotlinx.KotlinxSignalsCodec
import io.github.markusaugust.streamlord.ktor.CspNoncePlugin
import io.github.markusaugust.streamlord.ktor.StreamlordPlugin
import io.github.markusaugust.streamlord.ktor.cspNonce
import io.github.markusaugust.streamlord.ktor.readSignalsOr
import io.github.markusaugust.streamlord.ktor.respondDatastar
import io.github.markusaugust.streamlord.ktor.respondElements
import io.github.markusaugust.streamlord.ktor.respondSignals
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.EntityTagVersion
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.cio.CIO
import io.ktor.server.engine.defaultExceptionStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.asFlow
import kotlinx.serialization.Serializable
import java.io.IOException
import kotlin.reflect.typeOf

/**
 * The signals the search field sends back.
 *
 * `data-bind:query` on the input is the whole of the client side: the browser keeps the value
 * in a signal, ships the store with the request, and this class is the other end of it.
 *
 * Its serializer is named where the codec is installed below, which is what lets this service be
 * a native image at all. Nothing else about the class is unusual.
 */
@Serializable
public data class SearchSignals(
    val query: String = "",
    /**
     * Whether the caller has somewhere to show the frames.
     *
     * Only the live page has. The search in the masthead is on twenty-two other pages with no
     * `#wire` element, and a patch aimed at a selector that matches nothing is a warning in the
     * reader's console on every keystroke. The page says what it can display; the server does
     * not guess.
     */
    val wire: Boolean = false,
)

/** Where the documentation is served from. Not configuration: it is our own site. */
private val DOCS_HOSTS = listOf("streamlord.sobernetics.no", "streamlord-docs.netlify.app", "localhost:4321")

/**
 * Which build is answering, baked into the image by the Dockerfile.
 *
 * `/health` returns it rather than "ok", so a caller can tell this deployment from the one it
 * replaced. That distinction is the whole reason it exists: the deploy step asks Railway to
 * redeploy and returns as soon as the request is accepted, while the previous container keeps
 * serving for another half minute. A health check that only looks for 200 passes against it, and
 * CI went green on a deployment that never started. Comparing this against the commit that was
 * pushed is what makes the check about the new image instead of about the endpoint.
 */
private val BUILD: String = System.getenv("BUILD_SHA") ?: "dev"

/** The caching demo's visitors, one ledger each; see Orders.kt. */
internal val ledgers = Ledgers()

/** A table request as the wire panel shows it: the request line, and the tag the browser sent. */
private fun asked(
    uri: String,
    ifNoneMatch: String?,
): String = "GET $uri" + (ifNoneMatch?.let { "\nIf-None-Match: $it" } ?: "")

/**
 * streamlord-live: the service the documentation talks to.
 *
 * CIO rather than Netty, because it is pure Kotlin and goes through a GraalVM native image
 * without reflection configuration worth the name. Nothing here is clever; the point is that
 * every search on the site is a real `readSignals` and a real `patch-elements`, so the pages
 * run the library instead of describing it.
 */
public fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(CIO, port = port, host = "0.0.0.0", module = Application::live).start(wait = true)
}

/**
 * Every signals class this service reads, named rather than looked up.
 *
 * One entry per type that reaches `readSignals`, and `requireNamedSerializers` so that one not here
 * fails on the JVM with its own name instead of in the native image on the first request that
 * carries it. That is not hypothetical: three of these four were missing after the demos were
 * written, the JVM resolved them reflectively without a word, and CI caught it only when it
 * started the image and called it.
 *
 * SignalsTest walks this map, so adding a route with a new signals class and forgetting this
 * line fails a test here rather than a container there.
 */
internal val SIGNALS: KotlinxSignalsCodec =
    KotlinxSignalsCodec(
        serializers =
            mapOf(
                typeOf<SearchSignals>() to SearchSignals.serializer(),
                typeOf<CounterSignals>() to CounterSignals.serializer(),
                typeOf<MusterSignals>() to MusterSignals.serializer(),
                typeOf<ModeSignals>() to ModeSignals.serializer(),
                typeOf<FeedSignals>() to FeedSignals.serializer(),
                typeOf<JudgeSignals>() to JudgeSignals.serializer(),
                typeOf<AssertSignals>() to AssertSignals.serializer(),
                typeOf<OrdersSignals>() to OrdersSignals.serializer(),
                typeOf<TableSignals>() to TableSignals.serializer(),
                typeOf<RunSignals>() to RunSignals.serializer(),
            ),
        requireNamedSerializers = true,
    )

public fun Application.live() {
    val index = SearchIndex.load()

    /*
     * The serializer, named rather than looked up.
     *
     * KotlinxSignalsCodec() on its own answers a KType by reading the class, which a native image
     * drops because none of it is in the bytecode; the first search then fails with "Unresolved
     * class: class SearchSignals (kind = CLASS)" on a service that started and answered /health.
     * SearchSignals.serializer() is generated at compile time, so the image can see it. The
     * alternative is a reflect-config.json naming the class, its Companion and its ${'$'}serializer.
     */
    install(StreamlordPlugin) {
        codec = SIGNALS
        // The largest store any page here sends is the judge's, a 1 KiB paste and a few flags.
        // Four times that: bytes of a body, of which no more than one past it is read, and
        // characters of the signals a GET carries in its URL.
        maxSignalsSize = 4096
    }

    /*
     * The documentation is served from another origin, so the browser asks first.
     *
     * `Datastar-Request` is the one that is easy to miss: the client sets it on every call and it
     * is not on the CORS safelist, so a GET is preflighted as a POST is. Leave it out and each
     * preflight is refused with a 403 the page never sees: the search field shows nothing, the
     * console names the CORS policy, and the client asks ten more times before it gives up.
     */
    install(CORS) {
        /*
         * The documentation's own origin is a constant, so it is a default rather than an
         * environment variable somebody has to remember. ALLOWED_HOST adds one for a preview or
         * a fork.
         *
         * localhost stays allowed in production on purpose: developing the pages against the
         * deployed service is useful, and this endpoint serves a search index with no
         * credentials, no cookies and nothing to steal.
         */
        for (host in DOCS_HOSTS + listOfNotNull(System.getenv("ALLOWED_HOST"))) {
            allowHost(host, schemes = listOf("http", "https"))
        }

        allowHeader("Datastar-Request")
        allowHeader(HttpHeaders.ContentType)
        // Sent when a stream whose events carry an id reconnects, and refused then without this.
        allowHeader("last-event-id")

        // Ktor lets the browser keep a preflight for a day by default. It is kept by URL, and a
        // GET carries its signals there, so each new search is still two round trips.
    }

    /*
     * The four handlers the security page prescribes, and the catch-all under them. Without
     * them Ktor answers an unhandled exception with its message as the body, and a decode
     * message names the type it could not read into; a message from this service's own code
     * could quote a paste. Every body here is a fixed text.
     *
     * The catch-all answers Ktor's own exceptions with Ktor's own status, so a request with
     * `%ZZ` in its path or its query is the 400 it would be without StatusPages, and not a 500.
     * A reader who leaves a stream is an IOException from the write; there is nobody to answer,
     * and nothing of this service's went wrong. Cancellation is the engine's and is thrown on.
     *
     * What is left is logged by the class of what was caught, and nothing from the request,
     * which the reader shaped. The service has no logging backend, so none of it is written
     * until one is added; the calls are here for that day.
     */
    install(StatusPages) {
        exception<SignalsTooLargeException> { call, _ ->
            call.respondText("Signals too large", status = HttpStatusCode.PayloadTooLarge)
        }
        exception<JsonParseException> { call, _ ->
            call.respondText("Signals are not JSON", status = HttpStatusCode.BadRequest)
        }
        exception<SignalsDecodeException> { call, _ ->
            call.respondText("Signals could not be read", status = HttpStatusCode.BadRequest)
        }
        exception<SignalsMediaTypeException> { call, _ ->
            call.respondText("Signals must be sent as application/json", status = HttpStatusCode.UnsupportedMediaType)
        }
        exception<Throwable> { call, cause ->
            when (cause) {
                is CancellationException -> {
                    throw cause
                }

                is IOException -> {
                    call.application.log.debug("A reader left: {}", cause::class.simpleName)
                }

                else -> {
                    val status = defaultExceptionStatusCode(cause)
                    if (status != null) {
                        call.respondText(status.description, status = status)
                    } else {
                        call.application.log.error("Unhandled: {}", cause::class.simpleName)
                        call.respondText("Something went wrong", status = HttpStatusCode.InternalServerError)
                    }
                }
            }
        }
    }

    routing {
        get("/health") { call.respondText(BUILD) }

        /*
         * The one route that serves a document, and so the only one that wants a nonce. The
         * plugin is route-scoped, so the stream endpoints below are not asked to generate one
         * and carry no policy header; a header on a response the browser fetches rather than
         * navigates to governs nothing anyway.
         *
         * The policy is this service's, not the SDK's: jsdelivr serves the client, one style
         * element is on the page, and the stream is same-origin. Csp.kt spells out why each
         * source is there.
         */
        route("/csp") {
            install(CspNoncePlugin) { policy = ::policy }

            get {
                call.respondText(cspPage(call.cspNonce), ContentType.Text.Html)
            }
        }

        // POST, because this is the demo where the request carries the data rather than asks
        // for something, and so exercises the half of readSignals that reads the body.
        post("/muster") {
            val signals = call.readSignalsOr(MusterSignals())
            call.respondDatastar(validationEvents(signals).withFrames(signals.wire).asFlow())
        }

        // The eight patch modes, one press at a time. The mode rides in the signals like every
        // other piece of state on these pages.
        get("/modes") {
            val signals = call.readSignalsOr(ModeSignals())
            call.respondDatastar(modeEvents(signals).withFrames(signals.wire).asFlow())
        }

        // One connection held open for twelve seconds. Counter.kt builds the Flow and the
        // adapter drains it whole, which is the API this demo exists to show.
        get("/counter") {
            call.respondDatastar(counterEvents(call.readSignalsOr(CounterSignals())))
        }

        // The front page's code example, run: one li onto #feed and the count patched back.
        get("/feed") {
            val signals = call.readSignalsOr(FeedSignals())
            call.respondDatastar(feedEvents(signals).asFlow())
        }

        // The panel as it arrived: the list and the frames emptied, the count back at 13.
        get("/feed/reset") {
            call.respondDatastar(resetEvents().asFlow())
        }

        // A fresh feed from 13, read back by streamlord-test and held to the two assertions the
        // test panel shows. `broken` makes the second expect 99, so the reader sees a failure.
        post("/assert") {
            call.respondDatastar(assertEvents(call.readSignalsOr(AssertSignals())).asFlow())
        }

        /*
         * The editors' check, as a route. The paste is read, judged and answered, and that is
         * all: it is not logged and not kept. A body past the plugin's limit is caught here so
         * that the reader gets a verdict rather than the 413 the page would never show. The
         * page that calls this declares `data-signals` before `data-on-signal-patch` on the
         * same element; the other order posts once on load.
         */
        post("/judge") {
            val events =
                try {
                    judgeEvents(call.readSignalsOr(JudgeSignals()), call.application.log)
                } catch (_: SignalsTooLargeException) {
                    tooLargeEvents()
                }
            call.respondDatastar(events.asFlow())
        }

        /*
         * The caching page, run. The table is one text/html answer with an ETag, built the way
         * the page shows it, so a press the browser already holds the answer to costs a 304 and
         * no build. The log beside it is a stream, the other kind of answer, which no cache keeps.
         * The visitor's id is in the table's path; the page and the sort are the only signals the
         * table is sent, so each page in each sort is a URL of its own, the browser's cache key.
         */
        get("/orders/log") {
            val signals = call.readSignalsOr(OrdersSignals())
            call.respondDatastar(orderLog(ledgers.open(signals.visitor), signals.wire))
        }

        // Only the log makes a ledger: an id the service does not hold is told so, and makes none.
        get("/orders/{visitor}") {
            val ledger = ledgers.find(call.parameters["visitor"])
            if (ledger == null) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondElements(elements { forgotten() })
                return@get
            }
            val signals = call.readSignalsOr(TableSignals())
            val page = signals.page.toIntOrNull()?.coerceIn(1, ORDER_PAGES) ?: 1
            val sort = sortOf(signals.sort)
            val answer =
                ledger.answer(page, sort, asked(call.request.uri, call.request.headers[HttpHeaders.IfNoneMatch])) { etag ->
                    // A header Ktor cannot parse, "a b" or a tag with ;q= after it, is no match.
                    runCatching { EntityTagVersion(etag).check(call.request.headers).statusCode.value }
                        .getOrDefault(HttpStatusCode.OK.value)
                }
            call.response.header(HttpHeaders.CacheControl, ORDERS_CACHE_CONTROL)
            call.response.header(HttpHeaders.ETag, answer.etag)
            if (answer.body == null) {
                call.respond(HttpStatusCode.fromValue(answer.status))
            } else {
                call.respondElements(answer.body)
            }
        }

        post("/orders/{visitor}/change") {
            val ledger = ledgers.find(call.parameters["visitor"])
            if (ledger == null) {
                call.respondElements(elements { forgotten() })
                return@post
            }
            ledger.change("POST ${call.request.uri}")
            call.respondSignals("{}")
        }

        /*
         * The Run buttons on the reference pages: a fixed example by id, run with the values the
         * reader chose, and its report patched into the page. Runnable.kt holds the examples.
         */
        post("/run/{id}") {
            val runnable = RUNNABLES.firstOrNull { it.id == call.parameters["id"] }
            if (runnable == null) {
                call.respondText("No such example", status = HttpStatusCode.NotFound)
                return@post
            }
            call.respondDatastar(runnable.answer(call.readSignalsOr(RunSignals()).run[runnable.id]).asFlow())
        }

        get("/search") {
            val signals = call.readSignalsOr(SearchSignals())
            val hits = index.search(signals.query)

            /*
             * Built before the response opens, so the wire panel can encode the same event
             * objects that go out: what it shows is the frame, not a description of it.
             *
             * Out here `patchElements` is the function that returns an event. Inside the block
             * the same name is streamlord-kotlinx-html's extension on the stream, which sends and returns Unit.
             */
            val results =
                patchElements(selector = "#results", mode = ElementPatchMode.INNER) {
                    results(hits, signals.query)
                }
            val totals = PatchSignals("""{"total": ${hits.size}}""")
            val wire =
                if (!signals.wire) {
                    null
                } else {
                    patchElements(selector = "#wire", mode = ElementPatchMode.INNER) {
                        frames(listOf(results, totals).map { SseEncoder.encode(it) })
                    }
                }

            call.respondDatastar {
                send(results)
                send(totals)
                wire?.let { send(it) }
            }
        }
    }
}
