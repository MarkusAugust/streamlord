---
title: "Production"
description: "What a stream needs before it goes live: reconnects, heartbeats, proxies, deploys and access checks; and how to cache an answer that is not a stream."
---

> *A stream that stops when no one is watching was never a stream. It was a message.*
>
> Gorvek of Bonereach

A stream that stays open meets things a normal request never does: a hidden tab, a dropped
connection, a proxy that closes quiet connections, a deploy. Go through this page before a stream
goes live.

## Keep the stream when the tab is hidden

`@get` closes its stream while the page is hidden, and opens a new one when the reader comes back.
To keep it open, say so where you open it:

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

It waits 1 second before the first retry and doubles the wait up to 30 seconds. It counts retries
over the whole life of the action, even when the reconnects in between worked, and gives up after
10. A stream meant to live through many dropped connections or deploys needs a higher count:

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

Give each event an id. When Datastar reconnects, it sends the last id it saw in the
`last-event-id` header, and your handler starts after it:

```kotlin sample=ktor-routing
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

On Spring, read the same header from the request.

## Heartbeats

A proxy closes a connection that has been quiet too long. So a Streamlord stream that has sent
nothing gets a small keep-alive comment after 5 seconds, and after that one each time 30 seconds
pass with nothing sent. Datastar ignores it, and the proxy sees
traffic. Set the interval below your proxy's timeout:

```kotlin tab="Ktor" group=heartbeat label="Framework" sample=ktor-application
install(StreamlordPlugin) { heartbeat = 15.seconds }
```

```kotlin tab="Spring WebMVC" group=heartbeat sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), heartbeat = 15.seconds)
```

On WebFlux, add the keep-alive yourself, as [Spring](/spring/#webflux) shows.

## Check the proxy

Open the stream from outside, the way a reader would:

```text
curl -N https://your.site/feed
```

Events should print one at a time. If nothing prints until the stream ends, a proxy is holding
them back. Streamlord sends `X-Accel-Buffering: no`, which tells nginx not to hold them; in your
own nginx configuration the same is `proxy_buffering off;`. Set the proxy's read timeout above
your heartbeat.

## Compression

A view that sends a whole region again on every change repeats most of its markup. Gzip makes that
cheap:

```kotlin tab="Ktor" group=compress label="Framework" sample=ktor-application
install(StreamlordPlugin) { compress = true }
```

```kotlin tab="Spring WebMVC" group=compress sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper), compress = true)
```

On Spring, pass the request to `datastarStream`, so it can see that the browser accepts gzip. Do
not compress a stream that carries a secret beside text someone else can choose.

## Deploys and connections

A deploy cuts every open stream, and Datastar reconnects each reader to the new instance. Each
deploy uses one of the action's retries, so set `retryMaxCount` above the number of deploys a page
may live through.

Over HTTP/1.1 a browser opens at most six connections to one site, across all its tabs, and an open
stream holds one for its whole life. Serve over HTTP/2, or keep to one or two streams per page.

On Spring WebMVC each open stream also holds a thread: see [Spring](/spring/#keep-a-stream-open).

## Check access while a stream runs

A stream is allowed once and may then run for hours. Pass a `StreamAuthorisation`, and Streamlord
asks your check again before it writes, once `every` has passed:

```kotlin tab="Ktor" group=authorise label="Framework" sample=ktor-routing
get("/feed") {
    val token = call.request.headers["Authorization"]

    call.respondDatastar(
        authorisation = StreamAuthorisation(every = 10.seconds) { sessions.isValid(token) },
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
        val token = request.getHeader("Authorization")
        return response.datastarStream(
            streamlord,
            request,
            authorisation = StreamAuthorisation(every = 10.seconds) { sessions.isValid(token) },
        ) {
            ticks.collect { tick -> patchSignals("tick" to tick) }
        }
    }
}
```

The check must look something up each time it is asked, as `sessions.isValid` does here; a value
read once before the stream never changes. If the check says no, the stream ends. On Spring
WebMVC the heartbeat asks it, and runs `onRefused`, on a thread of `Dispatchers.IO`, without the
request's thread-locals, so Spring Security's context is not there: read what the check needs
before the stream opens, as `token` is read here. WebFlux has no Streamlord stream to check, so check inside
your flow there.

## Cache a one-off answer

A stream is never cached. An answer that is not a stream, one `text/html` body from
`respondElements` or `datastarElements`, can be. That pays off for something like a page of a table,
which stays the same until your data changes.

It works with two headers. The first answer carries a version, the ETag, and says the browser must
ask before it reuses the answer:

```text
HTTP/1.1 200 OK
Cache-Control: private, no-cache
ETag: "v42-2"
```

Next time, the browser sends the version it holds. If nothing has changed, the server answers
`304 Not Modified` with no body, and the browser uses what it kept. Set the headers like this, where
`orders.version(page)` is cheap and `orders.page(page)` is the expensive read:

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

Datastar sends the page's signals in the URL of a `@get`, and the browser caches by URL. So leave
out the signals the answer does not depend on, or nothing is reused:

```kotlin tab="kotlinx.html DSL" group=filter label="Markup style" sample=html
button {
    dataOnClick(get("/orders?page=2") { filterSignals = SignalFilter.exclude(".*") })
    +"Page 2"
}
```

```kotlin tab="String" group=filter sample=declarations
val pageTwoButton =
    """<button data-on:click="@get('/orders?page=2', {filterSignals: {exclude: /.*/}})">Page 2</button>"""
```

```html tab="Template" group=filter
<button data-on:click="@get('/orders?page=2', {filterSignals: {exclude: /.*/}})">Page 2</button>
```

An answer like this can also set signals. Put an element in the HTML that sets them and then
removes itself:

```kotlin tab="kotlinx.html DSL" group=plainsignals label="Markup style" sample=declarations
fun TagConsumer<*>.ordersSignals(page: Int) {
    div {
        hidden = true
        dataInit(statements(set("orders.page", page), "el.remove()"))
    }
}
```

```kotlin tab="String" group=plainsignals sample=declarations
fun ordersSignalsHtml(page: Int): String =
    $$"""<div hidden data-init="$orders.page = $$page; el.remove()"></div>"""
```

```html tab="Template" group=plainsignals
<div hidden data-page="{{ page }}" data-init="$orders.page = Number(el.dataset.page); el.remove()"></div>
```

Do not use `data-signals` for this. When the page is updated in place, an attribute whose value has
not changed does not run again.
