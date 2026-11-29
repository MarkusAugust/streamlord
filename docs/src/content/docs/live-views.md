---
title: "Live views and loading indicators"
description: "Show that a request is on its way, keep a page up to date from state the server owns, and keep the address bar in step."
---

> *A man who goes quiet in the middle of a fight is either dead or thinking. Say which.*
>
> Gorvek of Bonereach

## Show that a request is running

A reader who presses a button and sees nothing presses it again. `data-indicator` sets a signal
to `true` while the button's request is running, and back to `false` when it is done:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=declarations
fun FlowContent.archiveOrders() {
    button {
        dataIndicator("orders._archiving")
        dataOnClick(post("/orders/archive"))
        +"Archive"
    }
    p {
        hidden = true
        dataAttr("hidden", "!" + signal("orders._archiving"))
        +"Archiving…"
    }
}
```

```kotlin tab="String" group=markup sample=declarations
val archiveOrdersHtml =
    $$"""
    <button data-indicator="orders._archiving" data-on:click="@post('/orders/archive')">Archive</button>
    <p hidden data-attr:hidden="!$orders._archiving">Archiving…</p>
    """.trimIndent()
```

```html tab="Template" group=markup
<button data-indicator="orders._archiving" data-on:click="@post('/orders/archive')">Archive</button>
<p hidden data-attr:hidden="!$orders._archiving">Archiving…</p>
```

Three details:

- The last part of the signal name starts with `_`, so the signal stays in the browser and is never
  sent to the server.
- The message starts `hidden`, so nobody sees it before Datastar has read the page.
  `data-attr:hidden` then shows it while the signal is `true`.
- The signal follows the requests of its own element only. A request sent by another button does
  not turn it on.

For a stream, "done" means the stream has closed.

## A live view

In a live view the server owns the state, and the page only shows it. Two kinds of request do the
work:

- **The view** is one stream per page. It opens when the page loads, stays open, and sends the
  state again every time it changes.
- **A command** is a short request that changes the state. It answers with `204` and sends
  nothing. The view shows the change.

This way every tab showing the page sees every change, no matter which tab made it. Here is a
counter that any reader can raise:

```kotlin sample=declarations
val tally = kotlinx.coroutines.flow.MutableStateFlow(0)

fun tallyView(count: Int): List<DatastarEvent> =
    listOf(
        PatchElements(
            """<p id="tally">$count</p>""",
            selector = "#view",
            mode = ElementPatchMode.INNER,
        ),
    )
```

```kotlin sample=ktor-routing
get("/tally/view") {
    call.respondDatastar {
        val resumeFrom = call.request.headers["last-event-id"]
        sendLatest(
            tally,
            minInterval = 50.milliseconds,
            resumeFrom = resumeFrom,
        ) { tallyView(it) }
    }
}
post("/tally/increment") {
    tally.update { it + 1 }
    call.respond(HttpStatusCode.NoContent)
}
```

```kotlin sample=html
div {
    id = "view"
    dataInit(
        get("/tally/view") {
            requestCancellation = FetchOptions.RequestCancellation.CLEANUP
        },
    )
}
button {
    dataOnClick(post("/tally/increment"))
    +"One more"
}
```

`sendLatest` sends the state at once, and then again every time it changes. If several changes
arrive together it sends only the newest, and it skips a send that would be the same as the last
one. So you can render the whole region every time, and Datastar works out what changed.

Four rules keep the view working:

- **Patch inside the element that opens the stream.** `#view` carries `data-init`, and the patch
  goes into it with `INNER`. If you patched `#view` itself, a patch without its `data-init` would close the stream, and a
  `replace` would run `data-init` again on every patch and reconnect over and over.
- **Use `requestCancellation = CLEANUP`.** Then the stream closes when its element leaves the
  page.
- **Let only the view change its region.** Commands answer `204` and leave the page alone.
- **Send the whole state, not the change.** A reader whose connection dropped then gets the whole
  region back when it reconnects. Passing the `last-event-id` header as `resumeFrom` lets a
  reconnect to an unchanged state send nothing at all.

Each open stream holds one connection. Over HTTP/1.1 a browser allows only six per site, across
all its tabs, so serve over HTTP/2 or keep to one stream per page.

## Keep the address bar in step

When the server owns a search or a filter, it also owns the URL that names it. One route can
answer two ways: a normal request, from a bookmark or a reload, gets the whole page, and a Datastar
request gets the new results and the new URL:

```kotlin sample=declarations
fun searchUrl(query: String): String =
    "/search?q=" + java.net.URLEncoder.encode(query, Charsets.UTF_8)

fun searchResults(query: String): Html =
    interpolate { """<ul id="results"><li>Results for ${+query}</li></ul>""" }

fun searchPage(results: Html): String =
    "<!doctype html><html><body>$results</body></html>"
```

```kotlin sample=ktor-routing
get("/search") {
    val query = call.request.queryParameters["q"].orEmpty()

    if (!call.isDatastarRequest) {
        call.respondText(searchPage(searchResults(query)), ContentType.Text.Html)
        return@get
    }
    call.respondDatastar {
        patchElements(searchResults(query))
        patchSignals("q" to query)
        replaceUrl(searchUrl(query))
    }
}
```

The search box sends the query as `q`, the same parameter a bookmark carries:

```kotlin sample=html
input {
    id = "q"
    dataBind("q")
    dataOnInput($$"@get('/search?q=' + encodeURIComponent($q))") {
        debounce = 300.milliseconds
    }
}
```

`replaceUrl` changes the URL without adding to the history, so typing does not fill the Back
button. Use `pushUrl` instead for a step the reader should be able to go back from. After
`pushUrl`, the Back button changes the URL without reloading the page, so ask the server for the
page the URL names:

```kotlin sample=html
div {
    dataOn("popstate", "@get(location.pathname + location.search)") { window = true }
}
```

The [live demo](/live/) runs a live view you can try.
