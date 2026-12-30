---
title: "Production"
description: "What a stream needs before it goes live: reconnects, heartbeats, proxies, deploys, metrics and access checks; and how to cache an answer that is not a stream."
---

> *A stream that stops when no one is watching was never a stream. It was a message.*
>
> Gorvek of Bonereach

An open stream meets what a normal request never does: a hidden tab, a dropped connection, a proxy
that closes quiet connections, a deploy.

## Keep the stream when the tab is hidden

`@get` closes its stream while the page is hidden and reopens it when the reader returns. To keep it
open:

```kotlin sample=html
div {
    dataInit(get("/feed") { openWhenHidden = true })
}
```

## Decide when it reconnects

By default Datastar reconnects only after a network failure. An error status such as `503`, or a
stream that ends normally, is not retried. Choose with `retry`:

| `retry` | Reconnects after |
|---|---|
| `auto` (default) | a network failure |
| `error` | a network failure or an error status |
| `always` | anything except `204` or a redirect, a normal end included |
| `never` | nothing |

Only a `200` body reaches the page: answer a failure it should show with `200` and `Cache-Control:
no-store`.

It waits 1 second, doubling up to 30 seconds, and gives up after 10 retries over the action's whole
life, even when reconnects in between worked. A `data-indicator` stays on through them all, about 3
minutes, until Datastar gives up with `retries-failed`. A stream meant to outlive dropped
connections or deploys needs more:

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

## Resume where it stopped

Give each event an id. On a reconnect Datastar sends the last id it saw as `last-event-id`, and your
handler starts after it:

```kotlin sample=ktor-routing
get("/feed") {
    val resumeAfter = call.request.headers["last-event-id"]?.toLongOrNull() ?: 0L
    call.respondDatastar {
        for (entry in 1L..20L) {
            if (entry <= resumeAfter) continue
            patchElements(
                selector = "#feed",
                mode = ElementPatchMode.APPEND,
                eventId = entry.toString(),
            ) {
                li { +"Merigall rides out, entry $entry" }
            }
        }
    }
}
```

On Spring, read the same header from the request.

Datastar takes an id the moment its line arrives, before the event is applied. A connection that
drops inside an event therefore hands back the id of an entry the page never got, and the handler
above skips it. Where a lost entry matters, send the whole region instead of appending to it, as
[`sendLatest`](/live-views/) does: it sends its id after the render.

## Heartbeats

A proxy closes a connection that stays quiet too long, so a quiet stream gets a keep-alive comment
after 5 seconds, then every 30 seconds with nothing sent. Datastar ignores it; the proxy sees
traffic. Set the interval below your proxy's timeout:

```kotlin tab="Ktor" group=heartbeat label="Framework" sample=ktor-application
install(StreamlordPlugin) { heartbeat = 15.seconds }
```

```kotlin tab="Spring WebMVC" group=heartbeat sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), heartbeat = 15.seconds)
```

On WebFlux the same bean keeps a flow returned with `asDatastarResponse` from going quiet, and the
comments stop when the flow ends.

## Check the proxy

Open the stream from outside:

```text
curl -N https://your.site/feed
```

Events should print one at a time; if they all arrive at the end, a proxy holds them back.
Streamlord sends `X-Accel-Buffering: no` for nginx; in your nginx configuration that is
`proxy_buffering off;`. Set the proxy's read timeout above your heartbeat. curl shows nothing of
what Safari holds back, below.

## Safari and held-back pieces

