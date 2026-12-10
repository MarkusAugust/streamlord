---
title: "Spring"
description: "What is particular to Spring Boot 4, on WebMVC and on WebFlux: the bean, streams that stay open, and errors."
---

Streamlord works with Spring Boot 4.1 or newer, and with 4.0 once Kotlin is raised to 2.3 as
[Install](/install/#later-if-you-need-it) shows, on WebMVC and on WebFlux. Spring Boot 3 is not
supported. Spring itself is not included, so you keep the Spring version your Boot brings.

## Declare the bean

There is no automatic setup. Declare one `Streamlord` bean yourself:

```kotlin sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper))
```

The codec is optional. It lets you read signals into a data class, and `JacksonSignalsCodec` from
`streamlord-json-jackson` uses the Jackson 3 that Boot 4 already has. Without it, `Streamlord()`
is enough.

The same constructor takes the settings:

- `heartbeat`, how long a stream may stay quiet before it gets a keep-alive, 30 seconds unless
  you set it (the first comes after 5 seconds): [Production](/operations/#heartbeats).
- `compress`, to gzip streams for a browser that accepts it:
  [Production](/operations/#compression).
- `maxSignalsSize`, the most signals a request may send, 1 MiB unless you set it.
- `requireJsonContentType`, on unless you turn it off, which refuses signals in a body not declared
  `application/json`: [Forms from other sites](/security/#forms-from-other-sites).
- `guardElements`, off unless you turn it on, which checks every piece of HTML before it is sent:
  [the guard](/values/#the-guard).

Get the bean through your controller's constructor. **Never take it as a parameter of a handler
method**: Spring then tries to build a new one for every request, fails, and answers `500`.

## WebMVC

### Answer with a stream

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

Always pass both the bean and the request to `datastarStream`. Without the bean your settings are
ignored, and without the request nothing is gzipped.

### Keep a stream open

Spring ends a stream after its async timeout, 30 seconds on Tomcat, and Datastar does not
reconnect. A stream meant to stay open sets its own timeout:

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
        ) {
            patchElements("""<div id="feed">Open</div>""")
            awaitCancellation()
        }
}
```

Each open stream also holds one thread. Boot's default pool for this has 8 threads, so the ninth
open stream waits. On Java 21, give each stream a virtual thread instead:

```properties
spring.threads.virtual.enabled=true
```

### Answer without a stream

For one piece of HTML, or one set of signals, answer once instead of opening a stream:

```kotlin sample=spring-controller
@RestController
class PanelController(private val streamlord: Streamlord) {
    @GetMapping("/panel")
    fun panel(): ResponseEntity<String> = datastarElements("""<div id="panel">Quiet.</div>""")

    @GetMapping("/gorvek/health")
    fun health(): ResponseEntity<String> =
        datastarSignals(mapOf("gorvekHealth" to 80), streamlord = streamlord)
}
```

Do not return an `Html` from `interpolate` as it is, with `ResponseEntity.ok(html)`. Spring writes
it as JSON, and Datastar reads JSON as signals. Pass it to `datastarElements`.

## WebFlux

On WebFlux you return a `Flow` of events, and `asDatastarResponse` turns it into the response:

```kotlin sample=spring-controller
@RestController
class CounterController(private val streamlord: Streamlord) {
    @GetMapping("/counter")
    fun counter(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        ticks
            .map { n -> PatchElements("""<span id="counter">$n</span>""") }
            .asDatastarResponse(streamlord)
}
```

Here `ticks` is a `Flow<Int>`. Pass the bean here too, or its settings are ignored. Reading
signals is a `suspend` call, so the handler is one too:

```kotlin sample=spring-controller
@RestController
class FluxSearchController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    suspend fun search(exchange: org.springframework.web.server.ServerWebExchange): ResponseEntity<Flow<ServerSentEvent<String>>> {
        val query = exchange.readSignals(streamlord).string("query") ?: ""
        val hits = repository.search(query)
        return flowOf(PatchElements(renderResults(hits), selector = "#results", mode = ElementPatchMode.INNER))
            .asDatastarResponse(streamlord)
    }
}
```

A flow on WebFlux sends no heartbeat. Behind a proxy that closes quiet connections, merge a
keep-alive into the flow:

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

The keep-alive never ends, so use this only for a flow that never ends either.

## Errors

Import Streamlord's exception handler once:

```kotlin sample=spring
@Configuration(proxyBeanMethods = false)
@Import(StreamlordExceptionHandler::class)
class StreamlordErrors
```

It answers a request whose signals are too large with `413`, signals that cannot be read with
`400`, and a body that is not JSON with `415`, on WebMVC and WebFlux alike. A failure inside a
stream that has already started cannot change the status any more, so the handler lets it end the
stream.

If you write an advice of your own for `StreamlordException` or `Exception`, rethrow when
`response.isCommitted`. An advice that answers a started stream ends it as if it had finished, and
Datastar does not reconnect. Your advice is asked before Streamlord's handler when it has an
`@Order` of its own; without one, Spring's registration order decides. Under Spring Boot, with
HTTP/2 and no proxy in front of Tomcat, even the rethrow does not cut the stream, because Boot's
error page writes into the response that has already started.
