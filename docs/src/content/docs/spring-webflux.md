---
title: "Spring WebFlux"
description: "Mapping a Flow of Datastar events onto a reactive response."
---

On the reactive side there is no servlet stream to write into. There is a `Flow` of events, and
Spring knows how to turn `ServerSentEvent` into a response. The adapter's whole job is the step
between: turning Streamlord's `DatastarEvent` into Spring's `ServerSentEvent`.

The calls are listed with their signatures in [SDK calls](/sdk-calls/).

```kotlin sample=spring
@GetMapping("/counter")
fun counter(): ResponseEntity<Flow<ServerSentEvent<String>>> =
    ticks
        .map { n -> PatchElements("""<span id="counter">$n</span>""") }
        .asDatastarResponse()
```

`asDatastarResponse()` is the flow of server-sent events in a `ResponseEntity` that carries the
content type and the two headers a stream needs on its way through a proxy,
`Cache-Control: no-cache` and `X-Accel-Buffering: no`. They are on [Streams in production](/operations/#through-the-proxy), with the `curl` check that shows whether a proxy holds your events back.

Two smaller pieces sit under it: `asServerSentEvents()` on a `Flow<DatastarEvent>` gives you the
bare flow, for when you build the response yourself, and `toServerSentEvent()` converts a single
event. Return the bare flow from a controller and Spring sets the content type and no other
header, so prefer the response. Everything before these is your flow, and everything after is
Spring's.

A list of events built by a function of your own is a flow like any other:
`searchEvents(hits).asFlow().asDatastarResponse()`. [Ktor](/ktor/#events-you-already-hold) has
the function, and [Testing](/testing-other-setups/#a-function-that-returns-its-events) the test of it.

Markup that holds a value from outside is built with [`interpolate`](/strings/#values-from-outside),
and `PatchElements` takes the `Html` it returns as it is:

```kotlin sample=spring
@GetMapping("/feed")
fun feed(): ResponseEntity<Flow<ServerSentEvent<String>>> =
    flowOf(repository.search("gate"))
        .map { hits ->
            val rows = hits.map { interpolate { "<li>${+it.title}</li>" } }.joinToHtml()
            PatchElements(interpolate { """<ul id="feed">${+rows}</ul>""" })
        }.asDatastarResponse()
```

The events are written by Spring's own encoder, so they are spelled Spring's way: no space after
`event:`, `id:` or `retry:`, as in `event:datastar-patch-signals`, and `id:` ahead of `event:`.
Spring 7.1 writes a space after `data:`, as Ktor and WebMVC do; Spring 7.0 writes none. The fields
and the data are the ones Ktor and WebMVC send, and the Datastar client reads both spellings alike.

## The markup check

`asDatastarResponse()` uses `Streamlord.Default`, which has the check on markup switched off. To
run your HTML through [the check](/why-values-are-refused/#the-guard), declare the bean with
`guardElements = true` and pass it: `asDatastarResponse(streamlord)`. You declare it once, as on
[Spring WebMVC](/spring-webmvc/#one-bean-declared-by-you), and it arrives through the controller's
constructor:

```kotlin sample=spring-controller
@RestController
class CounterController(private val streamlord: Streamlord) {
    @GetMapping("/counter")
    fun guarded(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        ticks
            .map { n -> PatchElements("""<span id="counter">$n</span>""") }
            .asDatastarResponse(streamlord)
}
```

Not as a parameter of the handler method. Spring tries to build a new `Streamlord` for a
parameter of that type instead of injecting your bean, fails on the constructor, and answers
every request to that handler with `500` and a `BeanInstantiationException`, as
[on WebMVC](/spring-webmvc/).

## Reading signals

The exchange reads signals by the same rules as WebMVC, with the same limit of size and of 64 levels of nesting, and the same check of the body's `Content-Type`. On WebFlux each read is a `suspend` function, so the handler is one too:

```kotlin sample=spring
@PostMapping("/search")
suspend fun search(exchange: ServerWebExchange): ResponseEntity<Flow<ServerSentEvent<String>>> {
    val query = exchange.readSignals().string("query") ?: ""
    val hits = repository.search(query)
    return flowOf(PatchElements(renderResults(hits), selector = "#results", mode = ElementPatchMode.INNER))
        .asDatastarResponse()
}
```

`exchange.readSignals<SearchSignals>(streamlord)` and
`exchange.readSignalsOr(SearchSignals(), streamlord)` decode them into your class through the bean's
codec, and `exchange.readSignalsJson()` gives the text; the calls are in
[SDK calls](/sdk-calls/#on-a-request). A body that is not declared `application/json` throws
`SignalsMediaTypeException`, one over the limit `SignalsTooLargeException`, and one the codec cannot
read `SignalsDecodeException`; `@Import(StreamlordExceptionHandler::class)` answers them with `415`,
`413` and `400`, as on WebMVC, and the block is on [Security checklist](/security/#bounded-input). A form sent with `contentType: 'form'` holds fields
rather than signals: [Signals in depth](/signals-in-depth/#forms-on-spring-and-in-the-query-string) shows how to read one.

## Redirects, the address bar and removing signals

What a stream does with `redirect`, `replaceUrl`, `pushUrl` and `removeSignals`, a flow does with
the events they send, built by `ExecuteScript` and `PatchSignals`:

```kotlin sample=spring
@PostMapping("/quests")
fun save(): ResponseEntity<Flow<ServerSentEvent<String>>> =
    flowOf(
        PatchSignals.remove("draft"),
        ExecuteScript.replaceUrl("/quests/7"),
        ExecuteScript.redirect("/quests"),
    ).asDatastarResponse()
```

`ExecuteScript.pushUrl` adds a history entry where `replaceUrl` replaces one, and
`PatchElements.remove` removes elements, as `removeElements` does on a stream. Each refuses what
the stream refuses: `redirect` a `javascript:` URL, `remove` a name the client cannot hold.

## Heartbeats

A flow on WebFlux has no heartbeat. The bean's `heartbeat` and `compress` belong to a Streamlord
stream, and a flow is mapped onto Spring's server-sent events without one, so while the flow is
quiet nothing is written, whatever the bean says. Behind a proxy that closes a connection silent
for longer than your quietest stretch, merge a ticker of comments into the flow:

```kotlin sample=spring
@GetMapping("/feed")
fun feed(): ResponseEntity<Flow<ServerSentEvent<String>>> {
    val keepAlive =
        flow {
            while (true) {
                delay(15.seconds)
                emit(ServerSentEvent.builder<String>().comment("keep-alive").build())
            }
        }
    val response = ticks.map { n -> PatchElements("""<span id="counter">$n</span>""") }.asDatastarResponse()
    return ResponseEntity.ok().headers(response.headers).body(merge(response.body!!, keepAlive))
}
```

The response keeps the headers `asDatastarResponse()` gave it. The merged flow ends when the
client goes away, not when `ticks` does, which is what a live feed wants. Fifteen seconds is because an idle proxy closes a connection that has been silent too long, and the
interval has to sit below its timeout, with room to spare; see
[Streams in production](/operations/#heartbeats).

## Cancellation

When the client goes away, WebFlux cancels the subscription, which cancels the coroutine behind
the flow. A `flow { }` with a `finally` releases what it held, and nothing in Streamlord holds
anything past the event it is writing.

## What this page does not cover

Content Security Policy is on [Security checklist, in depth](/security-in-depth/#csp-in-detail), including the three lines that put a nonce
on an exchange from a `WebFilter` of your own.

An answer the browser may keep is one `text/html` body, not a stream: `datastarElements`, which
[Spring WebMVC](/spring-webmvc/) shows and which works the same here, with an ETag checked on the
exchange. It is on [Cache a one-off answer](/caching/).

A page served from another origin is on [Security checklist](/security/#a-page-on-another-origin), and the
limit on incoming signals, `maxSignalsSize` on the bean, on [Signals](/signals/#the-size-limit).

Backpressure strategy, schedulers and the rest of the reactive toolbox are Spring's, and the
adapter deliberately does not reach into them. If your flow is hot and fast, the usual
`buffer`, `conflate` and `sample` operators apply before `asDatastarResponse()`, unchanged.
