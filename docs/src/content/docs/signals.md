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
imported from `no.sobernetics.streamlord.core.json`) and `boolean`. `obj` and `array` read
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
    call.respondText(hits.toString())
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

## Signals from properties

The page names a signal, and the handler reads it into a class. The two have to agree, and with a
name in a string nothing checks that they do: `dataBind("qurey")` compiles, and the server reads
the default. In the kotlinx.html DSL you can name the signal by the property you read it into
instead:

```kotlin sample=html
input { dataBind(SearchSignals::query) }
span { dataText(signal(SearchSignals::page)) }
```

That writes `data-bind="query"` and `data-text="$page"`, the same as `dataBind("query")` and
`signal("page")`. A misspelled property does not compile, and a rename of the property in IntelliJ
renames the reference with it.

Every helper that takes a signal's name also takes a property: `signal`, `set`, `setExpr`,
`increment`, `decrement`, `toggle` and `not` among the expression helpers, and `dataBind`,
`dataSignals`, `dataComputed` and `dataIndicator` among the attributes.

### A nested signal

Join properties with `then` to reach a signal inside another:

```kotlin sample=declarations
@Serializable
data class Address(val city: String = "")

@Serializable
data class QuestSignals(
    val title: String = "",
    val reward: Int = 0,
    val open: Boolean = false,
    val address: Address = Address(),
)
```

```kotlin sample=html
input { dataBind(QuestSignals::address then Address::city) }
span { dataText(signal(QuestSignals::address then Address::city)) }
```

That is `data-bind="address.city"` and `$address.city`. Each step has to be a property of the class
the step before holds, so `QuestSignals::address then QuestSignals::title` does not compile. A
nullable property may lead on, as `address: Address?` would.

### Values of the property's type

Where a value goes with the name, it has to be of the property's type:

```kotlin sample=html
button {
    dataOnClick(statements(set(QuestSignals::title, "Ride out"), increment(QuestSignals::reward), toggle(QuestSignals::open)))
    +"Ride out"
}
```

`set(QuestSignals::reward, "ten")` does not compile, `increment` takes only a number and `toggle`
and `not` only a boolean, and so does `dataIndicator`. `set` takes a string, a boolean, an `Int`,
a `Long`, a `Double` or an enum, which it writes by its name, as a codec does. For a property of
another type, such as a list, use `setExpr` with the property and write the value as an
expression: `setExpr(QuestSignals::address, "{city: ''}")`.

### When the codec writes another name

The DSL writes the property's name as Kotlin has it. A codec that writes the property under
another name sends the handler a signal the page never declared:

```kotlin sample=none
@Serializable
data class Search(@SerialName("page_no") val page: Int = 0)

input { dataBind(Search::page) }   // binds "page", and the server reads "page_no"
```

The [check](/editors/#check-the-same-in-ci) and both editors refuse that, as
[`signal-property-renamed`](/messages/#signal-property-renamed), for `@SerialName` and
`@JsonProperty`. Write the name as a string there, `dataBind("page_no")`. A naming strategy set on
a Jackson mapper renames every property the same way, and the check cannot see it, so do not
name signals by property in a project that sets one.

The editors and the check read a property as they read the name: a page that binds
`SearchSignals::query` declares `query`, so a template that reads `$query` reads a signal the
project declares. To rename such a signal, rename the property with Kotlin's rename, which also
changes every `SearchSignals::query`. A template that reads `$query` keeps the old name, and the
editors then mark it as a signal the project does not declare, so you can change it there. The
editors' own rename of the signal says to rename the property instead.

`dataRef` and the filters of `SignalFilter` still take a string: a reference holds an element and
a filter a pattern, and neither is a property of a class the server reads.

## Names

Write signal names in camelCase, such as `heroName`.

Take care when the name is part of an attribute's name, as in `data-bind:heroName`. The browser
turns attribute names into lowercase, so that becomes the signal `heroname`.
Write it with a hyphen instead, `data-bind:hero-name`, and Datastar turns it back into
`heroName`. Or put the name in the value, `data-bind="heroName"`, where the browser leaves it
alone. The kotlinx.html DSL picks the right form for you.

## What declares a signal

The editors and the check count a signal as declared, for completion, go to declaration, rename and
[`unknown-signal`](/messages/#unknown-signal), where the project writes one of these:

- `data-signals` or `data-computed`, keyed, `data-signals:count="0"`, or as an object,
  `data-signals="{count: 0}"`;
- `data-bind`, `data-ref` or `data-indicator`, keyed, `data-bind:count`, or with the name as the
  value, `data-bind="count"`; and `data-match-media`, keyed;
- the DSL calls that write these, such as `dataSignals("count", "0")` or
  `dataBind(SearchSignals::query)`, and the helpers that assign one, `set`, `setExpr`, `toggle`, `increment` and `decrement`;
- a patch from the server, `patchSignals("count" to 0)`, or its JSON text;
- a property of a `@Serializable` signals class, and of another class where a page or a patch sends it;
- an assignment in an expression: `$count = 1`, `$count += 1`, `$count++` or `--$count`.

An assignment counts because Datastar creates a signal the first time an expression writes it, as
[its guide](https://data-star.dev/guide/reactive_signals) says. So `data-on:click="$open = !$open"`
gives the page `$open` without a `data-signals`, and go to declaration lands there. Datastar
creates a signal on a read too, holding `''`, but a read declares nothing here, so a misspelled
`$usrName` is still marked. In Kotlin an assignment counts only where the browser gets the `$`, as
in `"${'$'}count++"` or `$$"$count++"`.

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
