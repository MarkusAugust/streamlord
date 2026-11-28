---
title: "Streams in production"
description: "What a long-lived stream needs before it goes to production: reconnects, heartbeats, compression, proxies, threads and deploys."
---

> *A stream that stops when no one is watching was never a stream. It was a message.*
>
> Gorvek of Bonereach

A stream that stays open meets things a request never does: a hidden tab, a dropped connection,
an idle proxy, a deploy. Datastar's documentation does not describe what its client does about
them, so these are read from the Datastar 1.0.5 client source and measured. The proof and the
numbers are in [Streams in production, in depth](/operations-in-depth/).

## Your stream dies when the reader switches tabs

`@get` closes its connection while the page is hidden and opens a new one when it comes back.
Every other method keeps its connection. Turn it off where you open the stream:

```kotlin sample=html
div {
    dataInit(get("/feed") { openWhenHidden = true })
}
```

Leaving the default is a fair choice, since a reader who has tabbed away costs you a connection
for nothing. But then every return to the tab is a new request, and your handler answers it from
the top.

## When Datastar reconnects, and when it does not

The default, `retry: 'auto'`, reconnects only on a transport failure. A 503 from a handler under
load does not buy you a retry; it buys you a dead stream. So does a 200 stream that ends cleanly.

| Value | Reconnects on |
|---|---|
| `auto` (default) | network errors only |
| `error` | network errors, and 4xx/5xx |
| `always` | anything that is not 204 or a redirect, including a clean end |
| `never` | nothing (Datastar 1.0.4 still reconnected after a dropped connection) |

Backoff starts at `retryInterval` (1000 ms), doubles up to `retryMaxWait` (30 000 ms), and stops
after `retryMaxCount` (10) retries over the whole action. A stream meant to live for hours needs a
larger count. All five are typed:

```kotlin sample=html
div {
    dataInit(
        get("/feed") {
            openWhenHidden = true
            retry = FetchOptions.Retry.ALWAYS
            retryInterval = 2.seconds
            retryMaxCount = 20
        },
    )
}
```

## Resuming: `id:` and `last-event-id`

Give each event an id and the client sends the last one it saw as a `last-event-id` header on
every retry. Read it and start after it:

```kotlin sample=ktor-routing
get("/feed") {
    val resumeAfter = call.request.headers["last-event-id"]?.toLongOrNull() ?: 0L
    call.respondDatastar {
        for (entry in 1L..20L) {
            if (entry <= resumeAfter) continue
            patchElements(
                "<li>entry $entry</li>",
                selector = "#feed",
                mode = ElementPatchMode.APPEND,
                eventId = entry.toString(),
            )
        }
    }
}
```

A `retry:` line on an event changes the client's base interval; `patchSignals("phase" to "busy",
retry = 5.seconds)` does it. The rules for both fields, and what a drop in the middle of a frame
does, are in [the depth page](/operations-in-depth/#resuming-in-detail).

## Heartbeats

An idle proxy closes a silent connection. Every stream Streamlord opens writes a `: keep-alive`
comment after 30 seconds of silence, and a first one after five. Set the interval below your
proxy's idle timeout, once, or pass `null` to turn it off:

```kotlin sample=ktor-application
install(StreamlordPlugin) { heartbeat = 15.seconds }
```

On Spring it is a parameter of the bean you already declare,
`Streamlord(codec = JacksonSignalsCodec(mapper), heartbeat = 15.seconds)`. One stream can take its
own with `heartbeat` on `respondDatastar` or `datastarStream`. WebFlux has no heartbeat. What it
does not do is in [the depth page](/operations-in-depth/#what-the-heartbeat-does-not-do).

## Compression

A view that re-renders a whole region sends mostly the same markup again. Turn gzip on once:

```kotlin sample=ktor-application
install(StreamlordPlugin) { compress = true }
```

On Spring it is the bean, `Streamlord(codec = JacksonSignalsCodec(mapper), compress = true)`, and
`datastarStream` needs the request. A table of 200 rows re-rendered with one row changed cost 251
bytes after the first render of 1,476. Do not put a secret in a compressed stream that also
carries text someone else can influence. The numbers, the caveats and the proxy and WebFlux limits
are in [the depth page](/operations-in-depth/#compression-measured).

## Through the proxy

Streamlord sets two headers on every stream:

| Header | Why |
|---|---|
| `Cache-Control: no-cache` | required by the SDK specification |
| `X-Accel-Buffering: no` | nginx buffers a response body by default, which holds your events back until the stream ends |

`Connection: keep-alive` is added only for HTTP/1.1. On WebMVC pass the request so the adapter can
tell:

```kotlin sample=spring
@GetMapping("/feed")
fun feed(
    request: HttpServletRequest,
    response: HttpServletResponse,
): org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody =
    response.datastarStream(request = request) {
        patchElements("""<div id="feed">Open</div>""")
    }
```

On WebFlux return `asDatastarResponse`, not the bare flow, or nginx holds the events back; see
[Spring WebFlux](/spring-webflux/). What Tomcat and Jetty do to the connection header, and the
Railway check, are in [the depth page](/operations-in-depth/#proxy-headers-in-detail).

## Threads

Ktor and Spring WebFlux hold no thread per stream. Spring WebMVC holds one for as long as the
stream is open. Boot's default pool is eight platform threads, so the ninth stream waits with its
response open and nothing written, and nothing logs it. Make the threads virtual and all of them
run:

```
spring.threads.virtual.enabled=true
```

`runBlocking` does not pin a carrier thread; the measurement is in
[the depth page](/operations-in-depth/#threads-measured).

## What a deploy does to an open stream

A deploy cuts your streams: the client sees a severed connection, not a finished stream. A
shutdown hook does not change that. Design around it. A severed connection is a transport failure,
so the default `retry: 'auto'` reconnects every reader to the new instance together; raise
`retryInterval` if that herd is a problem, and `retryMaxCount` for a stream that outlives many
deploys. The measurement is in [the depth page](/operations-in-depth/#what-a-deploy-does-to-an-open-stream).

## Six streams, and the page stalls

Over HTTP/1.1 a browser holds six connections per origin, and an open stream keeps one for its
whole life. A plain fetch waited 21 seconds behind six open streams in Chrome. Two or three streams is the ceiling
there. Terminate HTTP/2 in front of your service and the limit stops mattering. The table is in
[the depth page](/operations-in-depth/#six-streams-measured).

## Asking again while the stream runs

A stream is authorised once and then lives for hours. Pass a `StreamAuthorisation` where you open
it and Streamlord asks again on an interval:

```kotlin sample=ktor-routing
get("/feed") {
    val session = call.request.headers["Authorization"]

    call.respondDatastar(
        authorisation = StreamAuthorisation(every = 10.seconds) { session != null },
    ) {
        ticks.collect { tick -> patchSignals("tick" to tick) }
    }
}
```

A refusal ends the stream, and `onRefused` gets the last word. On Spring the parameter is the same,
on `datastarStream(streamlord, request, authorisation) { }`. What it does and the `onRefused`
sample are in [the depth page](/operations-in-depth/#authorisation-in-detail).

Micrometer metrics across a long-lived stream are not measured yet: see
[issue #385](https://github.com/MarkusAugust/streamlord/issues/385).
