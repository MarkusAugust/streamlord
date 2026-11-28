---
title: "Signals in depth"
description: "What each signals codec accepts, what a patch cannot hold, and the numbers, native image and size limits behind the signals guide."
---

[Read and write signals](/signals/) shows the working path. This page holds the detail behind it:
what the codecs differ on, what a declared class leaves out, what a patch cannot carry, and the
limits.

## Forms on Spring and in the query string

The guide shows a form read on Ktor. Spring takes the fields in other ways.

On Spring WebMVC, a `@RequestParam` takes the field:

```kotlin sample=spring
@PostMapping("/quests")
fun add(
    @RequestParam title: String,
    response: HttpServletResponse,
): org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody =
    response.datastarStream {
        patchElements(interpolate { """<li id="quest">${+title}</li>""" })
    }
```

On WebFlux a `@RequestParam` is read from the query string alone, and a form's field answers
`400`. Bind the form to an object instead, which works on WebMVC too:

```kotlin sample=spring
data class Quest(val title: String)

@PostMapping("/quests")
fun add(@ModelAttribute quest: Quest): ResponseEntity<Flow<ServerSentEvent<String>>> =
    flowOf(PatchElements(interpolate { """<li id="quest">${+quest.title}</li>""" }))
        .asDatastarResponse()
```

From `@get` or `@delete` the fields travel in the query string instead, where a `datastar`
parameter is none of them, so `readSignals` gives none and `call.request.queryParameters["title"]`
or `@RequestParam` reads the field.


## What a declared class leaves out

