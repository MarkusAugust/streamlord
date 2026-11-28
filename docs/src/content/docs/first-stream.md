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

- **A [signal](/words/#signal)** is a named value in the browser, such as `$count`. The elements bound to it update
  when it changes.
- **A `data-*` attribute** is how an element joins in. `data-text="$count"` shows a signal, and
  `data-on:click="@get('/feed')"` asks the server for a [stream](/words/#stream) when the element is clicked.
- **A stream of [events](/words/#event)** is what the server sends back. It has two kinds of
  event: one [patches](/words/#patch) elements into the page, and the other patches signals.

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

`li { +"A new head hangs on the wall" }` is kotlinx.html: inside a tag, its `+` adds the string as
text, escaped, so a `<` in it reaches the page as `&lt;`. `selector = "#feed"` names the element
the [patch](/words/#patch) is aimed at, and `mode = ElementPatchMode.APPEND` adds the `<li>` after
that element's last child, so what the list already holds stays.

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

<details>
<summary>The whole file, for Spring WebMVC</summary>

It needs `spring-boot-starter-webmvc` from Spring Boot 4 beside `streamlord-spring` and
`streamlord-html`. Put `index.html` under `src/main/resources/static/`, run `main`, and open `/`
on the port Boot names in its log.

```kotlin sample=file
package gallowmark

import io.github.markusaugust.streamlord.core.application.Streamlord
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.html.patchElements
import io.github.markusaugust.streamlord.spring.datastarStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kotlinx.html.li
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody

@SpringBootApplication(proxyBeanMethods = false)
class GallowmarkApplication {
    @Bean
    fun streamlord(): Streamlord = Streamlord()
}

@RestController
class FeedController(private val streamlord: Streamlord) {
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

fun main(args: Array<String>) {
    runApplication<GallowmarkApplication>(*args)
}
```

`proxyBeanMethods = false` lets Spring use the class as it is, `final`, so the file needs no
Kotlin compiler plugin for Spring.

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
that your server can patch in the same stream. Put a signal on the page:

```html
<p>Heads on the wall: <span data-text="$heads"></span></p>
<button data-show="$heads > 0">Count them</button>
```

`$heads` reads a signal the server has not set yet, so Datastar creates it as an empty string:
the span shows nothing and the button stays hidden, since `'' > 0` is false. Patch it in the same
stream:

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

Now the span reads 13 and the button appears. You never wrote a line of JavaScript, and the server never
learned what the page looks like.

The same two calls, with the text and the count yours to choose, run on the live service:

```kotlin run=feed
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +text }
}
patchSignals("heads" to heads)
```

## Make it live

A stream does not have to close. Hand `respondDatastar` a `Flow` of events instead of a block,
and the response stays open for as long as the flow produces. This one counts up once a second and
never ends:

```kotlin sample=file
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.seconds

val headCount: Flow<Int> =
    flow {
        var count = 13
        while (true) {
            emit(count++)
            delay(1.seconds)
        }
    }
```

The page asks for the stream as it loads, with `data-init`:

```html
<p data-init="@get('/heads')">Heads on the wall: <span id="heads"></span></p>
```

The route maps each number to an element patch:

```kotlin tab="Ktor" group=live label="Framework" sample=file
import io.github.markusaugust.streamlord.html.patchElements
import io.github.markusaugust.streamlord.ktor.respondDatastar
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.flow.map
import kotlinx.html.id
import kotlinx.html.span

fun Route.heads() {
    get("/heads") {
        call.respondDatastar(
            headCount.map { n -> patchElements { span { id = "heads"; +"$n" } } },
        )
    }
}
```

```kotlin tab="Spring WebMVC" group=live sample=file
import io.github.markusaugust.streamlord.core.application.Streamlord
import io.github.markusaugust.streamlord.html.patchElements
import io.github.markusaugust.streamlord.spring.datastarStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kotlinx.coroutines.flow.map
import kotlinx.html.id
import kotlinx.html.span
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody
import kotlin.time.Duration

@RestController
class HeadsController(private val streamlord: Streamlord) {
    @GetMapping("/heads")
    fun heads(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(
            headCount.map { n -> patchElements { span { id = "heads"; +"$n" } } },
            streamlord,
            request,
            timeout = Duration.INFINITE,
        )
}
```

```kotlin tab="Spring WebFlux" group=live sample=file
import io.github.markusaugust.streamlord.core.application.Streamlord
import io.github.markusaugust.streamlord.html.patchElements
import io.github.markusaugust.streamlord.spring.asDatastarResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.html.id
import kotlinx.html.span
import org.springframework.http.ResponseEntity
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class FluxHeadsController(private val streamlord: Streamlord) {
    @GetMapping("/heads")
    fun heads(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        headCount
            .map { n -> patchElements { span { id = "heads"; +"$n" } } }
            .asDatastarResponse(streamlord)
}
```

Each patch has no selector, so Datastar finds `<span id="heads">` by its `id` and
[morphs](/words/#morph) it. On Spring WebMVC, `timeout = Duration.INFINITE` keeps Spring from
ending the stream after its async timeout; [Streams that stay open](/spring-webmvc/#streams-that-stay-open)
says why, and what each open stream holds. On Ktor, what happens when the reader leaves
is in [When the client leaves](/ktor/#when-the-client-leaves).

## Where to go next

The same feed, three ways further:

- **Keep it open.** [Make it live](#make-it-live) keeps a stream open on a flow, which is how
  you build a counter, a progress bar or a live log. Reading signals back is on
  [Read and write signals](/signals/).
- **Test it.** [Testing](/testing/) opens with a test of this very route: it reads the response
  back and asserts the `<li>` and `heads` without a browser.
- **Catch the mistakes before they ship.** Write `"$heads"` in a Kotlin string and Kotlin
  takes it for itself. [The editors](/editors/) mark that as you type, and
  [the analysis](/analysis/) fails the build on it in CI. [Avoid the $ trap](/dollar-trap/) explains
  why it compiles at all.
