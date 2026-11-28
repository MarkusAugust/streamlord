---
title: "Ktor"
description: "respondDatastar, readSignals, and the plugin that wires them together."
lengthException: "shortened in a later step"
---

> *That it flows when I say flow. That it stops when I say stop.*
>
> Gorvek of Bonereach

Ktor is the Sword. The adapter is two plugins and a set of extension functions on
`ApplicationCall`: four that answer (`respondDatastar`, `respondElements`, `respondSignals`,
`respondScript`), four that read (`readSignals`, `readSignalsOr`, `readSignalsJson`,
`asIncomingRequest`), several of them with overloads, and three properties, `streamlord`,
`isDatastarRequest` and `cspNonce`. It brings no Ktor version of its own. Ktor is `compileOnly`, so
you stay on whatever you had, from Ktor 3.0 on.

The calls you make on a stream or a request are listed in [SDK calls](/sdk-calls/).

## The plugin

```kotlin sample=ktor-application
install(StreamlordPlugin) {
    codec = KotlinxSignalsCodec()
}
```

The plugin is where the configured `Streamlord` instance lives. Everything below reads it from
the call. The codec is optional: without one, the built-in codec handles maps and raw JSON
perfectly well, and you read signals by name rather than into a data class.

The second plugin is `CspNoncePlugin`, independent of this one and off unless you install it. It
owns the Content Security Policy nonce at both ends and gives `call.cspNonce` its value; it is on
[Security](/security/). `respondDatastar` also takes an `authorisation`, for a stream that should
be asked again whether it may still run, which is on [Operations](/operations/).

