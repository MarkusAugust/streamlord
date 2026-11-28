---
title: "Send your first stream"
description: "From an empty route to a patched element, and the bytes in between."
---

> *Sit. Read. The stream was always yours to bend.*
>
> Sarn the Faceless

The smallest useful thing Streamlord does: a request arrives, the server sends HTML for part of
the page, and the browser puts it where you said.

Not installed yet? [Install Streamlord](/install/) first.

## Before the first code

[Datastar](https://data-star.dev/guide) is a small client library. The browser keeps a store of
signals, and attributes on your elements read and write them. The server never builds a client
application: it answers requests with events that change the page. Three ideas are enough to read
the first example. These two lines show the first two:

```html
<span data-text="$count"></span>
<button data-on:click="@get('/feed')">Load the feed</button>
```

- **A signal** is a named value in the browser, such as `$count`. The elements bound to it update
  when it changes.
- **A `data-*` attribute** is how an element joins in. `data-text="$count"` shows a signal, and
  `data-on:click="@get('/feed')"` asks the server for a stream when the element is clicked.
- **A stream of events** is what the server sends back. It has two kinds of event: one patches
  elements into the page (a script is one of those), and the other patches signals. A one-off
  answer can also be plain HTML, JSON or a script.

The [Datastar guide](https://data-star.dev/guide) covers the client in full. This page only needs
those three.

## The page

Datastar needs to be on the page, and something needs to ask for the stream. This is plain HTML;
no build step, no bundle of yours. Save it as `src/main/resources/static/index.html`:

```html
<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <title>Gallowmark feed</title>
    <script
      type="module"
      src="https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js"
    ></script>
  </head>
  <body>
    <button data-on:click="@get('/feed')">Load the feed</button>
    <ul id="feed"></ul>
  </body>
</html>
```

Ktor serves that file as a static resource:

```kotlin sample=declarations
import io.ktor.server.application.Application
import io.ktor.server.http.content.staticResources
import io.ktor.server.routing.routing

fun Application.pages() {
    routing {
        staticResources("/", "static")
    }
}
```

On Spring Boot, a file under `src/main/resources/static/` is served as it is, with nothing to add.

## The route

```kotlin tab="Ktor" group=route label="Framework" sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
            li { +"A new head hangs on the wall" }
        }
    }
}
```

```kotlin tab="Spring WebMVC" group=route sample=spring-controller
@Configuration
class StreamlordConfig {
    @Bean
    fun streamlord(): Streamlord = Streamlord()
}

@RestController
class FirstFeedController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(streamlord, request) {
            patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
                li { +"A new head hangs on the wall" }
            }
        }
}
```

On Spring the `Streamlord` bean is declared by you, since there is no auto-configuration;
[One bean, declared by you](/spring-webmvc/#one-bean-declared-by-you) adds a codec for signals as
data classes. `respondDatastar` (on Spring, `datastarStream`) opens a Server-Sent Events response, runs your
block, and closes when the block returns. Everything you call inside it writes one event.

<details>
<summary>The whole file, for Ktor</summary>

It needs `ktor-server-core` and `ktor-server-cio` beside `streamlord-ktor` and `streamlord-html`,
because the adapter does not bring Ktor.

```kotlin sample=file
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.html.patchElements
import io.github.markusaugust.streamlord.ktor.respondDatastar
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.html.li

fun main() {
    embeddedServer(CIO, port = 8080) {
        routing {
            staticResources("/", "static")
            get("/feed") {
                call.respondDatastar {
                    patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
                        li { +"A new head hangs on the wall" }
                    }
                }
            }
        }
    }.start(wait = true)
}
```

</details>

## What went over the wire

That route builds one event:

```kotlin wire=first-feed
PatchElements(
    elements = "<li>A new head hangs on the wall</li>",
    selector = "#feed",
    mode = ElementPatchMode.APPEND,
)
```

and this is exactly what the encoder makes of it:

```wire=first-feed
event: datastar-patch-elements
data: selector #feed
data: mode append
data: elements <li>A new head hangs on the wall</li>
```

That is the whole exchange. The browser appends the `<li>` to `#feed` and nothing else on the
page is touched. You will rarely construct a `PatchElements` yourself, since `patchElements { }` does
it for you, but it is the thing the protocol carries, and worth seeing once.

## Adding state

Elements are half of Datastar. The other half is signals: a small reactive store in the browser
that your server can patch in the same stream.

```kotlin sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
            li { +"A new head hangs on the wall" }
        }
        patchSignals("heads" to 13)
    }
}
```

Now `<span data-text="$heads"></span>` anywhere on the page reads 13, and a button with
`data-show="$heads > 0"` appears. You never wrote a line of JavaScript, and the server never
learned what the page looks like.

Run it: the button calls the live service; the result below was recorded when the page was
built. The same two calls, with the text and the count yours to choose:

```kotlin sample=none run=feed recorded=9cc0f7cb73ca
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +text }
}
patchSignals("heads" to heads)
```

## Where to go next

The same feed, three ways further:

- **Keep it open.** The stream above closes immediately. It does not have to: hand
  `respondDatastar` a `Flow` and it stays open for as long as the flow produces, which is how you
  build a counter, a progress bar or a live log. That, the plugin, and reading signals back are
  on the [Ktor](/ktor/) page, or [Spring WebMVC](/spring-webmvc/) if that is your realm.
- **Test it.** [Testing](/testing/) opens with a test of this very route: it reads the response
  back and asserts the `<li>` and `heads` without a browser.
- **Catch the mistakes before they ship.** Write `"$heads"` in a Kotlin string and Kotlin
  takes it for itself. [The editors](/editors/) mark that as you type, and
  [the analysis](/analysis/) fails the build on it in CI. [Avoid the $ trap](/dollar-trap/) explains
  why it compiles at all.
