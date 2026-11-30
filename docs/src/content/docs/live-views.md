---
title: "Live views and loading indicators"
description: "Show that a request is on its way, keep a page up to date from state the server owns, and keep the address bar in step."
---

> *A man who goes quiet in the middle of a fight is either dead or thinking. Say which.*
>
> Gorvek of Bonereach

## Show that a request is running

A reader who presses a button and sees nothing presses it again. `data-indicator` sets a signal
`true` while the button's request runs, and `false` when it is done:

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

- The last part of the signal name starts with `_`, so it is never sent to the server.
- The message starts `hidden`, not `style="display: none"`, which a strict CSP refuses, so nobody
  sees it before Datastar has read the page. `data-attr:hidden` then shows it while the signal is
  `true`. If a class on it sets `display`, add `.x[hidden] { display: none }`.
- The signal follows its own element's requests only; another button's request does not turn it on.

For a stream, "done" means closed, so in a live view an indicator on the view never goes out, and
one on a command goes out too early: add a class to the element the view renders, which its next
render takes off.

## A live view

In a live view the server owns the state and the page shows it, with two kinds of request:

- **The view** is one stream per page. It opens with the page, stays open, and sends the state
  again on every change.
- **A command** is a short request that changes the state. It answers `204`, and the view shows
  the change.

Every tab then sees every change, whichever tab made it. A counter any reader can raise:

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

`sendLatest` sends the state at once and again on every change. Of changes that arrive together it
sends only the newest, and it skips a send identical to the last. So render the whole region every
time, and Datastar works out what changed.

Four rules keep the view working:

- **Patch inside the element that opens the stream.** `#view` carries `data-init`, and the patch
  goes into it with `INNER`. Patching `#view` itself, a patch without its `data-init` would close
  the stream, and a `replace` would rerun `data-init` and reconnect on every patch.
- **Use `requestCancellation = CLEANUP`.** The stream then closes when its element leaves.
- **Let only the view change its region.** Commands answer `204` and leave the page alone: the view
  skips a render identical to its last, so their change would stay.
- **Send the whole state, not the change.** A reconnecting reader then gets the whole region back,
  and passing the `last-event-id` header as `resumeFrom` sends nothing for an unchanged state.

Each open stream holds a connection, and over HTTP/1.1 a browser allows six per site across all its
tabs: serve over HTTP/2 or keep to one stream per page.

## Keep the address bar in step

A server that owns a search also owns its URL. One route answers two ways: a normal request, from
a bookmark or a reload, gets the whole page, and a Datastar request the new results and URL:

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

`replaceUrl` leaves the history alone, so typing does not fill the Back button. Use `pushUrl` for a
step the reader may go back from. Back then changes the URL without a reload, so ask the server for
the page the URL names. Answer without pushing the URL again, and patch all it names, the search
box too:

```kotlin sample=html
div {
    dataOn("popstate", "@get(location.pathname + location.search)") { window = true }
}
```

The [live demo](/live/) runs one you can try.
