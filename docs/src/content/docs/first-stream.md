---
title: "Send your first stream"
description: "Build the button from the introduction: click it, and the server adds a line to a list. Then let the server change a number, and keep a stream open."
---

> *Sit. Read. The stream was always yours to bend.*
>
> Sarn the Faceless

This page builds the example from the [introduction](/introduction/) one step at a time. It
assumes you have [installed Streamlord](/install/).

## 1. The page

Start with an HTML page. Save it as `src/main/resources/static/index.html`:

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

Two lines matter:

- `data-on:click="@get('/feed')"` means: when this button is clicked, send a GET request to
  `/feed`.
- `<ul id="feed">` is an empty list. The server will add lines to it.

Spring Boot serves a file in `src/main/resources/static/` with no extra code. On Ktor, add one
line to your routing:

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

## 2. The route

Now the server side. This route answers the button:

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

Read it from the outside in:

- `respondDatastar` starts the answer. On Spring it is called `datastarStream`. The answer is
  called a **stream**, because it can carry several instructions in a row. It ends when the block
  ends.
- `patchElements` is one instruction: put this HTML into the page. Datastar calls each
  instruction an **event**, and changing part of the page is called **patching** it.
- `selector = "#feed"` says which element to change: the list with `id="feed"`.
- `mode = ElementPatchMode.APPEND` says to add the new HTML at the end of the list. What the list
  already holds stays.
- `li { +"A new head hangs on the wall" }` writes the HTML with kotlinx.html. The `+` adds text to
  the `<li>`.

Click the button twice, and the list has two lines.

On Spring, declare the `Streamlord` bean yourself, as above. Without one, every call falls back
to `Streamlord.Default` and your settings are not used.

<details>
<summary>The whole file, for Ktor</summary>

Your build needs `ktor-server-core` and `ktor-server-cio` beside `streamlord-ktor` and
`streamlord-kotlinx-html`.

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

Your build needs `spring-boot-starter-webmvc` from Spring Boot 4 beside `streamlord-spring` and
`streamlord-kotlinx-html`. Run `main` and open the port Boot prints in its log.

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

`proxyBeanMethods = false` lets this file work without Kotlin's Spring compiler plugin.

</details>

## 3. What the browser receives

You never write this yourself, but it helps to see it once. This is the text the route sends:

<!-- Builds the transcript below; not shown.

```kotlin wire=first-feed
PatchElements(
    elements = "<li>A new head hangs on the wall</li>",
    selector = "#feed",
    mode = ElementPatchMode.APPEND,
)
```
-->

```wire=first-feed
event: datastar-patch-elements
data: selector #feed
data: mode append
data: elements <li>A new head hangs on the wall</li>
```

One event, four lines. Datastar reads them and adds the `<li>` to `#feed`. Nothing else on the
page changes.

## 4. Let the server change a value

Datastar can also keep values in the page. Such a value is called a **signal**, and you read it
by writing `$` before its name. Add these two lines to the page:

```html
<p>Heads on the wall: <span data-text="$heads"></span></p>
<button data-show="$heads > 0">Count them</button>
```

`data-text` shows the value of `$heads`. `data-show` shows the button only when `$heads` is more
than 0. Until the server sends a value, `$heads` is empty, so the span shows nothing and the
button is hidden.

Now send the value from the same route, with `patchSignals`:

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

Click the button, and the span reads 13 and the button appears. You wrote no JavaScript.

Try it here. Choose the text and the number, and run the same two calls on the live service:

```kotlin run=feed
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +text }
}
patchSignals("heads" to heads)
```

## 5. A stream that stays open

So far each stream ends as soon as its block ends. To keep updating the page, hand
`respondDatastar` a Kotlin `Flow` instead of a block. Every value the flow emits becomes one
event, and the stream stays open as long as the flow runs.

This flow counts up once a second, forever:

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

On the page, `data-init` sends the request as soon as the page loads, with no click:

```html
<p data-init="@get('/heads')">Heads on the wall: <span id="heads"></span></p>
```

The route turns each number into a small piece of HTML:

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

This time the patch has no selector. Datastar then looks for the element with the same `id`,
here `<span id="heads">`, and updates it in place. The number on the page goes up once a second.

On Spring WebMVC, `timeout = Duration.INFINITE` matters. Without it, Spring closes the stream
after its async timeout, which is 30 seconds on Tomcat.

## Next

- [Read and write signals](/signals/) shows how the server reads what the user types.
- [Test an endpoint](/testing/) tests this route without a browser.
- [Editors and CI](/editors/) catches mistakes in your Datastar code as you type.
