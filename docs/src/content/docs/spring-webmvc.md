---
title: "Spring WebMVC"
description: "datastarStream on a servlet response, and the one bean that configures it."
---

Spring is the Shield. Spring and the servlet API are `compileOnly`, so the adapter adds no version
of either. It is tested against Framework 7.1 (Boot 4) on every build; Boot 3 is not supported.
The calls are listed with their signatures in [SDK calls](/sdk-calls/).

## One bean, declared by you

There is no auto-configuration, on purpose: an adapter that configures itself is one you have to
un-configure the day it guesses wrong.

```kotlin sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper))
```

`JacksonSignalsCodec` from `streamlord-json-jackson` matches Boot 4, which ships Jackson 3. The
helpers take the bean explicitly, which is what keeps the adapter free of a component scan. The
same constructor takes the options, each explained where it matters:

- `heartbeat`, a keep-alive comment after this long without an event, 30 seconds unless you set it:
  [Streams in production](/operations/#heartbeats).
- `compress`, which gzips a stream when the request passed to `datastarStream` takes it:
  [Streams in production](/operations/#compression).
- `maxSignalsSize`, the most a request may send in signals, 1 MiB unless you set it:
  [Signals](/signals/#the-size-limit).

`CspNonceFilter` is not an option of the bean. It is a separate bean you declare like any other;
see [Security checklist](/security/#csp). A page served from another origin needs a CORS mapping
that names its methods; see [Security checklist](/security/#a-page-on-another-origin).

## Streaming from a controller

The bean arrives through the controller's constructor, like any other bean:

```kotlin sample=spring-controller
@RestController
class SearchController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    fun search(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val signals = request.readSignalsOr(SearchSignals(), streamlord)
        val hits = repository.search(signals.query)

        return response.datastarStream(streamlord, request) {
            patchElements(
                renderResults(hits),
                selector = "#results",
                mode = ElementPatchMode.INNER,
            )
            patchSignals("total" to hits.size)
        }
    }
}
```

Pass both the bean and the request, as the sample does. Without the bean the stream runs on
`Streamlord.Default`, so your `heartbeat` and `compress` are ignored; without the request nothing is
gzipped. Every Spring example on this site does the same.

`datastarStream` returns a `StreamingResponseBody`. Spring frees the servlet container's thread
and runs the block on a thread from its own async executor, and that thread stays with the stream
until the block returns. Each call inside the block writes one event. Call it before anything writes
to the response; one written through `getWriter()`, or already committed, makes it throw
`IllegalStateException`.

Events can also be built before the stream opens, by a function that returns them, and handed over
whole. One that cannot be built then throws before `datastarStream` is called:

```kotlin sample=spring-controller
@RestController
class SearchEventsController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    fun search(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val signals = request.readSignalsOr(SearchSignals(), streamlord)
        val events = searchEvents(repository.search(signals.query))

        return response.datastarStream(events.asFlow(), streamlord, request)
    }
}
```

`searchEvents` is the function on [Ktor](/ktor/#events-you-already-hold); it knows no framework.
Inside a block, `send` writes one such event, and the events on the wire are the same either way.

**Do not take `Streamlord` as a parameter of the handler method.** It compiles and starts, and
Spring then tries to build a new one for every request, fails, and answers `500` before the handler
runs. The constructor is the only way in. The log line is in
[the depth page](/spring-webmvc-in-depth/#streamlord-as-a-handler-parameter).

## Streams that stay open

Spring ends an async request after the container's timeout, 30 seconds on Tomcat: the block is
interrupted, and the response ends as if the stream had finished, so Datastar's client does not
reconnect. A stream meant to stay open gives itself a longer one:

```kotlin sample=spring-controller
@RestController
class OpenFeedController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(
            streamlord,
            request,
            timeout = kotlin.time.Duration.INFINITE,
            heartbeat = 15.seconds,
        ) {
            patchElements("""<div id="feed">Open</div>""")
            awaitCancellation()
        }
}
```

`Duration.INFINITE` lifts the limit, and only with a heartbeat, which is on by default, is that
safe. A finite `timeout`, such as `10.minutes`, sets this stream's limit the same way. To raise it
for every async request, set `spring.mvc.async.request-timeout`.

Each open stream also holds one thread from Spring's async executor, which under Boot has 8 threads
and an unbounded queue, so the ninth stream waits with nothing written. On Java 21, give each a
virtual thread:

```properties
spring.threads.virtual.enabled=true
```

Or keep the long streams off that executor altogether, so the short requests behind them never
wait. `executor` gives one stream an executor of its own:

```kotlin sample=spring-controller
@RestController
class SeparateFeedController(private val streamlord: Streamlord) {
    private val feeds = org.springframework.core.task.VirtualThreadTaskExecutor("feed-")

    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(streamlord, request, executor = feeds) {
            patchElements("""<div id="feed">Open</div>""")
            awaitCancellation()
        }
}
```

`timeout` and `executor` need a request that Spring MVC is handling, and a `suspend` controller has
to pass it. The pool sizes, the `Executor` bean that makes Boot skip its own, rejection and the
older-Java variant are in [the depth page](/spring-webmvc-in-depth/#streams-that-stay-open-in-detail).

## A flow as the response

`asDatastarResponse()` from [Spring WebFlux](/spring-webflux/) works from a WebMVC controller too:

```kotlin sample=spring-controller
@RestController
class TickerController(private val streamlord: Streamlord) {
    @GetMapping("/ticker")
    fun ticker(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        ticks
            .map { n -> PatchElements("""<span id="counter">$n</span>""") }
            .asDatastarResponse(streamlord)
}
```

It needs `kotlinx-coroutines-reactor`. Spring then writes the flow itself and no Streamlord stream
is opened, so there is no timeout, heartbeat, gzip or authorisation, and no thread is held between
elements. Take `datastarStream` when the stream needs those; take the flow when what you send is a
flow you already have. The details are in [the depth page](/spring-webmvc-in-depth/#a-flow-as-the-response-in-detail).

## No stream at all

```kotlin sample=spring
@GetMapping("/panel")
fun panel(): org.springframework.http.ResponseEntity<String> =
    datastarElements("""<div id="panel">Quiet.</div>""")
```

A plain `text/html` response, which Datastar reads as an element patch. Signals in such an answer go in its HTML, as [Read and write signals](/caching/#signals-in-a-plain-answer) shows. To run that HTML through
[the markup check](/why-values-are-refused/#the-guard), declare the bean with `guardElements = true` and pass it:
`datastarElements(html, streamlord = bean)`. A bean without that setting checks no more than
`Streamlord.Default` does. It also takes the `Html` that
[`interpolate`](/strings/#values-from-outside) returns: `ResponseEntity.ok(interpolate(...))` compiles,
but Spring's JSON converter then writes the `Html` as a JSON string with `Content-Type:
application/json`, which Datastar reads as signals, not elements. Pass it here or write `.text`. It is the answer the browser can cache:
[Cache a one-off answer](/caching/) shows the headers, and the one a `304` loses when it is set on the
entity.

## Send signals

Inside a stream, `patchSignals` writes a signal patch, as it does in Ktor. A signal patched to
`null` is removed:

```kotlin sample=spring-controller
@RestController
class SendSignalsController(private val streamlord: Streamlord) {
    @PostMapping("/quests/done")
    fun done(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(streamlord, request) {
            patchSignals("quests" to 12, "draft" to null)
        }
}
```

An answer that is not a stream sends signals with `datastarSignals`, which takes JSON or any value
the codec can encode:

```kotlin sample=spring-controller
@RestController
class SignalsAnswerController(private val streamlord: Streamlord) {
    @GetMapping("/gorvek/health")
    fun health(): ResponseEntity<String> =
        datastarSignals(mapOf("gorvekHealth" to 80), streamlord = streamlord)
}
```

[Read and write signals](/signals/) has the rest, and what a patch can hold.

## Reading signals

```kotlin sample=spring-controller
@RestController
class PageController(private val streamlord: Streamlord) {
    @GetMapping("/page")
    fun page(request: HttpServletRequest): String {
        val signals = request.readSignals(streamlord)
        val query = signals.string("search") ?: ""
        return query
    }
}
```

Query parameter for `GET` and `DELETE`, body for the rest, as everywhere.

## What this page does not cover

Map `SignalsTooLargeException` to `413`, `JsonParseException` and `SignalsDecodeException` to
`400`, and `SignalsMediaTypeException` to `415`. `@Import(StreamlordExceptionHandler::class)` does
exactly that, or write the `@ControllerAdvice` yourself; Streamlord does not register it for you.
An advice that answers an exception thrown inside a stream that has started ends it as if it had
finished, so throw the exception on when `response.isCommitted`, as
`StreamlordExceptionHandler` does ([why](/spring-webmvc-in-depth/#exception-advice-inside-a-started-stream)).
For reactive endpoints, see [Spring WebFlux](/spring-webflux/).
