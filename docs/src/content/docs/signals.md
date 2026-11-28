---
title: "Read and write signals"
description: "Read the browser's signals as a map or as your own data class, and write them back."
---

Signals are Datastar's store in the browser. They reach your handler as JSON, and you read them
by name or into a class of your own.

## Without a codec

The built-in reader needs no dependency and no data class:

```kotlin sample=ktor-routing
get("/page") {
    val signals = call.readSignals()

    val query = signals.string("search") ?: ""
    val page = signals.int("page") ?: 1
    val advanced = signals.boolean("advanced") ?: false
    val city = signals.path("address", "city")
}
```

Every accessor returns null for a signal the browser never set, which is a normal thing and not
an error. [readSignals](/sdk-calls/#readsignals) lists them all. Reading two fields does not need
a class.

## Where they come from

Datastar sends signals in the `datastar` query parameter for `GET` and `DELETE`, and in the body
for the other methods, and the adapters follow that rule. A body must be declared
`Content-Type: application/json`. Any other type is refused with `SignalsMediaTypeException`, a
415, for the reason on [Security](/security/#forms-from-other-sites).

## A form

A form sent with `contentType: 'form'` carries its own fields, not signals, and `readSignals`
refuses it with the same exception. Read the fields as form parameters:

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
[Codecs, patches and limits](/signals-in-depth/#forms-on-spring-and-in-the-query-string) shows.

## With a codec

When the shape is worth naming, install a codec once, name the class, and read into it:

```kotlin sample=ktor-application
install(StreamlordPlugin) { codec = KotlinxSignalsCodec() }
```

```kotlin sample=declarations
@Serializable
data class SearchSignals(val query: String = "", val page: Int = 1)
```

```kotlin sample=ktor-routing
post("/search") {
    val signals = call.readSignalsOr(SearchSignals())
    val hits = repository.search(signals.query)
}
```

`signals` is a `SearchSignals`, and the JSON never appears in your code. The browser sends only the
signals it has, so the defaults on the class are what a missing one becomes.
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

The wrong Jackson module compiles and then fails at run time on an `ObjectMapper` that is not
Spring's. Numbers past 2^53 and a native image are on
[Codecs, patches and limits](/signals-in-depth/#numbers-past-253).

## Where the codecs differ

Mostly in how strict they are: kotlinx refuses `{"page":3.7}` for an `Int` where Jackson reads
`3`. [The full table](/signals-in-depth/#where-the-codecs-differ) lists each case.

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

That writes `data-signals="{"query":"","page":1}"`, the names `readSignalsOr(SearchSignals())`
reads. The codec chooses the names, so a `@SerialName` reaches the page too. A `null` field
declares nothing, since the client holds no null, and
[what a declared class leaves out](/signals-in-depth/#what-a-declared-class-leaves-out) has the
rest. Keep the names in camelCase, as [Casing](/casing/) explains.

## The type is the input surface

The browser sends the whole store on every request, so a signal arriving at a handler is a body
from a stranger. The class you read into narrows it: a handler that names two signals sees two,
whatever else the page carries. Declare it per handler, and keep it small.

An unread signal is harmless. The failure is the opposite one, a signal a handler reads that no
page declares, which `signalDrift` reports, as
[The analysis](/analysis/#signals-the-pages-never-declare) shows.

## Signals that stay in the browser

A name that starts with an underscore never travels, since every backend action filters the store
with `/(^|\.)_/` by default. `_drawerOpen` and `form._draft` stay home:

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

The `@post` carries `query` and nothing else. Two options narrow it further, per action:
`filterSignals` picks from the store by name, and `payloadExpr` sends a value of your own.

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

Every option has a twin ending in `Expr` for a value the page computes, such as
`retryExpr = $$"$mode"`.

## Patching signals back

The same store, in the other direction:

```kotlin sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchSignals("total" to 13, "draft" to null)
    }
}
```

A signal patched to `null` is removed, because a signal patch is an RFC 7386 merge patch. A
dotted name such as `"form.email"` reaches a nested signal. Some keys the client cannot hold,
`__proto__` and a name with a `.` in a key among them, throw before anything is sent;
[what a patch can and cannot hold](/signals-in-depth/#what-a-patch-can-and-cannot-hold) lists
them. [patchSignals](/sdk-calls/#patchsignals) has the call.

## Signals in a plain answer

An answer that is no stream sets signals in one of two ways. Nothing but signals is JSON, with
`respondSignals` or `datastarSignals`, and Datastar merges it as a patch. With elements, the
signals go in the HTML as an element that sets them and removes itself, put inside the element
the answer replaces:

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

On Ktor, the plugin takes the same setting. [The limit in
detail](/signals-in-depth/#the-size-limit-in-detail) covers Spring and the URL.
