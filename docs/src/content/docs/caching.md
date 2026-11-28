---
title: "Cache a one-off answer"
description: "Answer a table as plain HTML with an ETag, and the browser keeps it and asks before it uses it again."
---

> *What I have taken, I keep. What I keep, I do not carry up the hill twice.*
>
> Gorvek of Bonereach

A one-off answer is a response that is not a stream: one `text/html` body that ends when it is sent.
A stream is not cached: every stream Streamlord builds carries `Cache-Control: no-cache`, because
Datastar's SDK specification requires it. An answer that stays the same until your data changes,
such as a page of a table, goes out as one `text/html` body instead, `respondElements` in Ktor and
`datastarElements` in Spring. Streamlord sets no cache header on it. These are the ones to set;
the [live page](/live/#caching) runs it against the deployed service.

## What goes over the wire

An ETag is a standard HTTP header that names the version of the answer the server holds. The first
answer carries it:

```text
HTTP/1.1 200 OK
Content-Type: text/html; charset=utf-8
Cache-Control: private, no-cache
ETag: "v42-2"

<table id="orders">…</table>
```

Datastar patches the body in as it would the elements of a stream, and the browser caches it like
any other response, since `@get` calls the browser's own `fetch` and sets no cache mode of its own.
An ETag is a short text in double quotes, such as `"v42-2"`, of letters, digits and punctuation,
with no space and no quote inside. The browser's own cache keeps it with the answer and sends it
back, and the server only asks whether it is the one it would send now.
[MDN](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/ETag) has the details.

`no-cache` does not stop the browser from keeping the table: it says it has to ask before it uses
it again. `private` keeps it out of a shared cache, which is right for anything that belongs to a
signed-in user. The next time the page asks for the same URL, the browser adds the tag it holds:

```text
GET /orders?page=2&datastar=%7B%7D
If-None-Match: "v42-2"
```

`datastar=%7B%7D` is an empty set of signals, which is what the filter in the
[next section](#which-signals-go-in-the-url) leaves. If nothing changed, the server answers
without a body:

```text
HTTP/1.1 304 Not Modified
Cache-Control: private, no-cache
ETag: "v42-2"
```

The browser hands Datastar the table it kept, as a `200`. The `304` has to carry the same `ETag` and
`Cache-Control` as the `200`, and the adapters below do. The version has to be cheaper than the
rows: a counter you raise on every write is the simplest. The rules for a good tag are in
[the depth page](/caching-in-depth/#what-the-tag-has-to-cover). An answer that also sets signals
carries them in its HTML; [Read and write signals](/caching/#signals-in-a-plain-answer) shows the way
that does not fail quietly.

## Signals in a plain answer

A plain answer can set signals too. Put an element in the HTML that sets them and then removes
itself:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=declarations
fun TagConsumer<*>.ordersSignals(page: Int) {
    div {
        hidden = true
        dataInit(statements(set("orders.page", page), "el.remove()"))
    }
}
```

```kotlin tab="String" group=markup sample=declarations
fun ordersSignalsHtml(page: Int): String =
    $$"""<div hidden data-init="$orders.page = $$page; el.remove()"></div>"""
```

```html tab="Template" group=markup
<div hidden data-page="{{ page }}" data-init="$orders.page = Number(el.dataset.page); el.remove()"></div>
```

`data-init` runs once when the element appears, and the element then removes itself, so the next
answer sets the signal again. Do not use `data-signals` for this: when the page is updated in
place, an attribute whose value has not changed does not run again.

## Which signals go in the URL

`@get` sends the signals in the query string, and the browser keys its cache on the URL, so once a
field on the page has changed, nothing is reused. Leave out the signals the answer does not depend
on:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=html
button {
    dataOnClick(get("/orders?page=2") { filterSignals = SignalFilter.exclude(".*") })
    +"Page 2"
}
```

```kotlin tab="String" group=markup sample=declarations
val pageTwoButton =
    """<button data-on:click="@get('/orders?page=2', {filterSignals: {exclude: /.*/}})">Page 2</button>"""
```

```html tab="Template" group=markup
<button data-on:click="@get('/orders?page=2', {filterSignals: {exclude: /.*/}})">Page 2</button>
```

The query string then holds `datastar=%7B%7D`, the same on every press. If the answer does depend
on a signal, such as a sort order, send that one and no other with
`{filterSignals: {include: /^sort$/}}`. When presses can come fast, send the page as a signal too;
why is in [the depth page](/caching-in-depth/#sorting-and-fast-presses).

## Set the headers on each adapter

`Orders` stands for your repository: `version(page)` is the cheap question, `page(page)` the
expensive one. Set both headers before the check, so the `304` carries them too.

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

On Ktor, `EntityTagVersion` comes with Ktor, and `runCatching` reads a header it cannot parse as no
match; more in [the depth page](/caching-in-depth/#ktor-entity-tags). On WebMVC, `checkNotModified`
compares the tag, sets the `ETag`, and on a match answers `304` by itself; returning `null` tells
Spring the response is done. Set `Cache-Control` on the servlet response before the check, as above,
or the `304` lacks it. WebFlux has the same shape on the exchange: the header first, then the check.

## What caching saves

| Headers on the answer | Always current | What reaches your server |
| --- | --- | --- |
| none | yes | every request, built and sent in full |
| `no-cache` and an ETag | yes | every request, built and sent only when it changed |
| `private, max-age` | no | nothing until it runs out |
| `public, max-age`, behind a CDN | no | one request per max-age, for everyone |

An ETag does not spare the server the request. It spares it the work: reading the rows, writing the
markup and sending what it wrote. Only `max-age` keeps requests from reaching the server at all,
and it pays for that in data that can be out of date; see [ETag or max-age](#etag-or-max-age).

## ETag or max-age

`max-age` lets the browser use what it kept without asking at all:

```text
Cache-Control: private, max-age=30
```

For thirty seconds nothing leaves the browser, and a change on the server is not seen until the
time runs out, the user's own change included. So for data your users change, use `no-cache` and an
ETag: always current, and nearly free when nothing changed. Use `max-age` for what seldom changes,
a product list or a list of countries, and `public` instead of `private` when it is the same for
everyone, so a CDN can keep it too. The two combine: `private, max-age=10` with an ETag is used as
it is for ten seconds and asked about after that.

Not every answer is worth a tag. Leave it out when the answer is cheap to build, since a `304` then
saves next to nothing and the version is one more thing to keep right. Leave it out when the data
changes on nearly every request, since the tag never matches and each answer pays for the check as
well. And leave it out when the answer depends on so much that the tag costs as much to work out as
the table: a stream, or no cache at all, is the honest answer there.

Spring's `ShallowEtagHeaderFilter`, Ktor's `ConditionalHeaders` and Ktor's `CachingHeaders` look as
if they did this for you, and none does the whole job; what each one does, tried by hand, is in
[the depth page](/caching-in-depth/#what-the-plugins-do-not-do).
