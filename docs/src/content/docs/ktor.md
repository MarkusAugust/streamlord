---
title: "Ktor"
description: "respondDatastar, readSignals, and the plugin that wires them together."
---

> *That it flows when I say flow. That it stops when I say stop.*
>
> Gorvek of Bonereach

Nothing needs installing to answer a request or read its signals. Without `StreamlordPlugin`,
`respondDatastar`, `readSignals` and the rest run on `Streamlord.Default`, and reading signals by
name needs no codec. Install the plugin to read signals into a data class or send one as signals,
which takes a codec, or to change a default: the signals size
limit, the heartbeat, compression, the JSON content-type check or the markup check.

Ktor is the Sword. The adapter is two plugins and a set of extension functions on
`ApplicationCall`: four that answer (`respondDatastar`, `respondElements`, `respondSignals`,
`respondScript`), three that read (`readSignals`, `readSignalsOr`, `readSignalsJson`),
`asIncomingRequest`, which wraps the call for the core, several of them with overloads, and three properties, `streamlord`,
`isDatastarRequest` and `cspNonce`. They are listed with their signatures in [SDK calls](/sdk-calls/).
It brings no Ktor version of its own: Ktor is `compileOnly`, so you stay on whatever you had, from
Ktor 3.0 on.

## The plugin

```kotlin sample=ktor-application
install(StreamlordPlugin) {
    codec = KotlinxSignalsCodec()
}
```

`StreamlordPlugin` is where the configured `Streamlord` instance lives, and every call reads it from
the `call`. The codec is optional: without one, the built-in codec handles maps and raw JSON, and
you read signals by name rather than into a data class. Its other options are explained where they
matter:

