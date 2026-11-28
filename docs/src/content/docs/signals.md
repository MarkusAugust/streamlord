---
title: "Read and write signals"
description: "Read the browser's signals as a map or as your own data class, and write them back."
---

Signals are Datastar's store in the browser: a small reactive object it keeps, sends back with
requests and updates when you patch it. They reach your handler as JSON, and you read them by name
or into a class of your own.

## Without a codec

The built-in reader needs no dependency and no data class:

```kotlin tab="Ktor" group=plainread label="Framework" sample=ktor-routing
get("/page") {
    val signals = call.readSignals()

    val query = signals.string("search") ?: ""
    val page = signals.int("page") ?: 1
    val advanced = signals.boolean("advanced") ?: false
    val city = signals.path("address", "city")
}
```

```kotlin tab="Spring WebMVC" group=plainread sample=spring-controller
@RestController
class PlainSignalsController(private val streamlord: Streamlord) {
    @GetMapping("/page")
    fun page(request: HttpServletRequest): String {
        val signals = request.readSignals(streamlord)

        val query = signals.string("search") ?: ""
        val page = signals.int("page") ?: 1
        val advanced = signals.boolean("advanced") ?: false
        val city = signals.path("address", "city")
        return "$query $page $advanced $city"
    }
}
```

`Signals` has `string`, `int`, `long`, `double`, `decimal` for an exact `BigDecimal`, `boolean`,
`obj` for a nested object, `array` for a nested list, `has` to ask whether a key is there at all,
and `path` for reaching through several levels. Every accessor returns null rather than throwing,
because a signal the browser never set is a normal thing and not an error. For many endpoints that
is enough, since reading two fields does not need a class. [readSignals](/sdk-calls/#readsignals)
has the call.

## Where they come from

The protocol decides, and the adapters follow it: the `datastar` query parameter for `GET` and
`DELETE`, the request body for `POST`, `PUT`, `PATCH` and `QUERY`. You never write that rule down
yourself. A body must be declared `Content-Type: application/json`, as Datastar's client declares
every body it sends signals in. A body declared as anything else, or a body with no
`Content-Type`, is refused with `SignalsMediaTypeException`, which you map to 415 (Spring's
`StreamlordExceptionHandler` does; on Ktor, StatusPages), for the reason on
[Security](/security/#forms-from-other-sites).

## A form

The inputs bind signals, and the button posts them:

```html
<input data-bind:title />
<button data-on:click="@post('/quests')">Add</button>
<p id="quest-error"></p>
<ul id="quests"></ul>
```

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

`data-bind:title` keeps the signal `title` equal to what is typed, and `@post` sends it in the
body. An empty title gets the message in `#quest-error`. Any other is appended to the list, the
message is emptied, and `patchSignals("title" to "")` empties the signal and with it the input.

A form sent with `contentType: 'form'` carries its own fields, not signals:
`application/x-www-form-urlencoded`, or `multipart/form-data` when the form says
`enctype="multipart/form-data"`. `readSignals` refuses it with the same exception, and its message
says to read the fields as form parameters, which is all a handler for a form does:

```kotlin sample=html
form {
    dataOnSubmit(post("/quests") { contentType = FetchOptions.ContentType.FORM })
    input(name = "title")
    button { +"Add" }
}
```

```kotlin sample=ktor-routing
post("/quests") {
    val title = call.receiveParameters()["title"].orEmpty()
    call.respondDatastar {
        patchElements(interpolate { """<li id="quest">${+title}</li>""" })
    }
}
```

Spring takes the field with `@RequestParam` or `@ModelAttribute`, as
[Signals in depth](/signals-in-depth/#forms-on-spring-and-in-the-query-string) shows.

## With a codec

When the shape is worth naming, it takes three things: a codec installed once for the
application, a class that names the signals this handler accepts, and a read into that class. The
built-in reader cannot build a data class, so the codec comes first:

```kotlin sample=ktor-application
install(StreamlordPlugin) { codec = KotlinxSignalsCodec() }
```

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

On Spring the codec is the one bean that [Spring WebMVC](/spring-webmvc/#one-bean-declared-by-you)
declares.

The class is an ordinary `@Serializable` data class, and nothing about it is Streamlord's.
`signals` is a `SearchSignals`, so `signals.query` is a `String` the compiler knows about, and the
JSON never appears in your code. Defaults matter more than usual here, because the browser sends
only the signals it has: a page that never set `page` sends no `page`, and the default is what the
handler gets.
[readSignalsOr](/sdk-calls/#readsignalsor) returns the default and
[readSignals with a class](/sdk-calls/#readsignals-with-a-class) returns null when the request
carried no signals at all.

## Which codec

| Module | Codec | Use it when |
|---|---|---|
| `streamlord-json-kotlinx` | `KotlinxSignalsCodec` | your application already uses kotlinx.serialization |
| `streamlord-json-jackson` | `JacksonSignalsCodec` | Spring Boot 4, which ships Jackson 3 (`tools.jackson`) |
| `streamlord-json-jackson2` | `Jackson2SignalsCodec` | your application already uses Jackson 2 (`com.fasterxml`) |
| none | the built-in reader | you are happy reading by name |

The two Jackson modules exist because Jackson 3 moved package, and the wrong one compiles and
then fails at run time on an `ObjectMapper` that is not Spring's.

The codecs differ mostly in how strict they are: kotlinx refuses `{"page":3.7}` for an `Int`
where Jackson reads `3`. [Signals in depth](/signals-in-depth/#where-the-codecs-differ) has the
table of every case, and also numbers past 2^53 and the native image.

## Declaring them from the class

The page that sends the signals can declare them from the same class, so the names cannot drift
apart. `toJsonValue` hands the DSL a JSON object whose keys become the page's signals:

```kotlin sample=ktor-routing
get("/search") {
    call.respondElements(elements {
        div { dataSignals(call.streamlord.codec.toJsonValue(SearchSignals())) }
    })
}
```

That writes `data-signals="{&quot;query&quot;:&quot;&quot;,&quot;page&quot;:1}"`, the names `readSignalsOr(SearchSignals())`
reads. The codec chooses the names, so a `@SerialName` or a Jackson `@JsonProperty` reaches the
page too. Pass the value as a pair, `"search" to codec.toJsonValue(...)`, and the fields land
under `$search` instead, where a read into `SearchSignals` will not find them. `toJsonValue` lives
with the codec, in `io.github.markusaugust.streamlord.core.port.driven`. A `null` field declares
nothing, since the client holds no null, and
[what a declared class leaves out](/signals-in-depth/#what-a-declared-class-leaves-out) has the
rest. Keep the names in camelCase, as [Casing](/casing/) explains.

## Read only what the handler needs

The browser sends the whole store on every request, so a signal arriving at a handler is a body
from a stranger. The class you read into is where you decide what this handler accepts: a page may
carry fifteen signals while a handler that names two sees two, because the codecs ignore keys the
class does not name. Declare it per handler rather than once for the application, and the handler
documents its own input at the point of use.

An unread signal is harmless. The danger is a signal that is read and then trusted, which is why
the class is worth keeping small. The opposite failure is a signal a handler reads that no page
declares, which your check reports, as
[the analysis](/analysis/#signals-the-pages-never-declare) shows.

## Signals that stay in the browser

Whether a drawer is showing, which row the cursor is on, a draft the reader has not sent yet:
these are state the page needs and no handler reads. Start the name with an underscore and it
stays behind. Every backend action (`@get`, `@post` and the rest) sends the store through a filter
whose default excludes `/(^|\.)_/`, so `_drawerOpen` never travels, and neither does
`form._draft`:

```kotlin sample=html
div {
    dataSignals("_drawerOpen" to false, "query" to "")
    button {
        dataOnClick(toggle("_drawerOpen"))
        +"Menu"
    }
    input { dataBind("query") }
    button {
        dataOnClick(post("/search"))
        +"Search"
    }
}
```

The `@post` carries `query` and nothing else. A handler cannot trust what was never sent, so an
underscore is also the cheapest way to keep a request small and what the handler can be sent smaller. Two
options narrow it further, per action: `filterSignals` picks from the store by name, and
`payloadExpr` sends a value of your own.

```kotlin sample=html
div {
    dataSignals("cart" to mapOf("items" to listOf(1, 2)), "selected" to listOf(3, 5))
    button {
        dataOnClick(post("/cart") { filterSignals = SignalFilter.include("^cart\\.") })
        +"Save cart"
    }
    button {
        dataOnClick(post("/rows/delete") { payloadExpr = $$"{ids: $selected}" })
        +"Delete"
    }
}
```

The client fills each half of the filter on its own: set only `include`, and the default `exclude`
still keeps the underscored names home. `payloadExpr` sends exactly the expression's value, so
`readSignals()` on `/rows/delete` sees `ids` and nothing else.

Every option has a twin whose name ends in `Expr`, for a value the page computes: `retryExpr =
$$"$mode"`, `contentTypeExpr`, `retryMaxCountExpr` and the rest. A filter's halves take one too,
`SignalFilter(includeExpr = $$"$pattern")`, and `SignalFilter(filterExpr = ...)` is the whole
filter as one expression, for `@setAll` and `@toggleAll` as well.

## Patching signals back

The same store, in the other direction:

```kotlin tab="Ktor" group=patchback label="Framework" sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchSignals("total" to 13, "draft" to null)
    }
}
```

```kotlin tab="Spring WebMVC" group=patchback sample=spring-controller
@RestController
class PatchBackController(private val streamlord: Streamlord) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody =
        response.datastarStream(streamlord, request) {
            patchSignals("total" to 13, "draft" to null)
        }
}
```

A signal patched to `null` is removed, because a signal patch is an RFC 7386 merge patch. That is
how you delete, and not a quirk of Streamlord. A dotted name in the pairs, `"form.email"`, reaches
the nested signal `$form.email`. A key the client cannot hold, such as `__proto__`, or a key
inside an object that itself contains a dot, throws `DatastarEventValidationException` before
anything is sent. [What a patch can and cannot
hold](/signals-in-depth/#what-a-patch-can-and-cannot-hold) lists them, and
[patchSignals](/sdk-calls/#patchsignals) has the call.

## Signals in a plain answer

An answer that is no stream sets signals in one of two ways. Nothing but signals is JSON, with
`call.respondSignals(...)` in Ktor and `datastarSignals(...)` in Spring, and Datastar merges it as
a patch. With elements, `call.respondElements(...)` or `datastarElements(...)`, the signals go in
the HTML as an element that sets them and removes itself, put inside the element the answer
replaces. Signals alone look like this:

```kotlin tab="Ktor" group=jsonanswer label="Framework" sample=ktor-routing
get("/health") {
    call.respondSignals(mapOf("gorvekHealth" to 80))
}
```

```kotlin tab="Spring WebMVC" group=jsonanswer sample=spring-controller
@RestController
class HealthSignalsController(private val streamlord: Streamlord) {
    @GetMapping("/health")
    fun health(): ResponseEntity<String> =
        datastarSignals(mapOf("gorvekHealth" to 80), streamlord = streamlord)
}
```

Elements carry their signals like this:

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

The element removes itself once it has run, so the next answer's copy runs again, every time. Do
not use `data-signals` here: a morph leaves an attribute whose value has not changed, so the
second answer would set nothing. [Signals in a plain answer, in
detail](/signals-in-depth/#signals-in-a-plain-answer-in-detail) has the measurement and the case
with no element to put it in.

## The size limit

Incoming signals are capped at 1 MiB, counted while reading, so nothing larger sits in memory.
Map `SignalsTooLargeException` to `413`, as [Security](/security/#bounded-input) shows. The cap is
`maxSignalsSize`, in bytes:

```kotlin sample=statements
val streamlord = Streamlord(maxSignalsSize = 4096)
```

On Ktor, the plugin takes the same setting, and on Spring you set it on the bean.
[The limit in detail](/signals-in-depth/#the-size-limit-in-detail) covers both and the URL.