Safari 26.4 to 27.2 holds back a piece of a stream that arrives before the page has asked for it,
until a further piece arrives ([WebKit bug 322545](https://bugs.webkit.org/show_bug.cgi?id=322545),
fixed in Safari 27.3). Every browser on iOS is Safari underneath. Datastar reads a stream with
`fetch`, so when two events land while the page is busy, as a phone can be while it applies a large
patch, the second waits for the next event or heartbeat, up to 30 seconds. Chromium, Firefox and
curl do not show it.

So a stream that stays open gets a short comment, `: flush`, 150 ms after the last event of a burst,
and again at 600 ms and 2.4 s, unless another event goes out first. Datastar ignores it, and Safari
takes it as the next piece and lets go of what it held. A stream that sends more often than about
seven times a second carries none, and one that ends needs none. Each comment counts as traffic for
the heartbeat. To wait longer, or turn it off with `null`:

```kotlin tab="Ktor" group=trailing label="Framework" sample=ktor-application
install(StreamlordPlugin) { trailingComment = 300.milliseconds }
```

```kotlin tab="Spring WebMVC" group=trailing sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), trailingComment = 300.milliseconds)
```

On WebFlux the same bean adds it to a flow returned with `asDatastarResponse`. A test that reads a
stream's comments through `DatastarEvents.messages` sees them on a stream held open that long;
`DatastarEvents.events` leaves comments out.

## Compression

A view that resends a whole region on every change repeats most of its markup, which gzip makes
cheap:

```kotlin tab="Ktor" group=compress label="Framework" sample=ktor-application
install(StreamlordPlugin) { compress = true }
```

```kotlin tab="Spring WebMVC" group=compress sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), compress = true)
```

On Spring, pass the request to `datastarStream` so it sees whether the browser accepts gzip. A
WebFlux flow is never compressed. Do not compress a stream that carries a secret beside text someone
else can choose.

## Deploys and connections

A deploy cuts every open stream, shutdown hook or not, and Datastar brings every reader back to the
new instance together, after the wait above. Each deploy uses one of the action's retries, so set
`retryMaxCount` above the deploys a page may live through.

Spring Boot shuts down gracefully, so it waits for an open stream as for any other request: 30 seconds,
since a live view never ends by itself. Set `spring.lifecycle.timeout-per-shutdown-phase=5s`, or what
your longest other request needs.

Each open stream holds one of the six HTTP/1.1 connections a browser opens to a site, across all its
tabs: serve over HTTP/2, or keep to one or two streams per page.

On Spring WebMVC each open stream also holds a thread: see [Spring](/spring/#keep-a-stream-open).

## Metrics and traces

A request timer records a stream when it closes, with the whole time it was open. Measured with Micrometer on
Spring WebMVC: after 1000 quick requests the mean over all routes was 0.5 ms; three streams that had
been open for 25 seconds each moved it to 75 ms, and the maximum to 25 seconds. WebFlux and Ktor
gave the same picture. The numbers of each route by itself did not move, so read request time by
route (the `uri` tag on Spring, `route` on Ktor), or leave the stream out of the timer:

```kotlin tab="Ktor" group=metrics label="Framework" sample=none
install(MicrometerMetrics) {
    registry = meterRegistry
    filter { call -> call.request.path() != "/feed" }
}
```

```kotlin tab="Spring WebMVC" group=metrics sample=none
@Bean
fun feedOutOfRequestTimer(): MeterFilter =
    MeterFilter.deny { id -> id.name.startsWith("http.server.requests") && id.getTag("uri") == "/feed" }
```

```kotlin tab="Spring WebFlux" group=metrics sample=none
@Bean
fun feedOutOfRequestTimer(): MeterFilter =
    MeterFilter.deny { id -> id.name.startsWith("http.server.requests") && id.getTag("uri") == "/feed" }
```

On Spring the `uri` tag is the route's pattern, as `@GetMapping` has it. The property
`management.observations.enable.http.server.requests=false` cannot do this: it turns the timer off
for every route.

A trace gets one span for the whole stream, sent when the stream closes, so a stream that is open
shows nothing, and its span is lost if the process is killed first. To leave the stream out of the
traces as well as the timer on Spring, use an `ObservationPredicate` in place of the filter:

```kotlin tab="Spring WebMVC" group=traces label="Framework" sample=none
// ServerRequestObservationContext of org.springframework.http.server.observation
@Bean
fun feedUnobserved(): ObservationPredicate =
    ObservationPredicate { name, context ->
        !(name == "http.server.requests" &&
            context is ServerRequestObservationContext &&
            context.carrier?.requestURI == "/feed")
    }
```

```kotlin tab="Spring WebFlux" group=traces sample=none
// ServerRequestObservationContext of org.springframework.http.server.reactive.observation
@Bean
fun feedUnobserved(): ObservationPredicate =
    ObservationPredicate { name, context ->
        !(name == "http.server.requests" &&
            context is ServerRequestObservationContext &&
            context.carrier?.path?.value() == "/feed")
    }
```

To see how many streams are open, count them yourself where the stream starts and ends: on Spring
Boot 4.2 the request metrics listed no meter for requests in flight. Ktor's `ktor.http.server.requests.active`
counts open streams with every other request, unless the `filter` above leaves them out.

## Check access while a stream runs

A stream is allowed once and may then run for hours. Pass a `StreamAuthorization`, and Streamlord
asks your check again before it writes, once `every` has passed:

```kotlin tab="Ktor" group=authorize label="Framework" sample=ktor-routing
get("/feed") {
    val token = call.request.headers["Authorization"]

    call.respondDatastar(
        authorization = StreamAuthorization(every = 10.seconds) { sessions.isValid(token) },
    ) {
        ticks.collect { tick -> patchSignals("tick" to tick) }
    }
}
```

```kotlin tab="Spring WebMVC" group=authorize sample=spring-controller
@RestController
class AuthorizedFeedController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val token = request.getHeader("Authorization")
        return response.datastarStream(
            streamlord,
            request,
            authorization = StreamAuthorization(every = 10.seconds) { sessions.isValid(token) },
        ) {
            ticks.collect { tick -> patchSignals("tick" to tick) }
        }
    }
}
```

The check must look something up each time, as `sessions.isValid` does; a value read before the
stream never changes. If the check says no, the stream ends. On Spring WebMVC the check may run on a
`Dispatchers.IO` thread, without the request's thread-locals such as Spring Security's context, so
read what it needs before the stream opens, as `token` is here. WebFlux has no Streamlord stream to
check; check inside your flow.

## Cache a one-off answer

A stream is never cached, but one `text/html` answer from `respondElements` or `datastarElements`
can be: a page of a table, which stays the same until your data changes. The first answer carries a
version, the ETag, and tells the browser to ask before reusing it:

```text
HTTP/1.1 200 OK
Cache-Control: private, no-cache
ETag: "v42-2"
```

Next time the browser sends that version, and if nothing changed the server answers `304 Not
Modified` with no body. Here `orders.version(page)` is cheap and changes whenever anyone adds,
changes or deletes a row, and `orders.page(page)` is the expensive read:

```kotlin tab="Ktor" group=etag label="Framework" sample=declarations
import io.ktor.http.HttpHeaders
import io.ktor.http.content.EntityTagVersion
import io.ktor.http.content.VersionCheckResult
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.orderRoutes(orders: Orders) {
    get("/orders") {
        val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 1
        val etag = "\"${orders.version(page)}\""
        call.response.header(HttpHeaders.CacheControl, "private, no-cache")
        call.response.header(HttpHeaders.ETag, etag)
        val check =
            runCatching { EntityTagVersion(etag).check(call.request.headers) }
                .getOrDefault(VersionCheckResult.OK)
        if (check != VersionCheckResult.OK) {
            call.respond(check.statusCode)
            return@get
        }
        call.respondElements(orderTable(orders.page(page), page))
    }
}
```

```kotlin tab="Spring WebMVC" group=etag sample=declarations
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest

@RestController
class OrderController(
    private val orders: Orders,
) {
    @GetMapping("/orders")
    fun list(
        @RequestParam(defaultValue = "1") page: Int,
        request: WebRequest,
        response: HttpServletResponse,
    ): ResponseEntity<String>? {
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noCache().cachePrivate().headerValue)
        if (request.checkNotModified(orders.version(page))) return null
        return datastarElements(orderTable(orders.page(page), page))
    }
}
```

```kotlin tab="Spring WebFlux" group=etag sample=declarations
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange

@RestController
class OrderFluxController(
    private val orders: Orders,
) {
    @GetMapping("/orders")
    fun list(
        @RequestParam(defaultValue = "1") page: Int,
        exchange: ServerWebExchange,
    ): ResponseEntity<String>? {
        exchange.response.headers.setCacheControl(CacheControl.noCache().cachePrivate())
        if (exchange.checkNotModified(orders.version(page))) return null
        return datastarElements(orderTable(orders.page(page), page))
    }
}
```

Set `Cache-Control` before the check, so the `304` carries it too. Ktor refuses a version with a
space or a quote, and throws on a malformed `If-None-Match`, hence `runCatching`. Do not use
Spring's `ShallowEtagHeaderFilter` or Ktor's `ConditionalHeaders` here: they build the table on
every request. A Ktor `CachingHeaders` rule keyed on the content type misses the `304`, and an
app-wide one reaches the streams.

A `@get` puts the page's signals in its URL, and the browser caches by URL, so send only the signals
the answer depends on:

```kotlin tab="kotlinx.html DSL" group=filter label="Markup style" sample=html
button {
    dataOnClick(get("/orders?page=2") { filterSignals = SignalFilter.exclude(".*") })
    +"Page 2"
}
```

```html tab="Template" group=filter
<button data-on:click="@get('/orders?page=2', {filterSignals: {exclude: /.*/}})">Page 2</button>
```

To set signals from such an answer, add an element that sets them and removes itself:

```kotlin tab="kotlinx.html DSL" group=plainsignals label="Markup style" sample=declarations
fun TagConsumer<*>.ordersSignals(page: Int) {
    div {
        hidden = true
        dataInit(statements(set("orders.page", page), "el.remove()"))
    }
}
```

```html tab="Template" group=plainsignals
<div hidden data-page="{{ page }}" data-init="$orders.page = Number(el.dataset.page); el.remove()"></div>
```

Not `data-signals`: an attribute whose value has not changed does not run again on a patch.
