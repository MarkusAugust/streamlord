---
title: "Ktor"
description: "What is particular to Ktor: the optional plugin, when the status is fixed, how a stream ends, and errors."
---

> *That it flows when I say flow. That it stops when I say stop.*
>
> Gorvek of Bonereach

On Ktor, Streamlord is a set of extension functions on `call`: `respondDatastar`, `readSignals` and
the rest, listed in [SDK calls](/sdk-calls/). They work with no setup. Streamlord brings no Ktor of
its own: keep yours, from 3.0 on.

## The plugin, when you need it

Install `StreamlordPlugin` only to change a default or to read signals into a data class:

```kotlin sample=ktor-application
install(StreamlordPlugin) {
    codec = KotlinxSignalsCodec()
}
```

Its settings:

- `codec`, to read signals into a data class or send one: [Read and write
  signals](/signals/#with-a-codec).
- `heartbeat`, how long a stream may stay quiet before it gets a keep-alive, 30 seconds unless you
  set it (the first comes after 5 seconds): [Production](/operations/#heartbeats).
- `trailingComment`, how long after the last event of a burst a stream gets a short comment that
  Safari 26.4 to 27.2 needs, 150 ms unless you set it, `null` for none:
  [Production](/operations/#safari-and-held-back-pieces).
- `compress`, to gzip streams for a browser that accepts it: [Production](/operations/#compression).
- `maxSignalsSize`, the most signals a request may send, 1 MiB unless you set it.
- `requireJsonContentType`, on unless you turn it off, which refuses signals in a body not declared
  as JSON: [Security checklist](/security/#forms-from-other-sites).
- `guardElements`, off unless you turn it on, which checks every piece of HTML before it is sent:
  [the guard](/values/#the-guard).

## Read first, then answer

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

Read the signals, and set any session or cookie, before `respondDatastar`, as here. Once it starts,
the `200` and the headers are fixed. A failure after that can no longer become an error status,
and setting a session throws `TooLateSessionSetException`.

## When something fails

Where the failure happens decides what the reader gets:

- **Before `respondDatastar`**, a failure is an ordinary Ktor exception, and `StatusPages` can
  answer it with a status. Map these:

  | Exception | Status |
  |---|---|
  | `SignalsTooLargeException` | `413` |
  | `SignalsDecodeException` | `400` |
  | `SignalsMediaTypeException` | `415` |

  [Security checklist](/security/#bounded-input) has the `StatusPages` block.
- **Inside the block**, the events already sent stay sent, and the connection is cut. Datastar then
  retries, at most ten times per action, running your handler each time. So catch what you can
  inside the block, and send the page a message instead; catch inside your own `respondBytesWriter`
  too, since on Tomcat and Jetty its failure ends the body as if finished. On Tomcat with
  `discardFacades = false`, and on Tomcat or Jetty in a native image without reflection metadata for
  them, Streamlord cannot cut the connection, so the stream ends as if finished and is not retried.
  An engine Streamlord does not know ends the stream its own way.

## Keep a stream open

Hand `respondDatastar` a `Flow` instead of a block, and the stream stays open as long as the flow
produces. Here `ticks` is a `Flow<Int>`:

```kotlin sample=ktor-routing
get("/counter") {
    call.respondDatastar(
        ticks.map { n -> patchElements { span { id = "counter"; +"$n" } } },
    )
}
```

Ktor notices that the reader has left only when a write fails. To stop the moment the connection
closes, install Ktor's `HttpRequestLifecycle` on the route (Ktor 3.4 and newer, CIO or Netty):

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

The handler then ends with a `CancellationException`, so `finally` and `onCompletion` clean up as
usual, but a blocking call runs to its end unless it is in `runInterruptible(Dispatchers.IO)`.
Install the plugin only on routes that stream. It does nothing under `testApplication`.

## One answer, no stream

For a single piece of HTML, answer without a stream:

```kotlin sample=ktor-routing
get("/panel") {
    call.respondElements(elements { div { id = "panel"; +"Quiet." } })
}
```

Datastar puts it into the page as it would a patch. Such an answer can be cached by the browser,
as [Cache a one-off answer](/operations/#cache-a-one-off-answer) shows.

## A page on another site

If the page is served from another origin than your Ktor server, its clicks do nothing until
Ktor's CORS plugin allows the `Datastar-Request` header:
[Security checklist](/security/#a-page-on-another-origin).