What the codec leaves out, the page does not declare. A field that is `null` declares nothing,
because the client holds no null: it removes a signal patched to `null`, and an expression that
reads it afterwards, or a `data-bind` on it, gets `""`. An expression already on the page is not
run again for the removal, and goes on showing what it showed. A `null` in a list is held as `""` too. So a form
with `age: Int? = null` can come back from the browser as `"age": ""`, which a read into `Int?`
refuses. Give such a field the value the page starts it with, `""` or `0`, or make the type take
what the browser sends. The editors warn on a pair written `"selected" to null` in `dataSignals`.
A codec set to skip defaults, kotlinx's `encodeDefaults = false` or Jackson's
`NON_DEFAULT`, writes no field at its default, so `SearchSignals()` from [the guide](/signals/#declaring-them-from-the-class) declares none.

A key keeps the codec's spelling, hyphens included. `@SerialName("first-name")` declares the
signal `first-name`, which an expression reaches as `$['first-name']`, written
`signal("['first-name']")`; `signal("first-name")` throws, since a signal name holds no hyphen
(see [Casing](/casing/)). Keep the names in camelCase and the question never comes up.


The built-in codec cannot encode a data class, so `toJsonValue` needs a codec installed, as
[With a codec](/signals/#with-a-codec) shows. In
Spring it is on the `Streamlord` bean:

```kotlin sample=spring-controller
@RestController
class SearchPageController(private val streamlord: Streamlord) {
    @GetMapping("/search", produces = ["text/html;charset=UTF-8"])
    fun page(): String =
        elements {
            div { dataSignals(streamlord.codec.toJsonValue(SearchSignals())) }
        }
}
```

## Unknown keys and the strictest reading

The failure to watch for is a signal a handler reads that no page ever declares. That compiles, deploys, and hands the handler a default on every request. `signalDrift`
in `streamlord-analysis` compares the two sets across your whole project and reports it, as
[A walk over your own folders](/analysis-in-depth/#a-walk-over-your-own-folders) shows.

If you also want it to fail at request time, that is your codec's own setting rather than
something Streamlord adds: `KotlinxSignalsCodec(json = Json { ignoreUnknownKeys = false })`
refuses a body carrying anything the type does not name. It is worth a test and a poor fit for
production, because it makes every handler fail the moment any page gains a signal. The Jackson
codecs have no such setting: they ignore unknown keys even when your mapper is set to refuse
them, since that is Jackson 2's own default and every handler would otherwise fail.


## Where the codecs differ

All three ignore keys the type does not name and refuse a body with anything after the JSON
value. All three also refuse a `null` for a primitive property such as `val id: Long`, and a
missing Kotlin parameter that has no default and cannot be `null`. For Jackson, Streamlord
enforces these whatever your mapper is set to, because Jackson 2 and Spring Boot's mapper would
otherwise turn a missing `val id: Long` into `0` and refuse every request that carries a signal
the type does not name. The `null` is refused even for a primitive with a default, and even when
the mapper has the Kotlin module's `NullIsSameAsDefault` on: declare the property `Int?` if a
page may send `null`. A Java class read through Jackson, such as a record, may leave out a
component that takes `null`, which then arrives as `null`; the table below has what the two
Jackson codecs make of a missing primitive.

A `null` inside a `List<Int>`, `Set<Item>`, `Array<String>` or `Map<String, Int>` is refused too,
however deep the lists and maps nest, as in `Map<String, List<Int>>`; declare the element `Int?`,
as in `List<Int?>`, if a page may send one. kotlinx refuses it wherever the type sits. Jackson
refuses it in two places:

- a parameter of a Kotlin class's constructor, or of its `@JsonCreator` factory, that names the
  element type, as `data class Signals(val ids: List<Int>)` does;
- the type you read whole, when it is itself a list, set, array or map, as in
  `readSignals<Map<String, List<Int>>>()`.

Everywhere else Jackson hands your handler the `null`:

- a `var` declared in the class body rather than in the constructor;
- a value class holding a list, such as `@JvmInline value class Ids(val v: List<Int>)`;
- a property typed by a type parameter, as `v: T` or `items: List<T>`, including the parts of a
  class such as `Pair<List<Int>, Int>` read whole; the table below has how the two Jackson codecs
  differ on `List<T>`;
- a Java class, such as a record, since a Java `List<Integer>` may hold `null`.

With Jackson 3 the check on a constructor parameter is the Kotlin module's `StrictNullChecks`,
which is on unless your mapper turns it off; turned off, only the type read whole is checked. With
Jackson 2 Streamlord adds the same check whatever the mapper says. Neither follows a mapper whose
default is to skip a `null` in a collection, as
`setDefaultSetterInfo(JsonSetter.Value.forContentNulls(Nulls.SKIP))` sets it: the parameter still
refuses one. To have it dropped, put `@JsonSetter(contentNulls = Nulls.SKIP)` on the parameter.

Objects and arrays nested more than 64 deep are refused before any codec reads them, so all
three, and the built-in reader, refuse a body of twenty thousand `[` with an exception you map to
400, rather than a `StackOverflowError`.

A Kotlin class or interface read through Jackson needs `jackson-module-kotlin` on the mapper.
Without it Jackson drops what the browser sent or leaves `null` in a property that cannot hold
one, so the codec throws `SignalsCodecException`, a 500, instead; it does so even for a class
Jackson could build without the module, since that class loses its null-safety all the same.

They differ on the rest:

| Body or value | kotlinx | Jackson 3 and 2 |
|---|---|---|
| `{"page":3.7}` into `page: Int` | refused | `3` |
| `{"page":1.0}` into `page: Int`, or `{"id":12.0}` into `id: Long` | refused | `1`, `12` |
| `{"page":" 3"}` into `page: Int` | refused | `3` |
| `{"page":"3"}` into `page: Int` | `3` | `3` |
| `{"name":5}` into `name: String` | refused | `"5"` |
| `{"name":true}` into `name: String` | refused | `"true"` |
| `{"b":1}` into `b: Boolean` | refused | `true` |
| `{"d":"NaN"}` into `d: Double` | refused | `NaN` |
| `{"d":1e400}` into `d: Double` | refused | `Infinity` |
| `{"d":-0}` into `d: Double` | `-0.0` | `0.0` |
| `{"c":0}` or `{"c":"0"}` into `c: Colour`, an enum | refused | the first constant, `RED` |
| a raw tab or other control character inside a string, which JSON does not allow | read as it is | refused |
| `{}` into `q: String?` with no default | refused | `null` |
| `{"v":null}` into `v: T` of `data class One<T>(val v: T)`, read as `One<Int>` | refused | `null` |
| `{"items":[1,null]}` into `items: List<T>`, read as `Page<Int>` | refused | Jackson 3 refuses it; Jackson 2 reads `[1, null]` |
| `{"items":[1,null]}` into `items: List<T>`, read as `Page<Int?>` | `[1, null]` | Jackson 3 refuses it, unless `StrictNullChecks` is off; Jackson 2 reads `[1, null]` |
| `{"name":"a"}` into a Java record with an `int n` | `SignalsCodecException`, a 500: no serializer | Jackson 3 reads `n` as `0`; Jackson 2 refuses it |
| reading into `Map<String, Any?>` | `SignalsCodecException`, a 500 | read |
| writing `Double.NaN` or an infinity | `SignalsCodecException` | the string `"NaN"`, so the signal changes type in the browser |
| writing a `Map<String, Any?>` | `SignalsCodecException` | written |

With Jackson, a client can put `NaN` or `Infinity` into a `Double` your handler computes with;
check the value with `isFinite()` where it matters, or read it through kotlinx.

A body that is refused throws `SignalsDecodeException`, which `StreamlordExceptionHandler`
answers with a 400.

A string holding half of a surrogate pair, which `JSON.stringify` sends as `\ud800`, comes back
from every codec with the half as it is, in the codec's own text. UTF-8 has no bytes for it, so
Streamlord writes it as `\ud800` when the patch goes out, and the browser gets back what it sent,
as from the built-in writer. In elements there is no way to carry one, and it is sent as
U+FFFD, the replacement character the browser would put there itself.


## Numbers past 2^53

The browser holds every number as a double, which is exact up to 2^53, 9007199254740992. A
`Long` beyond that, such as a snowflake id, comes back as another number: a page given
`{"id":9007199254740993}` sends `9007199254740992`. The codecs and the DSL write the digits as
they are and cannot warn you, so keep such ids in a `String`.

## In a native image

A codec finds the serializer for a `KType` by reading the class, which GraalVM's native-image
cannot see. Name the serializers instead:

```kotlin sample=statements
val codec = KotlinxSignalsCodec(
    serializers = mapOf(typeOf<SearchSignals>() to SearchSignals.serializer()),
)
```

Types you leave out still resolve themselves, so this costs nothing on the JVM. The rest of what
an image needs (the build file, the resources, the container) is on [Build a native image](/native-image/).

## What a patch can and cannot hold

A signal patched to `null` is **removed**, because the protocol makes a signal patch an RFC 7386
merge patch, and Datastar's client follows the RFC for one like this. That is not a quirk of
Streamlord; it is how you delete. Where the client parts from the RFC, on arrays, on
`onlyIfMissing` and on a patch that is not an object, `mergePatchAsClient` in `streamlord-core`
folds a patch the way the client does.

A patch the client fails on partway, such as a `length` an array cannot take, makes
`mergePatchAsClient` throw `SignalPatchException` with the store as the client keeps it, the keys
before the failing one applied, and both Stream Inspectors show that store and the reason. In
the browser the damage outlasts the patch: Datastar 1.0.5 leaves its update batch open after the
throw, so the bindings already on the page stop redrawing until it is reloaded. Measured in
Chrome, a `data-text` stayed where it was while clicks moved its signal on, while element
patches still landed and a binding added after the throw showed the current value.

Two kinds of patch are refused on purpose, whatever the client does with them, with `refused` set on
the exception, and the inspectors say so and what the client does. One is a key `__proto__` anywhere
in the patch, whatever it holds. Where its value is an object with keys, such as
`{"__proto__":{"x":1}}`, the client mostly throws at that key, and the bindings stop redrawing as
above; otherwise it keeps an object that is no longer plain JSON. The other is more indices past the
end of an array than `emptySlotLimit`, which the client takes and keeps as empty slots.

A dotted name reaches a nested signal: `patchSignals("form.email" to "")` patches `$form.email`,
the signal `data-signals:form.email` declares, and `removeSignals("form.email")` removes it.
Where `form` is missing or holds a plain value, the client makes it an empty object first, as a
merge patch says.

Some keys Datastar's client cannot hold, and a patch carrying one throws
`DatastarEventValidationException` before anything is sent, whether it came from pairs, a codec
or a JSON string, at any depth:

- `__proto__`, which the client never stores but sets as the prototype of the object holding it.
  With `{"x": 1}`, `{"0": 1}` or `{"length": 5}` under it, its merge throws halfway through, and
  the bindings already on the page stop redrawing until it is reloaded. With `{}` or
  `{"x": null}` it throws nothing, and `{"__proto__": {"y": 1}}` under it sets `y` on
  `String.prototype`;
- a property every object already has (`constructor`, `toString`, `valueOf`, `hasOwnProperty`
  and the rest of `Object.prototype`) with an object under it, which the client writes into the
  built-in property before every request: `constructor.prototype` reaches every object on the
  page, and `toString.name` makes every later request fail. A plain value or an array under
  such a key arrives as sent, so `{"team": {"constructor": "Ferrari"}}` goes through; what the
  page then writes under it is its own doing;
- a key holding `.`, which the client stores as one key that `$a.b` does not reach, and, outside
  a list, drops when it sends the signals with a request. It is refused inside a list too.

A name in the pairs is held to more, since an object may come under any of its parts: no part
may be empty or one of those properties, so `patchSignals("constructor" to 1)` throws too. The
same holds for every name the HTML DSL writes.


## Signals in a plain answer, in detail

The element of [the guide's example](/signals/#signals-in-a-plain-answer), `ordersSignals(page)`,
put inside an answer for a table, `div { id = "orders-table"; ...; ordersSignals(page) }` in
`elements { }`, then carries the page it shows; from a `FlowContent` function, call it as
`consumer.ordersSignals(page)`. The element removes itself once it has run, so the next answer's copy is new to the
page and runs again, every time. `hidden` keeps it out of the layout for the moment it is there. An
answer that has no element to put it in can patch a container of its own,
`elements { div { id = "orders-signals"; hidden = true; ordersSignals(page) } }`, with the empty
`<div id="orders-signals" hidden></div>` rendered with the page: an answer whose element finds no
id to match patches nothing, and Datastar only logs `PatchElementsNoTargetsFound`.

`set` writes the value as a JavaScript literal, so text from your data cannot become code. In a
string, write only a number there, as the guide's String tab, `ordersSignalsHtml`, does; in a template, read the value
from an attribute your engine escapes, as
[Render markup from templates](/templates/#do-not-render-a-value-into-an-expression) shows.

Not `data-signals` on an element in the answer. It is read when the element arrives, and again
only when the attribute's value changes, and a morph leaves an attribute whose value is the same
as before. In Chrome with Datastar 1.0.5, a page set `$orders.page` to 9, and an answer with the
same `data-signals` as the one before, page 0, left it at 9; the element in the guide, given twice with
the page moved to 9 in between, put it back to 0 both times.


## The size limit, in detail

Incoming signals are capped at 1 MiB by default, and the cap is applied *while reading*. A
declared `Content-Length` above the limit is rejected before a byte is read; a chunked body is
cut off one byte past it. Nothing larger than the cap ever sits in memory. Signals sent by `@get`
or `@delete` travel in the URL, which the server refuses at 4 to 8 KiB, long before the cap,
so send large ones with `@post` ([Security](/security-in-depth/#bounded-input-in-detail) has the numbers). Map
`SignalsTooLargeException` to `413` in your framework's error handling, and a body that will not
parse or decode to `400`.

The cap is `maxSignalsSize`:

```kotlin sample=statements
val streamlord = Streamlord(maxSignalsSize = 4096)
```

The number is bytes, so that is 4 KiB. On Ktor, `install(StreamlordPlugin) { maxSignalsSize = 4096 }`
does the same, unless the plugin is given a `streamlord` of its own, whose limit then holds. On
Spring, set it on the bean you declare; a read that is not passed the bean keeps the default. A
body is counted in bytes. Signals in the URL are counted in characters once decoded, so `é` is one
there and two in a body.
