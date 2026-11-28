---
title: "Streams in production"
description: "What a long-lived stream needs before it goes to production: reconnects, heartbeats, compression, proxies, threads and deploys."
---

> *A stream that stops when no one is watching was never a stream. It was a message.*
>
> Gorvek of Bonereach

A stream that stays open meets what a request never does: a hidden tab, a dropped connection, an
idle proxy, a deploy. Before you ship one, decide what happens in each case. Datastar's
documentation does not describe what its client does about them, so this page is read from the
Datastar 1.0.5 client source and measured; the source lines, the numbers and the edge cases are in
[Streams in production, in depth](/operations-in-depth/).

## Your stream dies when the reader switches tabs

`@get` closes its connection while the page is hidden and opens a new one when the page comes
back. Every other method keeps its connection. Turn it off where you open the stream:

```kotlin sample=html
div {
    dataInit(get("/feed") { openWhenHidden = true })
}
```

Leaving the default is a fair choice, since a reader who has tabbed away costs you a connection
for nothing. But then every return to the tab is a new request, and your handler answers it from
the top. The source line is in [the depth page](/operations-in-depth/#the-client-source).

## When Datastar reconnects, and when it does not

The default, `retry: 'auto'`, reconnects only after a network failure. A 503 from a handler under
load does not buy you a retry; it buys you a dead stream, and so does a 200 stream that ends
cleanly.

| Value | Reconnects on |
|---|---|
| `auto` (default) | network errors only |
| `error` | network errors, and 4xx/5xx |
| `always` | anything that is not 204 or a redirect, including a clean end |
| `never` | nothing, but Datastar 1.0.4 still reconnected after a dropped connection |

Backoff starts at `retryInterval` (1000 ms), doubles up to `retryMaxWait` (30 000 ms), and stops
after `retryMaxCount` (10) retries over the whole action, so a stream meant to live for hours needs
a larger count. These are typed:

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

Give each event an id and the client sends the last one it saw as a `last-event-id` header on every
retry. Number your events, read the header, start after it: that is the whole of a resumable stream.

```kotlin tab="Ktor" group=resume label="Framework" sample=ktor-routing
get("/feed") {
    val resumeAfter = call.request.headers["last-event-id"]?.toLongOrNull() ?: 0L
    call.respondDatastar {
        for (entry in 1L..20L) {
            if (entry <= resumeAfter) continue
            patchElements(
                "<li>Merigall rides out, entry $entry</li>",
                selector = "#feed",
                mode = ElementPatchMode.APPEND,
                eventId = entry.toString(),
            )
        }
    }
}
```

```kotlin tab="Spring WebMVC" group=resume sample=spring-controller
@RestController
class ResumeController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val resumeAfter = request.getHeader("last-event-id")?.toLongOrNull() ?: 0L
        return response.datastarStream(streamlord, request) {
            for (entry in 1L..20L) {
                if (entry <= resumeAfter) continue
                patchElements(
                    "<li>Merigall rides out, entry $entry</li>",
                    selector = "#feed",
                    mode = ElementPatchMode.APPEND,
                    eventId = entry.toString(),
                )
            }
        }
    }
}
```

```kotlin tab="Spring WebFlux" group=resume sample=spring-controller
@RestController
class ResumeFluxController {
    @GetMapping("/feed")
    fun feed(exchange: org.springframework.web.server.ServerWebExchange): ResponseEntity<Flow<ServerSentEvent<String>>> {
        val resumeAfter = exchange.request.headers.getFirst("last-event-id")?.toLongOrNull() ?: 0L
        return (1L..20L)
            .asFlow()
            .filter { it > resumeAfter }
            .map { entry ->
                PatchElements(
                    "<li>Merigall rides out, entry $entry</li>",
                    selector = "#feed",
                    mode = ElementPatchMode.APPEND,
                    eventId = entry.toString(),
                )
            }.asDatastarResponse()
    }
}
```

A `retry:` line on an event changes the client's base interval; `patchSignals("phase" to "busy",
retry = 5.seconds)` does it. Both fields come from the SDK specification. The rules for each, and
what a drop in the middle of an event does, are in [the depth page](/operations-in-depth/#resuming-in-detail).

## Heartbeats

An idle proxy closes a silent connection. Every stream Streamlord opens writes a `: keep-alive`
comment after 30 seconds without an event, and a first one after five. The client ignores the
comment and the proxy sees traffic. Set the interval below your proxy's idle timeout, once, or pass
`null` to turn it off:

```kotlin tab="Ktor" group=heartbeat label="Framework" sample=ktor-application
install(StreamlordPlugin) { heartbeat = 15.seconds }
```

```kotlin tab="Spring WebMVC" group=heartbeat sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), heartbeat = 15.seconds)
```

One stream can take its own interval with `heartbeat` on `respondDatastar` or `datastarStream`.
WebFlux has no Streamlord stream to write the comment, so it has [its own recipe](/spring-webflux/#heartbeats).
What the heartbeat does not do is in [the depth page](/operations-in-depth/#what-the-heartbeat-does-not-do).

## Compression

A view that re-renders a whole region sends mostly the same markup again. Turn gzip on once:

```kotlin tab="Ktor" group=compress label="Framework" sample=ktor-application
install(StreamlordPlugin) { compress = true }
```

```kotlin tab="Spring WebMVC" group=compress sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), compress = true)
```

On Spring, pass the request to `datastarStream` as well, so it can see what the browser accepts.
A table of 200 rows re-rendered with one row changed cost 251 bytes after a first render of 1,476.
Do not put a secret in a compressed stream that also carries text someone else can influence.
WebFlux is not covered. The numbers and the caveats are in
[the depth page](/operations-in-depth/#compression-measured).

## Through the proxy

Open the stream from outside, the way a reader would, and watch it arrive:

```text
curl -N https://your.site/feed
```

Events should print one at a time as they are sent. If nothing prints until the stream ends, a
proxy in front is holding the body back. Streamlord sets `Cache-Control: no-cache` and
`X-Accel-Buffering: no` on every stream, which tells nginx not to buffer; in your own nginx
configuration the same is `proxy_buffering off;`. Set `proxy_read_timeout` above your heartbeat
interval, so a quiet stretch is not read as a dead one. `Connection: keep-alive` is added only for
HTTP/1.1. WebMVC finds the request Spring is handling by itself; only a `suspend` controller must
pass it, and passing it is always safe:

```kotlin tab="Ktor" group=proxy label="Framework" sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchElements("""<div id="feed">Open</div>""")
    }
}
```

```kotlin tab="Spring WebMVC" group=proxy sample=spring-controller
@RestController
class FeedController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(streamlord, request) {
            patchElements("""<div id="feed">Open</div>""")
        }
}
```

```kotlin tab="Spring WebFlux" group=proxy sample=spring-controller
@RestController
class FeedFluxController {
    @GetMapping("/feed")
    fun feed(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        flowOf(PatchElements("""<div id="feed">Open</div>""")).asDatastarResponse()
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

A virtual thread that waits in `runBlocking` does not hold on to the operating system thread under
it; the measurement is in [the depth page](/operations-in-depth/#threads-measured).

## What a deploy does to an open stream

A deploy cuts your streams: the client sees a severed connection, not a finished stream, and a
shutdown hook does not change that. Design around it. A severed connection counts as a network
failure, so the default `retry: 'auto'` reconnects every reader to the new instance, all at once
after the first second. Raise `retryInterval` if that rush is a problem, and `retryMaxCount` for a
stream that outlives many deploys. The measurement is in
[the depth page](/operations-in-depth/#what-a-deploy-does-to-an-open-stream).

## Six streams, and the page stalls

Over HTTP/1.1 a browser holds six connections per origin, and an open stream keeps one for its
whole life. A plain fetch waited 21 seconds behind six open streams in Chrome. Two or three streams
is the ceiling there. Terminate HTTP/2 in front of your service and the limit stops mattering. The
table is in [the depth page](/operations-in-depth/#six-streams-measured).

## Asking again while the stream runs

A stream is authorised once and then lives for hours. Pass a `StreamAuthorisation` where you open
it, and Streamlord asks again before a write once `every` has passed, so a stream that sits idle
is asked at its next heartbeat. The check is your own Kotlin and never reaches the
browser:

```kotlin tab="Ktor" group=authorise label="Framework" sample=ktor-routing
get("/feed") {
    val session = call.request.headers["Authorization"]

    call.respondDatastar(
        authorisation = StreamAuthorisation(every = 10.seconds) { session != null },
    ) {
        ticks.collect { tick -> patchSignals("tick" to tick) }
    }
}
```

```kotlin tab="Spring WebMVC" group=authorise sample=spring-controller
@RestController
class AuthorisedFeedController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val session = request.getHeader("Authorization")
        return response.datastarStream(
            streamlord,
            request,
            authorisation = StreamAuthorisation(every = 10.seconds) { session != null },
        ) {
            ticks.collect { tick -> patchSignals("tick" to tick) }
        }
    }
}
```

A refusal ends the stream, and `onRefused` gets the last word. WebFlux has no Streamlord stream to
authorise, so `asDatastarResponse` takes no `StreamAuthorisation`; check inside your flow instead. What it does and the `onRefused`
sample are in [the depth page](/operations-in-depth/#authorisation-in-detail). Micrometer metrics
and tracing across a long-lived stream are not measured yet: see
[issue #385](https://github.com/MarkusAugust/streamlord/issues/385).