`heartbeat` in the plugin writes a keep-alive comment on every stream that has been silent that
long, 30 seconds unless you set it, for the proxies in between, unless the stream passes a
`heartbeat` of its own to `respondDatastar`; it is on [Operations](/operations/#heartbeats).
`compress` gzips every stream whose request takes it; it is on
[Operations](/operations/#compression). `requireJsonContentType`, on unless you set it to `false`,
refuses signals in a body not declared `application/json`; it is on
[Security](/security/#forms-from-other-sites). `maxSignalsSize` is the most a request may send in
signals, 1 MiB unless you set it; it is on [Signals](/signals/#the-size-limit).

A page served from another origin does nothing when clicked until Ktor's CORS plugin allows the
`Datastar-Request` header; see [Security](/security/#a-page-on-another-origin).

## One-shot streams

The response opens, your block runs, and the response closes when the block returns.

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

This is the shape most endpoints take. It is a stream in the protocol sense, a
`text/event-stream` response that can carry many frames, but it lives for milliseconds.

Read the signals and set a session or a cookie before `respondDatastar`, as the example does. The
`200` and its headers go out as the stream opens, so a `SignalsTooLargeException` thrown inside
the block can no longer become a `413`, and a session set there throws `TooLateSessionSetException`.

### Events you already hold

Events are best built before the response opens, as the signals are best read there. One that
cannot be built, a `PatchSignals` whose text is no JSON, throws `DatastarEventValidationException`.
Before `respondDatastar` that is an exception `StatusPages` can answer with a status, as it
answers the ones on [Security](/security/#bounded-input). Inside the block the stream is open: the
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

`send` writes one event you hold. `call.respondDatastar(events.asFlow())` puts the same bytes on
the wire. A function that returns its events needs no server to test; see
[Testing](/testing-other-setups/#a-function-that-returns-its-events).

`patchSignals("total" to hits.size)` belongs to the stream. Outside one, `PatchSignals` takes its
JSON as text, and `JsonWriter.write` from `core.json` writes that text from a map, escaping every
string in it.

With `guardElements` on, the guard reads an event as it is sent, so a held one it refuses still
fails with the stream open. Pass it through `call.streamlord.guard(event)` first where that
failure is to be a status too.

## When the block fails

A block that throws ends the stream: the frames it sent go out, and the connection is then cut,
which Datastar's client retries. Ktor offers a writer no way to wait for the engine to send what it
was given, and without one CIO dropped the last frames, or the whole response, and Netty often
ended a failed response as if it had finished. So a failure waits a moment for the engine, at most
a second for a reader who stopped reading, before it is thrown on. Over 200 failures on CIO and
on Netty, on a local socket, every frame arrived and every stream was cut; under heavy load that
is not a promise. Catch what you can inside the block and send the page what it should show.

CIO and Netty cut the connection themselves. Tomcat and Jetty end a failed response with its last
chunk, as if it had finished, and Datastar's client does not retry a stream that finished, so
Streamlord cuts the connection under them: Tomcat 10.1 and 11, Jetty 12 from Ktor 3.3 and Jetty 11
before it, over HTTP/1.1 and HTTP/2, where only the stream is reset. It reaches into the engine by
reflection to do it, since no API Ktor has does, and on Tomcat it waits until Ktor has completed the
request. Ktor's javax engine, `ktor-server-tomcat` on Tomcat 9, is cut the same way over HTTP/1.1. On
a Tomcat connector set to keep its facades (`discardFacades = false`) Streamlord cuts nothing. On
another engine, or if an engine's insides move,
nothing is cut either, and the stream ends as the engine ends it; catching the failure inside the
block is then the only way to tell the page.

On Ktor's servlet engine, jakarta or javax, which Tomcat runs and a WAR deploys, Streamlord also
holds the failure back until the engine's response writer is done: a failed stream ends its body as
if it had finished, which Ktor waits for its writer to take, and `respondDatastar` throws the
failure once the writer is done, whatever was thrown, a `CancellationException` included. The
frames get the same second as on any other engine; a writer still held by a reader who stopped
reading is then stopped. Should a later Ktor hide its writer, Streamlord waits for what the response
started instead, for as long as it runs, and stops none of it, as that may be the application's own.

With `discardFacades = false` Streamlord cuts nothing, so a failed stream ends there as if it had
finished, with its last chunk, and Datastar's client does not retry it. Leave the setting at its
default, or catch the failure inside the block and tell the page.

A body of your own, a `respondBytesWriter` among them, is best ended the same way: catch the failure
inside the writer and end the body normally, so the engine finishes the response itself:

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

On Netty, keep the heartbeat on, or write within ten seconds of the open: Netty sends no headers
before the first byte of the body, and closes a response that has written nothing for ten seconds,
with no headers at all, while the handler waits on. `heartbeat = null` there is for a stream that
writes at once.

## Long-lived streams

Hand `respondDatastar` a `Flow` instead of a block, and the response stays open for as long as
the flow produces. It ends when the flow ends. When the client leaves first, see
[below](#when-the-client-leaves): Ktor does not stop it on its own.

```kotlin sample=ktor-routing
get("/counter") {
    call.respondDatastar(
        ticks.map { n -> patchElements { span { id = "counter"; +"$n" } } },
    )
}
```

One mutex per stream means concurrent coroutines writing to the same stream never interleave
their frames.

## When the client leaves

Ktor does not cancel a handler because its client has gone. A stream that keeps writing ends
when a write fails with an `IOException`, which usually takes a few writes after the client left:
the first ones still land in the operating system's buffer. The heartbeat, on by default, makes a
stream that waits write too, so it ends a few heartbeats after the client left. With the heartbeat
off, a stream that waits for an event that has not happened yet waits on with nobody listening.

Install Ktor's `HttpRequestLifecycle`, which came in Ktor 3.4, on the route, and the handler is
cancelled the moment the connection closes:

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
`finally` cleans up the way you would expect.

The plugin works on the CIO and Netty engines. It does nothing under `testApplication`, and on
CIO it does nothing for an HTTP/1.0 request or one that sends `Connection: close`, because CIO
stops watching such a connection once the request is read. Install it on the routes that stream
rather than on the whole application: a short request is better left to finish what it started.

## No stream at all

Sometimes you want one HTML body, patched by the client, with no SSE framing:

```kotlin sample=ktor-routing
get("/panel") {
    call.respondElements(elements { div { id = "panel"; +"Quiet." } })
}
```

Datastar reads a plain `text/html` response as a patch. This costs one round trip and no
streaming machinery, and it is often the right answer. It is also the answer the browser can
cache: [Caching](/caching/) shows the headers. Signals in such an answer go in its HTML, the way
[Read and write signals](/signals/#signals-in-a-plain-answer) shows.

## Reading signals

The protocol decides where the signals are: the `datastar` query parameter for `GET` and
`DELETE`, the request body for `POST`, `PUT`, `PATCH` and `QUERY`. You do not have to remember
that; `readSignals` does.

```kotlin sample=ktor-routing
get("/page") {
    val signals = call.readSignals()
    val query = signals.string("search") ?: ""
    val page = signals.int("page") ?: 1
}
```

`Signals` is dependency-free: `string`, `int`, `long`, `double`, `decimal`, `boolean`, `obj`,
`array`, `has`, and `path` for reaching into nested objects. With a codec configured,
`call.readSignals<T>()` gives you a data class instead, and `call.readSignalsOr(default)` gives
you one without the null check.

## What this page does not cover

Error handling is yours. `SignalsTooLargeException` is thrown while the body is being read, and
you will want it mapped to `413` in a `StatusPages` block, with `JsonParseException` and
`SignalsDecodeException` mapped to `400` beside it, and `SignalsMediaTypeException`, a body not
declared `application/json`, to `415`; [Security](/security/) has the block.
Authentication, rate limiting and tracing are Ktor's, unchanged; Streamlord adds no interceptors
and has no opinion about them.