- `heartbeat` writes a keep-alive comment on every stream that has been silent that long, 30
  seconds unless you set it, or per stream with the `heartbeat` parameter of `respondDatastar`: [Streams in production](/operations/#heartbeats).
- `compress`, which gzips every stream whose request takes it: [Streams in production](/operations/#compression).
- `requireJsonContentType`, on unless you set it to `false`, which refuses signals in a body not
  declared `application/json`: [Security checklist](/security/#forms-from-other-sites).
- `maxSignalsSize`, the most a request may send in signals, 1 MiB unless you set it:
  [Signals](/signals/#the-size-limit).

Two things are not options of this plugin. `CspNoncePlugin` is a second plugin, independent of this
one and off unless you install it; it owns the Content Security Policy nonce and gives `call.cspNonce`
its value, and it is on [Security checklist](/security/#csp). `authorisation` is a parameter of
`respondDatastar`, for a stream that should be asked again whether it may still run; it is on
[Streams in production](/operations/#asking-again-while-the-stream-runs).

A page served from another origin does nothing when clicked until Ktor's CORS plugin allows the
`Datastar-Request` header; see [Security checklist](/security/#a-page-on-another-origin).

## One-shot streams

A one-shot stream opens the response, runs your block, and closes when the block returns. This is the
shape most endpoints take. It is a stream in the protocol sense, a `text/event-stream` response
that can carry many events, but it lives for milliseconds.

```kotlin sample=ktor-routing
post("/search") {
    val signals = call.readSignalsOr(SearchSignals())
    val hits = repository.search(signals.query)

    call.respondDatastar {
        patchElements(selector = "#results", mode = ElementPatchMode.INNER) {
            ul(classes = "results") {
                hits.forEach { hit -> li { a(href = hit.url) { +hit.title } } }
            }
        }
        patchSignals("total" to hits.size)
    }
}
```

Read the signals and set a session or a cookie before `respondDatastar`, as the example does. Once
`respondDatastar` starts, the `200` and its headers are fixed, so a `SignalsTooLargeException` thrown inside
the block can no longer become a `413`, and a session set there throws `TooLateSessionSetException`.

### Events you already hold

Build events before the response opens, as you read signals there. One that cannot be built, such
as a `PatchSignals` whose text is no JSON, throws `DatastarEventValidationException`. Before
`respondDatastar` that is an exception `StatusPages` can answer with a status; inside the block the
reader gets a `200` and a stream cut short, and Datastar's client asks again, up to ten more times
over about three minutes, and each one runs your handler again.

```kotlin sample=declarations
fun searchEvents(hits: List<Hit>): List<DatastarEvent> =
    listOf(
        patchElements(selector = "#results", mode = ElementPatchMode.INNER) {
            ul(classes = "results") {
                hits.forEach { hit -> li { a(href = hit.url) { +hit.title } } }
            }
        },
        PatchSignals(JsonWriter.write(mapOf("total" to hits.size))),
    )
```

```kotlin sample=ktor-routing
post("/search") {
    val signals = call.readSignalsOr(SearchSignals())
    val events = searchEvents(repository.search(signals.query))

    call.respondDatastar { events.forEach { send(it) } }
}
```

`send` writes one event you hold, and `call.respondDatastar(events.asFlow())` puts the same bytes
on the wire. A function that returns its events needs no server to test; see
[Testing](/testing-other-setups/#a-function-that-returns-its-events). Outside a stream, `PatchSignals` takes
its JSON as text, and `JsonWriter.write` from `core.json` writes that text from a map, escaping
every string in it. With `guardElements` on, the check that refuses unsafe markup ([the guard](/why-values-are-refused/#the-guard)) reads an event as it is sent, so a held one
it refuses still fails with the stream open. Pass it through `call.streamlord.guard(event)` first
where that failure is to be a status too.

## When the block fails

A block that throws ends the stream: the events it sent go out, and the connection is then cut,
which Datastar's client retries. Catch what you can inside the block and send the page what it
should show. A body of your own, a `respondBytesWriter` among them, is best ended the same way:

```kotlin sample=ktor-routing
get("/muster") {
    call.respondBytesWriter(ContentType.Text.Plain) {
        try {
            for (rider in listOf("Gorvek", "Hask", "Brann")) {
                check(rider != "Hask") { "$rider did not answer" }
                writeStringUtf8("$rider rides\n")
            }
        } catch (e: IllegalStateException) {
            // Ended here, the engine finishes the response itself.
            writeStringUtf8("The muster broke off: ${e.message}\n")
        }
    }
}
```

How each engine ends a failed response, and what Streamlord does to cut the connection, is in
[Ktor, in depth](/ktor-in-depth/#how-a-failed-stream-ends). On Netty, keep the heartbeat on, or
write within ten seconds of the open.

## Long-lived streams

Hand `respondDatastar` a `Flow` instead of a block, and the response stays open for as long as the
flow produces. It ends when the flow ends. One mutex per stream means concurrent coroutines writing
to the same stream never interleave their events. When the client leaves first, see
[below](#when-the-client-leaves): Ktor does not stop it on its own.

```kotlin sample=ktor-routing
get("/counter") {
    call.respondDatastar(
        ticks.map { n -> patchElements { span { id = "counter"; +"$n" } } },
    )
}
```

## When the client leaves

Ktor does not cancel a handler because its client has gone. A stream that keeps writing ends when
a write fails, a few writes after the client left, and the heartbeat, on by default, makes a
stream that waits write too. Install Ktor's `HttpRequestLifecycle`, which came in Ktor 3.4, on the
route, and the handler is cancelled the moment the connection closes:

```kotlin sample=ktor-routing
route("/counter") {
    install(HttpRequestLifecycle) { cancelCallOnClose = true }
    get {
        call.respondDatastar(
            ticks.map { n -> patchElements { span { id = "counter"; +"$n" } } },
        )
    }
}
```

Either way the end arrives as an exception in your coroutine, so a `flow { }` or a block with a
`finally` cleans up the way you would expect. The plugin works on CIO and Netty, does nothing under
`testApplication`, and belongs on the routes that stream, not on the whole application. The CIO
edge cases are in [the depth page](/ktor-in-depth/#when-the-client-leaves-in-detail).

## No stream at all

Sometimes you want one HTML body, patched by the client, with no SSE framing:

```kotlin sample=ktor-routing
get("/panel") {
    call.respondElements(elements { div { id = "panel"; +"Quiet." } })
}
```

Datastar reads a plain `text/html` response as a patch. It costs one round trip and no streaming
machinery, and it is the answer the browser can cache: [Cache a one-off answer](/caching/). Signals in
such an answer go in its HTML, as [Read and write signals](/signals/#signals-in-a-plain-answer) shows.

## Reading signals

`readSignals` knows where the protocol put them, the query for `GET` and `DELETE`, the body for the
rest:

```kotlin sample=ktor-routing
get("/page") {
    val signals = call.readSignals()
    val query = signals.string("search") ?: ""
    val page = signals.int("page") ?: 1
}
```

`Signals` is dependency-free: `string`, `int`, `long`, `double`, `decimal`, `boolean`, `obj`, `array`,
`has`, and `path` for reaching into nested objects. With a codec configured,
`call.readSignals<T>()` gives you a data class and `call.readSignalsOr(default)` one without the null
check; the reading calls are in [SDK calls](/sdk-calls/#on-a-request).

## What this page does not cover

Error handling is yours. Map `SignalsTooLargeException` to `413`, `JsonParseException` and
`SignalsDecodeException` to `400`, and `SignalsMediaTypeException` to `415` in a `StatusPages`
block; [Security checklist](/security/#bounded-input) has the block. Authentication, rate limiting
and tracing are Ktor's, unchanged; Streamlord adds no interceptors and has no opinion about them.
