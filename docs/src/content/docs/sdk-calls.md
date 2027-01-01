---
title: "SDK calls"
description: "Every call you write on a stream or a request: its signature, when to use it, one example and what makes it fail."
---

The calls you make while answering a Datastar request, each with its signature, when to use it, an
example and what goes wrong. Calls on a stream run inside the block you pass to `respondDatastar`
(Ktor) or `datastarStream` (Spring WebMVC). On WebFlux the calls are the events at [the end of the
page](#in-webflux).

## On a stream

### patchElements

```kotlin sample=none
suspend fun patchElements(
    elements: String,
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    /* more: namespace, useViewTransition, viewTransitionSelector, eventId, retry */
)
// The kotlinx.html form is in streamlord-kotlinx-html:
// import no.sobernetics.streamlord.html.patchElements
suspend inline fun DatastarStream.patchElements(
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    /* more: namespace, useViewTransition, viewTransitionSelector, eventId, retry */
    block: TagConsumer<*>.() -> Unit,
)
```

**Use it when** the page should show new or changed HTML. With no selector, each top-level element
finds the one on the page with the same id: OUTER morphs it, and REPLACE swaps it. Take ids from
your data: an index as id moves typed text to another row when rows change. An unmatched id only
logs `PatchElementsNoTargetsFound`; ids below the top level need only be unique within the patch.
Modes: `DEFAULT`, which is OUTER, INNER, REPLACE, PREPEND, APPEND, BEFORE, AFTER, REMOVE.

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=stream
patchElements(selector = "#roll", mode = ElementPatchMode.APPEND) {
    li { +"Gorvek takes the gate" }
}
```

```kotlin tab="Template" group=markup sample=stream
patchElements(
    pebble.render("roll/entry.peb", mapOf("text" to "Gorvek takes the gate")),
    selector = "#roll",
    mode = ElementPatchMode.APPEND,
)
```

**Fails when** a mode other than OUTER or REPLACE has no selector, when there are no elements
(INNER and REMOVE take none), or when the markup does not fit its namespace, such as a bare
`<circle>`.
**More:** [the eight patch modes](/protocol/#the-eight-patch-modes).

### patchSignals

```kotlin sample=none
suspend fun patchSignals(signals: String, onlyIfMissing: Boolean = false /* more */)
suspend fun patchSignals(
    vararg signals: Pair<String, Any?>,
    onlyIfMissing: Boolean = false,
)
suspend inline fun <reified T> DatastarStream.patchSignals(value: T /* more */)
```

**Use it when** the server sets what the page's signals hold. Pairs are the short form, JSON text
the raw one, and a class is written by your codec. `onlyIfMissing` sets only the signals the page
does not have yet.

```kotlin sample=stream
patchSignals("gorvekHealth" to 80, "draft" to null)
patchSignals("""{"hero":"Merigall"}""", onlyIfMissing = true)
```

Name the hero and run it; the JSON is written for you:

```kotlin run=signals
patchSignals("hero" to hero, "gorvekHealth" to 80)
```

**Watch out:** `null` removes a signal, and the pairs form refuses a name with a hyphen; JSON text
takes one. A dotted name in the pairs nests: `"form.email" to ""` sets `$form.email`. Every form of
`patchSignals` throws `DatastarEventValidationException` before sending anything for a name the
browser cannot hold. That is `__proto__` anywhere; `constructor`, `toString` or another name every
object has, as any part of a pair's name or as a key with an object under it; and a key with a dot
in JSON text or in a map you pass as a value. **More:** [Patching signals
back](/signals/#patching-signals-back).

### removeElements

```kotlin sample=none
suspend fun removeElements(selector: String /* more: useViewTransition, eventId, retry */)
```

**Use it when** an element should leave the page. As an event it is
`PatchElements.remove(selector)`.

```kotlin sample=stream
removeElements("#sentry-gorvek-slew")
```

**Watch out:** a selector that matches nothing does nothing; the browser only logs it.
**More:** [Removing elements](/protocol/#removing-elements).

### removeSignals

```kotlin sample=none
suspend fun removeSignals(vararg names: String /* more: eventId, retry */)
```

**Use it when** a signal should be gone, not empty. A dotted name reaches a nested one.

```kotlin sample=stream
removeSignals("merigallDraft", "form.email")
```

**Watch out:** a name with a hyphen in it is refused. **More:** [Patching signals
back](/signals/#patching-signals-back).

### executeScript

```kotlin sample=none
suspend fun executeScript(
    script: String,
    autoRemove: Boolean = true,   // the script tag removes itself after it runs
    attributes: Map<String, String> = emptyMap(),
    /* more: eventId, retry */
)
```

**Use it when** nothing else fits. `redirect`, `replaceUrl` and `pushUrl` are this call with the
script written for you.

```kotlin sample=stream
val hero = "Gorvek of Bonereach"
executeScript("document.title = ${JsonWriter.writeString(hero)}")
```

**Fails when** the script is blank or an attribute name is refused; quote outside text with
`JsonWriter.writeString`, as above. **More:** [Security](/security/#check-where-you-redirect).

### redirect

```kotlin sample=none
suspend fun redirect(url: String)
```

**Use it when** the browser should load another page, as after a login.

Run it with `/halls/gorvek`, and then with a `javascript:` URL:

```kotlin run=redirect
redirect(url)
```

**Fails when** the URL is not relative or `http`, `https`, `mailto` or `tel`, so a `javascript:` URL
never reaches the page. **More:** [Build a live view](/live-views/#keep-the-address-bar-in-step).

### replaceUrl

```kotlin sample=none
suspend fun replaceUrl(url: String)
```

**Use it when** the address bar should name what the server just rendered, without adding a
history entry.

```kotlin sample=stream
replaceUrl("/search?q=merigall")
```

**Watch out:** the browser refuses a URL on another origin. **More:**
[Keep the address bar in step](/live-views/#keep-the-address-bar-in-step).

### pushUrl

```kotlin sample=none
suspend fun pushUrl(url: String)
```

**Use it when** a step should be a history entry the reader can go back from.

```kotlin sample=stream
pushUrl("/quests/gorvek")
```

**Watch out:** Back changes the address without loading anything, so the page asks the server for
the earlier view:

```kotlin sample=html
div {
    id = "gorvek-hall"
    dataOn("popstate", "@get(location.pathname + location.search)") { window = true }
}
```

**More:** [Keep the address bar in step](/live-views/#keep-the-address-bar-in-step).

### send

```kotlin sample=none
suspend fun send(event: DatastarEvent)
```

**Use it when** you already hold an event, built by a function that knows no framework.

```kotlin sample=stream
send(PatchSignals("""{"gorvekHealth":80}"""))
```

**Watch out:** the stream is already open, so an event that throws, built or sent, cuts the stream
short. **More:** [Ktor](/ktor/#read-first-then-answer).

### sendAll

```kotlin sample=none
suspend fun sendAll(events: Flow<DatastarEvent>)
```

**Use it when** the events come as a flow and each should go out as it arrives.

```kotlin sample=stream
sendAll(
    flowOf(
        PatchElements(elements { p { id = "gate"; +"Merigall bars it" } }),
        PatchSignals("""{"gorvekHealth":80}"""),
    ),
)
```

**Watch out:** it returns when the flow ends; an endless flow keeps the stream open. Inside a
stream `patchElements { }` sends at once, so an event for a flow or a list there is
`PatchElements(elements { })`, where `elements { }` gives the HTML as a `String`. **More:** [Ktor](/ktor/#read-first-then-answer).

### sendLatest

```kotlin sample=none
suspend fun <S> sendLatest(
    states: Flow<S>,
    minInterval: Duration = Duration.ZERO,
    /* more: resumeFrom, the id a reconnecting browser last saw */
    render: suspend (S) -> List<DatastarEvent>,
)
```

**Use it when** a view should follow a state. It draws the newest state, at most once per
`minInterval`, and sends nothing when the drawing matches what the reader has.

```kotlin sample=stream
val health = MutableStateFlow(80)
sendLatest(health, minInterval = 50.milliseconds) { hp ->
    listOf(PatchElements(elements { p { id = "health"; +"Gorvek has $hp" } }))
}
```

**Fails when** `minInterval` is negative or infinite. **More:** [Build a live view](/live-views/).

### comment

```kotlin sample=none
suspend fun comment(text: String = "keep-alive")
```

**Use it when** you want to write a comment line yourself. A quiet stream gets a keep-alive comment
by itself: [Heartbeats](/operations/#heartbeats).

```kotlin sample=stream
comment("Merigall still watches")
```

**Watch out:** the browser ignores it.

## On a request

### readSignals

```kotlin sample=none
suspend fun ApplicationCall.readSignals(): Signals
fun HttpServletRequest.readSignals(streamlord: Streamlord = Streamlord.Default): Signals
suspend fun ServerWebExchange.readSignals(
    streamlord: Streamlord = Streamlord.Default,
): Signals
```

**Use it when** a handler needs what the page sent and you have no class for it. A name never set
reads as `null`.

```kotlin tab="Ktor" group=read label="Framework" sample=ktor-routing
post("/rest") {
    val hero = call.readSignals().string("hero") ?: "Gorvek"
    call.respondText(hero)
}
```

```kotlin tab="Spring WebMVC" group=read sample=spring-controller
@RestController
class ReadSignalsMvcController(private val streamlord: Streamlord) {
    @PostMapping("/rest")
    fun rest(request: HttpServletRequest): String =
        request.readSignals(streamlord).string("hero") ?: "Gorvek"
}
```

```kotlin tab="Spring WebFlux" group=read sample=spring-controller
@RestController
class ReadSignalsFluxController(private val streamlord: Streamlord) {
    @PostMapping("/rest")
    suspend fun rest(exchange: org.springframework.web.server.ServerWebExchange): String =
        exchange.readSignals(streamlord).string("hero") ?: "Gorvek"
}
```

**Fails when** the JSON is malformed, or when the body is read a second time. On WebFlux that second
read fails with a bare `IllegalStateException: COMPLETED`. **More:**
[Signals](/signals/#where-they-come-from), [the size limit](/signals/#the-size-limit).

### readSignals with a class

```kotlin sample=none
suspend inline fun <reified T : Any> ApplicationCall.readSignals(): T?
inline fun <reified T : Any> HttpServletRequest.readSignals(
    streamlord: Streamlord = Streamlord.Default,
): T?
suspend inline fun <reified T : Any> ServerWebExchange.readSignals(
    streamlord: Streamlord = Streamlord.Default,
): T?
```

**Use it when** the signals have a shape worth naming. The codec you configured fills your class, or
gives `null` for a request with no signals.

```kotlin tab="Ktor" group=readclass label="Framework" sample=ktor-routing
post("/search") {
    val search = call.readSignals<SearchSignals>()
    call.respondText("Gorvek hears " + search?.query)
}
```

```kotlin tab="Spring WebMVC" group=readclass sample=spring-controller
@RestController
class ReadClassMvcController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    fun search(request: HttpServletRequest): String =
        "Gorvek hears " + request.readSignals<SearchSignals>(streamlord)?.query
}
```

```kotlin tab="Spring WebFlux" group=readclass sample=spring-controller
@RestController
class ReadClassFluxController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    suspend fun search(exchange: org.springframework.web.server.ServerWebExchange): String =
        "Gorvek hears " + exchange.readSignals<SearchSignals>(streamlord)?.query
}
```

**Fails when** no codec is configured: the built-in one cannot build a class and the request ends
in a `500`. **More:** [Signals, with a codec](/signals/#with-a-codec).

### readSignalsOr

```kotlin sample=none
suspend inline fun <reified T : Any> ApplicationCall.readSignalsOr(default: T): T
inline fun <reified T : Any> HttpServletRequest.readSignalsOr(
    default: T,
    streamlord: Streamlord = Streamlord.Default,
): T
suspend inline fun <reified T : Any> ServerWebExchange.readSignalsOr(
    default: T,
    streamlord: Streamlord = Streamlord.Default,
): T
```

**Use it when** a request with no signals should give your class with its defaults. It is
`readSignals<T>() ?: default`.

```kotlin tab="Ktor" group=reador label="Framework" sample=ktor-routing
post("/search") {
    val search = call.readSignalsOr(SearchSignals(query = "Merigall"))
    call.respondText("Gorvek hears " + search.query)
}
```

```kotlin tab="Spring WebMVC" group=reador sample=spring-controller
@RestController
class ReadOrMvcController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    fun search(request: HttpServletRequest): String =
        request.readSignalsOr(SearchSignals(query = "Merigall"), streamlord).query
}
```

```kotlin tab="Spring WebFlux" group=reador sample=spring-controller
@RestController
class ReadOrFluxController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    suspend fun search(exchange: org.springframework.web.server.ServerWebExchange): String =
        exchange.readSignalsOr(SearchSignals(query = "Merigall"), streamlord).query
}
```

**Fails when** signals arrived and the codec cannot read them into the class; with none, the
default returns, even on the built-in codec. **More:** [Signals](/signals/#with-a-codec).

### readSignalsJson

```kotlin sample=none
suspend fun ApplicationCall.readSignalsJson(): String?
fun HttpServletRequest.readSignalsJson(
    streamlord: Streamlord = Streamlord.Default,
): String?
suspend fun ServerWebExchange.readSignalsJson(
    streamlord: Streamlord = Streamlord.Default,
): String?
```

**Use it when** you want the raw JSON the page sent, to log it or pass it on; it is `null` when the
request carried none.

```kotlin tab="Ktor" group=readjson label="Framework" sample=ktor-routing
post("/scroll") {
    call.respondText(call.readSignalsJson() ?: """{"hero":"Gorvek"}""")
}
```

```kotlin tab="Spring WebMVC" group=readjson sample=spring-controller
@RestController
class ReadJsonMvcController(private val streamlord: Streamlord) {
    @PostMapping("/scroll")
    fun scroll(request: HttpServletRequest): String =
        request.readSignalsJson(streamlord) ?: """{"hero":"Gorvek"}"""
}
```

```kotlin tab="Spring WebFlux" group=readjson sample=spring-controller
@RestController
class ReadJsonFluxController(private val streamlord: Streamlord) {
    @PostMapping("/scroll")
    suspend fun scroll(exchange: org.springframework.web.server.ServerWebExchange): String =
        exchange.readSignalsJson(streamlord) ?: """{"hero":"Gorvek"}"""
}
```

**Fails when** the body is over the size limit or not declared `application/json`.
**More:** [Signals, the size limit](/signals/#the-size-limit).

### isDatastarRequest

```kotlin sample=none
val ApplicationCall.isDatastarRequest: Boolean
val HttpServletRequest.isDatastarRequest: Boolean
val ServerWebExchange.isDatastarRequest: Boolean
```

**Use it when** one route answers a bookmark with a whole page and Datastar with a patch.

```kotlin tab="Ktor" group=isdatastar label="Framework" sample=ktor-routing
get("/gate") {
    if (call.isDatastarRequest) {
        call.respondElements(elements { p { id = "gate"; +"Gorvek opens the gate" } })
    } else {
        call.respondText(elements { h1 { +"Gorvek's gate" } }, ContentType.Text.Html)
    }
}
```

```kotlin tab="Spring WebMVC" group=isdatastar sample=spring-controller
@RestController
class GateMvcController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(request: HttpServletRequest): ResponseEntity<String> =
        if (request.isDatastarRequest) {
            datastarElements(
                elements { p { id = "gate"; +"Gorvek opens the gate" } },
                streamlord = streamlord,
            )
        } else {
            ResponseEntity.ok(elements { h1 { +"Gorvek's gate" } })
        }
}
```

```kotlin tab="Spring WebFlux" group=isdatastar sample=spring-controller
@RestController
class GateFluxController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(exchange: org.springframework.web.server.ServerWebExchange): ResponseEntity<String> =
        if (exchange.isDatastarRequest) {
            datastarElements(
                elements { p { id = "gate"; +"Gorvek opens the gate" } },
                streamlord = streamlord,
            )
        } else {
            ResponseEntity.ok(elements { h1 { +"Gorvek's gate" } })
        }
}
```

**Watch out:** any client can send the header, so use it to pick a shape, not to trust a caller.
**More:** [Build a live view](/live-views/#keep-the-address-bar-in-step).

## Opening a response

### Open a stream

```kotlin sample=none
// Ktor
suspend fun ApplicationCall.respondDatastar(
    authorization: StreamAuthorization? = null,
    heartbeat: Duration? = streamlord.heartbeat,
    block: suspend DatastarStream.() -> Unit,
)
// Spring WebMVC, returns StreamingResponseBody
fun HttpServletResponse.datastarStream(
    streamlord: Streamlord = Streamlord.Default,
    /* more: request, authorization, timeout, executor, heartbeat */
    block: suspend DatastarStream.() -> Unit,
)
// Spring WebFlux
fun Flow<DatastarEvent>.asDatastarResponse(
    streamlord: Streamlord = Streamlord.Default,
): ResponseEntity<Flow<ServerSentEvent<String>>>
```

**Use it when** a route answers with events. Ktor and WebMVC give you a stream; WebFlux takes a
flow.

```kotlin tab="Ktor" group=open label="Framework" sample=ktor-routing
get("/gate") {
    call.respondDatastar {
        patchElements { p { id = "gate"; +"Gorvek opens the gate" } }
    }
}
```

```kotlin tab="Spring WebMVC" group=open sample=spring-controller
@RestController
class OpenMvcController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(response: HttpServletResponse) =
        response.datastarStream(streamlord) {
            patchElements { p { id = "gate"; +"Gorvek opens the gate" } }
        }
}
```

```kotlin tab="Spring WebFlux" group=open sample=spring-controller
@RestController
class OpenFluxController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        flowOf(patchElements { p { id = "gate"; +"Gorvek opens the gate" } })
            .asDatastarResponse(streamlord)
}
```

**Fails when** `heartbeat` is not positive or the response was already sent; on Ktor, read
signals before opening, since a failed read inside the block cuts the stream. **More:**
[Ktor](/ktor/#read-first-then-answer), [Spring](/spring/#answer-with-a-stream),
[Spring](/spring/#webflux).

## One-shot answers

These answer with one patch and open no stream. The status is always `200`.

### Answer with elements

```kotlin sample=none
suspend fun ApplicationCall.respondElements(
    elements: String,
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    /* more: namespace, useViewTransition, viewTransitionSelector */
)
fun datastarElements(
    elements: String,
    selector: String? = null,
    /* more: mode, namespace, ... */
    streamlord: Streamlord = Streamlord.Default,
): ResponseEntity<String>
```

**Use it when** the whole answer is one patch. `respondElements` is Ktor, `datastarElements` is
Spring.

```kotlin tab="Ktor" group=answerelements label="Framework" sample=ktor-routing
get("/gate") {
    call.respondElements(elements { p { id = "gate"; +"Merigall bars the gate" } })
}
```

```kotlin tab="Spring WebMVC" group=answerelements sample=spring-controller
@RestController
class ElementsMvcController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(): ResponseEntity<String> =
        datastarElements(
            elements { p { id = "gate"; +"Merigall bars the gate" } },
            streamlord = streamlord,
        )
}
```

```kotlin tab="Spring WebFlux" group=answerelements sample=spring-controller
@RestController
class ElementsFluxController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(): ResponseEntity<String> =
        datastarElements(
            elements { p { id = "gate"; +"Merigall bars the gate" } },
            streamlord = streamlord,
        )
}
```

**Fails when** the patch would fail on a stream: a mode other than OUTER or REPLACE needs a
selector. **More:** [Ktor, one answer](/ktor/#one-answer-no-stream).

### Answer with signals

```kotlin sample=none
suspend fun ApplicationCall.respondSignals(
    signals: String,
    onlyIfMissing: Boolean = false,
)
suspend inline fun <reified T> ApplicationCall.respondSignals(value: T /* more */)
fun datastarSignals(
    signals: String,
    onlyIfMissing: Boolean = false,
): ResponseEntity<String>
inline fun <reified T> datastarSignals(
    value: T,
    onlyIfMissing: Boolean = false,
    streamlord: Streamlord = Streamlord.Default,
): ResponseEntity<String>
```

**Use it when** the answer only sets signals. The text form takes JSON. The typed form uses the
plugin's codec on Ktor, and the codec of the `streamlord` you pass on Spring.

```kotlin tab="Ktor" group=answersignals label="Framework" sample=ktor-routing
get("/health") {
    call.respondSignals(mapOf("gorvekHealth" to 80))
}
```

```kotlin tab="Spring WebMVC" group=answersignals sample=spring-controller
@RestController
class SignalsMvcController(private val streamlord: Streamlord) {
    @GetMapping("/health")
    fun health(): ResponseEntity<String> =
        datastarSignals(mapOf("gorvekHealth" to 80), streamlord = streamlord)
}
```

```kotlin tab="Spring WebFlux" group=answersignals sample=spring-controller
@RestController
class SignalsFluxController(private val streamlord: Streamlord) {
    @GetMapping("/health")
    fun health(): ResponseEntity<String> =
        datastarSignals(mapOf("gorvekHealth" to 80), streamlord = streamlord)
}
```

**Watch out:** `null` removes a signal. **More:** [Cache a one-off
answer](/operations/#cache-a-one-off-answer).

### Answer with a script

```kotlin sample=none
suspend fun ApplicationCall.respondScript(
    script: String,
    attributes: Map<String, String> = emptyMap(),
)
fun datastarScript(
    script: String,
    attributes: Map<String, String> = emptyMap(),
): ResponseEntity<String>
```

**Use it when** the answer is a script and nothing else. Neither form takes a `streamlord`.

```kotlin tab="Ktor" group=answerscript label="Framework" sample=ktor-routing
get("/horn") {
    call.respondScript("console.log('Merigall sounds the horn')")
}
```

```kotlin tab="Spring WebMVC" group=answerscript sample=spring
@GetMapping("/horn")
fun horn(): ResponseEntity<String> = datastarScript("console.log('Merigall sounds the horn')")
```

```kotlin tab="Spring WebFlux" group=answerscript sample=spring
@GetMapping("/horn")
fun horn(): ResponseEntity<String> = datastarScript("console.log('Merigall sounds the horn')")
```

**Watch out:** text from a reader must not go into the script as it is. **More:**
[Security](/security/#check-where-you-redirect).

## In WebFlux

A flow carries the events that the stream calls send. Each call has an event:

| On a stream | As an event |
| --- | --- |
| `patchElements(...)` | `PatchElements(...)` |
| `patchElements { }` | `patchElements { }`, which outside a stream returns the event |
| `removeElements(selector)` | `PatchElements.remove(selector)` |
| `patchSignals(...)` | `PatchSignals(json)` |
| `removeSignals(names)` | `PatchSignals.remove(names)` |
| `executeScript(script)` | `ExecuteScript(script)` |
| `redirect`, `replaceUrl`, `pushUrl` | `ExecuteScript.redirect`, `.replaceUrl`, `.pushUrl` |

### asServerSentEvents

```kotlin sample=none
fun Flow<DatastarEvent>.asServerSentEvents(
    streamlord: Streamlord = Streamlord.Default,
): Flow<ServerSentEvent<String>>
```

**Use it when** you build the `ResponseEntity` yourself. `asDatastarResponse` is this plus the
content type and headers.

```kotlin sample=spring-controller
@RestController
class BareFluxController(private val streamlord: Streamlord) {
    @GetMapping("/gate", produces = ["text/event-stream"])
    fun gate(): Flow<ServerSentEvent<String>> =
        flowOf(PatchElements.remove("#sentry"), ExecuteScript.redirect("/halls/gorvek"))
            .asServerSentEvents(streamlord)
}
```

**Watch out:** a bare flow gets the content type and none of the headers that keep a proxy from
holding events back. **More:** [Spring](/spring/#webflux).

### toResponseEntity

```kotlin sample=none
fun DatastarResponse.toResponseEntity(
    streamlord: Streamlord = Streamlord.Default,
): ResponseEntity<String>
```

**Use it when** you hold a `DatastarResponse` and want it as a Spring answer; `datastarElements`,
`datastarSignals` and `datastarScript` build one for you.

```kotlin sample=spring-controller
@RestController
class ResponseMvcController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(): ResponseEntity<String> =
        elementsResponse { p { id = "gate"; +"Gorvek opens the gate" } }
            .toResponseEntity(streamlord)
}
```

**Watch out:** always `200`; the client reads the body of no other status.
**More:** [Spring](/spring/#answer-without-a-stream).
