---
title: "Read and write signals"
description: "How the page sends its signals to your server, how you read them, and how you send them back."
---

In [your first stream](/first-stream/) the server sent a signal to the page. This page goes the
other way too: the page sends its signals, and your server reads them.

## Where they come from

Every request Datastar sends carries the page's signals as JSON. For a `GET` or a `DELETE` they
go in the URL, and for the other methods they go in the body. You do not have to care which: one
call reads them either way. A `@post`, `@put`, `@patch` or `@query` with `contentType: 'form'`
sends a form, not JSON, so reading signals from it throws `SignalsMediaTypeException`, which you
answer with a `415`, as [Security](/security/#bounded-input) shows.

To fill a signal from the page, bind it to an input with `data-bind`:

```html
<input data-bind:title />
<button data-on:click="@post('/quests')">Add</button>
<p id="quest-error"></p>
<ul id="quests"></ul>
```

`data-bind:title` keeps the signal `title` equal to what is typed in the input. When the button
is clicked, `@post` sends it to `/quests`.

## A form

The server reads `title`, checks it, and answers:

```kotlin tab="Ktor" group=formread label="Framework" sample=ktor-routing
post("/quests") {
    val title = call.readSignals().string("title").orEmpty().trim()
    call.respondDatastar {
        if (title.isEmpty()) {
            patchElements { p { id = "quest-error"; +"Name the quest first." } }
        } else {
            patchElements(selector = "#quests", mode = ElementPatchMode.APPEND) { li { +title } }
            patchElements { p { id = "quest-error" } }
            patchSignals("title" to "")
        }
    }
}
```

```kotlin tab="Spring WebMVC" group=formread sample=spring-controller
@RestController
class QuestController(private val streamlord: Streamlord) {
    @PostMapping("/quests")
    fun add(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val title = request.readSignals(streamlord).string("title").orEmpty().trim()
        return response.datastarStream(streamlord, request) {
            if (title.isEmpty()) {
                patchElements { p { id = "quest-error"; +"Name the quest first." } }
            } else {
                patchElements(selector = "#quests", mode = ElementPatchMode.APPEND) { li { +title } }
                patchElements { p { id = "quest-error" } }
                patchSignals("title" to "")
            }
        }
    }
}
```

What happens:

- `readSignals()` reads the signals that came with the request.
- `.string("title")` gives the value of `title`. It gives `null` if the page did not send it, or
  sent something that is not a string.
- An empty title puts a message in `#quest-error`.
- Any other title is added to the list, and the message is cleared.

There are readers for the other types too: `int`, `long`, `double`, `decimal` (a `BigDecimal`,
imported from `io.github.markusaugust.streamlord.core.json`) and `boolean`. `obj` and `array` read
an object or a list. For a value inside an object, use `obj("address")?.string("city")`, or
`path("address", "city")` for the raw JSON value. `has("title")` tells you whether the page sent
the signal at all, also when its value is `null`.

## Patching signals back

The last line of the route, `patchSignals("title" to "")`, sends a new value for `title` back to
the page. The input is bound to `title`, so it empties too.

To remove a signal from the page, send `null`:

```kotlin sample=stream
patchSignals("draft" to null)
```

## Signals that stay in the browser

Some values only matter in the page, such as whether a menu is open. Start the name with an
underscore, and Datastar never sends it to the server:

```html
<div data-signals="{_menuOpen: false, query: ''}">
  <button data-on:click="$_menuOpen = !$_menuOpen">Menu</button>
  <input data-bind:query />
  <button data-on:click="@post('/search')">Search</button>
</div>
```

The search request carries `query` and nothing else. The less the page sends, the less your
server has to distrust.

## With a codec

Reading values one by one is often enough. When a handler reads several, you can read them into a
data class of your own instead. That needs a codec, a module that turns JSON into your class. Add
the one for the JSON library you already use, as [Install](/install/#later-if-you-need-it) shows,
and set it once:

```kotlin tab="Ktor" group=codec label="Framework" sample=ktor-application
install(StreamlordPlugin) { codec = KotlinxSignalsCodec() }
```

```kotlin tab="Spring WebMVC" group=codec sample=spring
@Bean
fun streamlord(mapper: tools.jackson.databind.ObjectMapper): Streamlord =
    Streamlord(codec = JacksonSignalsCodec(mapper))
```

Then describe the signals the handler accepts, and read them:

```kotlin sample=declarations
@Serializable
data class SearchSignals(val query: String = "", val page: Int = 1)
```

```kotlin tab="Ktor" group=classread label="Framework" sample=ktor-routing
post("/search") {
    val signals = call.readSignalsOr(SearchSignals())
    val hits = repository.search(signals.query)
}
```

```kotlin tab="Spring WebMVC" group=classread sample=spring-controller
@RestController
class ClassSignalsController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    fun search(request: HttpServletRequest): String {
        val signals = request.readSignalsOr(SearchSignals(), streamlord)
        val hits = repository.search(signals.query)
        return hits.toString()
    }
}
```

Give every field a default. The browser only sends the signals it has, so a missing one takes the
default. `readSignalsOr` returns the whole default when the request carried no signals.

## Names

Write signal names in camelCase, such as `heroName`.

Take care when the name is part of an attribute's name, as in `data-bind:heroName`. The browser
turns attribute names into lowercase, so that becomes the signal `heroname`.
Write it with a hyphen instead, `data-bind:hero-name`, and Datastar turns it back into
`heroName`. Or put the name in the value, `data-bind="heroName"`, where the browser leaves it
alone. The kotlinx.html DSL picks the right form for you.

## The size limit

Signals larger than 1 MiB are refused with `SignalsTooLargeException`, which you answer with a
`413`, as [Security](/security/#bounded-input) shows. Change the limit with `maxSignalsSize`, in
bytes for a body:

```kotlin sample=statements
val streamlord = Streamlord(maxSignalsSize = 4096)
```

Signals in the URL of a `GET` or a `DELETE` hit the server's own limit on the request line long
before 1 MiB: about 4 KiB on Netty, 8 KiB on CIO, Tomcat and Jetty. The server answers `400`, `414`
or `431`, which Datastar does not retry by default. Send large signals with `@post`.
