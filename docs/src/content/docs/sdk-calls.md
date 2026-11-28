---
title: "SDK calls"
description: "Every call you write on a stream or a request: its signature, when to use it, one example and what makes it fail."
---

<!--
  How a page writes tabs: put consecutive fences that share `group=` and give each a `tab="Label"`.
  The first fence may add `label="..."`, the name the screen reader gives the row. A fence still
  needs its `sample=`, so every tab is compiled. See src/plugins/remark-tabs.mjs.

  ```kotlin tab="Ktor" group=name sample=ktor-routing
  ```kotlin tab="Spring WebMVC" group=name sample=spring-controller
-->

One entry per call, in one shape: the signature as declared, when to use it, one example, what
makes it fail, and where the guide goes on. Every example is compiled with the site, so a renamed
call breaks the build.

Calls on a stream (`patchElements` to `comment`) run inside `respondDatastar` on Ktor and
`datastarStream` on Spring WebMVC. WebFlux has no stream object; its calls are the events at
[the end of the page](#in-webflux).

## Opening a response

### respondDatastar

```kotlin sample=none
suspend fun ApplicationCall.respondDatastar(
    authorisation: StreamAuthorisation? = null,
    heartbeat: Duration? = streamlord.heartbeat,
    block: suspend DatastarStream.() -> Unit,
)
suspend fun ApplicationCall.respondDatastar(events: Flow<DatastarEvent>, authorisation: StreamAuthorisation? = null, heartbeat: Duration? = streamlord.heartbeat)
suspend fun ApplicationCall.respondDatastar(response: DatastarResponse)
```

**Use it when** a Ktor route answers with one frame or many. The `200` goes out as the block starts.

```kotlin sample=ktor-routing
get("/gate") {
    call.respondDatastar {
        patchElements("""<p id="gate">Gorvek opens the gate</p>""")
    }
}
```

**Watch out:** read signals and set sessions before it; inside the block a `413` can no longer
be sent. **More:** [Ktor, one-shot streams](/ktor/#one-shot-streams).

### datastarStream

```kotlin sample=none
fun HttpServletResponse.datastarStream(
    streamlord: Streamlord = Streamlord.Default,
    request: HttpServletRequest? = null,
    authorisation: StreamAuthorisation? = null,
    timeout: Duration? = null,
    executor: AsyncTaskExecutor? = null,
    heartbeat: Duration? = streamlord.heartbeat,
    block: suspend DatastarStream.() -> Unit,
): StreamingResponseBody
fun HttpServletResponse.datastarStream(events: Flow<DatastarEvent>, streamlord: Streamlord = Streamlord.Default, /* the same options */): StreamingResponseBody
```

**Use it when** a Spring WebMVC handler answers with a stream. Return what it gives you.

```kotlin sample=spring-controller
@RestController
class GateStreamController(private val streamlord: Streamlord) {
    @GetMapping("/gate")
    fun gate(response: HttpServletResponse) =
        response.datastarStream(streamlord) {
            patchElements("""<p id="gate">Merigall bars the gate</p>""")
        }
}
```

**Watch out:** take the bean through the constructor, never as a handler parameter, and call it
before anything writes to the response. **More:** [Spring WebMVC](/spring-webmvc/#streaming-from-a-controller).

### asDatastarResponse

```kotlin sample=none
fun Flow<DatastarEvent>.asDatastarResponse(
    streamlord: Streamlord = Streamlord.Default,
): ResponseEntity<Flow<ServerSentEvent<String>>>
```

**Use it when** a WebFlux handler returns a flow of events.

```kotlin sample=spring
@GetMapping("/gate")
fun gate(): ResponseEntity<Flow<ServerSentEvent<String>>> =
    flowOf(PatchElements("""<p id="gate">Gorvek opens the gate</p>""")).asDatastarResponse()
```

**Watch out:** a bare flow gets the content type and none of the proxy headers; return this instead.
**More:** [Spring WebFlux](/spring-webflux/).

### respondElements

```kotlin sample=none
suspend fun ApplicationCall.respondElements(
    elements: String,   // or Html
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    namespace: ElementNamespace = ElementNamespace.DEFAULT,
    useViewTransition: Boolean = false,
    viewTransitionSelector: String? = null,
)
```

**Use it when** the answer is one patch and no stream is needed. On Spring that is `datastarElements`.

```kotlin tab="Ktor" group=elements label="Framework" sample=ktor-routing
get("/gate") {
    call.respondElements("""<p id="gate">Gorvek opens the gate</p>""")
}
```

```kotlin tab="Spring" group=elements sample=spring
@GetMapping("/gate")
fun gate(): ResponseEntity<String> =
    datastarElements("""<p id="gate">Gorvek opens the gate</p>""")
```

**Watch out:** always `200`, because Datastar's client reads the body of no other status; the
Spring form is `datastarElements(elements, selector, mode, namespace, useViewTransition,
viewTransitionSelector, streamlord)`. **More:** [Ktor, no stream at all](/ktor/#no-stream-at-all).

### respondSignals

```kotlin sample=none
suspend fun ApplicationCall.respondSignals(signals: String, onlyIfMissing: Boolean = false)
suspend inline fun <reified T> ApplicationCall.respondSignals(value: T, onlyIfMissing: Boolean = false)
```

**Use it when** the answer sets signals and holds no elements. On Spring that is `datastarSignals`.

```kotlin tab="Ktor" group=signalsanswer label="Framework" sample=ktor-routing
get("/health") {
    call.respondSignals(mapOf("health" to 80))
}
```

```kotlin tab="Spring" group=signalsanswer sample=spring
@GetMapping("/health")
fun health(): ResponseEntity<String> = datastarSignals(mapOf("health" to 80))
```

**Watch out:** a `null` value removes the signal; a class needs a codec on the instance.
**More:** [Signals in a plain answer](/signals/#signals-in-a-plain-answer).

### respondScript

```kotlin sample=none
suspend fun ApplicationCall.respondScript(script: String, attributes: Map<String, String> = emptyMap())
```

**Use it when** the answer is a script and nothing else. On Spring that is `datastarScript`.

```kotlin tab="Ktor" group=scriptanswer label="Framework" sample=ktor-routing
get("/horn") {
    call.respondScript("console.log('Merigall sounds the horn')")
}
```

```kotlin tab="Spring" group=scriptanswer sample=spring
@GetMapping("/horn")
fun horn(): ResponseEntity<String> = datastarScript("console.log('Merigall sounds the horn')")
```

**Watch out:** text from a reader never goes into the script as it is; see the link. **More:**
[Security, no script breakout](/security/#no-script-breakout).

## On a stream

### patchElements

```kotlin sample=none
suspend fun patchElements(
    elements: String,   // or Html
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    namespace: ElementNamespace = ElementNamespace.DEFAULT,
    useViewTransition: Boolean = false,
    viewTransitionSelector: String? = null,
    eventId: String? = null,
    retry: Duration? = null,
)
suspend inline fun DatastarStream.patchElements(selector: String? = null, /* the same options */ block: TagConsumer<*>.() -> Unit)
```

**Use it when** the page should show new or changed HTML. The `selector` says where, the `mode`
says how, and the last overload takes the kotlinx.html DSL.

```kotlin sample=stream
patchElements("""<li>Gorvek takes the gate</li>""", selector = "#roll", mode = ElementPatchMode.APPEND)
patchElements(selector = "#roll", mode = ElementPatchMode.APPEND) {
    li { +"Merigall counts the dead" }
}
```

**Fails when** a mode other than the default or `REPLACE` has no selector:
`DatastarEventValidationException`. **More:** [the eight patch modes](/protocol/#the-eight-patch-modes).

### removeElements

```kotlin sample=none
suspend fun removeElements(
    selector: String,
    useViewTransition: Boolean = false,
    viewTransitionSelector: String? = null,
    eventId: String? = null,
    retry: Duration? = null,
)
```

**Use it when** an element should leave the page. As an event, `PatchElements.remove(selector)`.

```kotlin sample=stream
removeElements("#quest-7")
```

**Watch out:** a selector that matches nothing patches nothing, and the client only logs it.
**More:** [Removing elements](/protocol/#removing-elements).

### patchSignals

```kotlin sample=none
suspend fun patchSignals(signals: String, onlyIfMissing: Boolean = false, eventId: String? = null, retry: Duration? = null)
suspend fun patchSignals(vararg signals: Pair<String, Any?>, onlyIfMissing: Boolean = false, eventId: String? = null, retry: Duration? = null)
suspend inline fun <reified T> DatastarStream.patchSignals(value: T, onlyIfMissing: Boolean = false, eventId: String? = null, retry: Duration? = null)
```

**Use it when** the server sets what the page's signals hold. Pairs are the short form, JSON text
the raw one, and a value goes through the codec.

```kotlin sample=stream
patchSignals("health" to 80, "draft" to null)
patchSignals("""{"hero":"Gorvek"}""", onlyIfMissing = true)
```

**Watch out:** `null` removes a signal, and a name the client cannot hold, such as `__proto__`,
throws before anything is sent. **More:** [Patching signals back](/signals/#patching-signals-back).

### removeSignals

```kotlin sample=none
suspend fun removeSignals(vararg names: String, eventId: String? = null, retry: Duration? = null)
```

**Use it when** a signal should be gone, not empty. A dotted name reaches a nested one.

```kotlin sample=stream
removeSignals("draft", "form.email")
```

**Watch out:** a name under another removed name is left out, since the parent takes it with it.
**More:** [Patching signals back](/signals/#patching-signals-back).

### executeScript

```kotlin sample=none
suspend fun executeScript(
    script: String,
    autoRemove: Boolean = true,
    attributes: Map<String, String> = emptyMap(),
    eventId: String? = null,
    retry: Duration? = null,
)
```

**Use it when** nothing else says it: `redirect`, `replaceUrl` and `pushUrl` are this call with the
script written for you.

```kotlin sample=stream
val hero = "Gorvek of Bonereach"
executeScript("document.title = ${JsonWriter.writeString(hero)}")
```

**Fails when** the script is empty or an attribute name is refused. Quote any text from outside
with `JsonWriter.writeString`. **More:** [Security, no script breakout](/security/#no-script-breakout).

### redirect

```kotlin sample=none
suspend fun redirect(url: String)
```

**Use it when** the browser should load another page, as after a login.

```kotlin sample=stream
redirect("/halls/bonereach")
```

**Fails when** the URL is neither relative nor `http`, `https`, `mailto` or `tel`:
`IllegalArgumentException`, so `javascript:` never reaches a page. **More:**
[Live views](/live-views/#the-address-bar-belongs-to-the-server).

### replaceUrl

```kotlin sample=none
suspend fun replaceUrl(url: String)
```

**Use it when** the address bar should name the state the server just rendered, and the back
button should not fill up with it.

```kotlin sample=stream
replaceUrl("/search?q=merigall")
```

**Watch out:** the browser refuses an address on another origin, and the page is not reloaded.
**More:** [The address bar belongs to the server](/live-views/#the-address-bar-belongs-to-the-server).

### pushUrl

```kotlin sample=none
suspend fun pushUrl(url: String)
```

**Use it when** a step should be a history entry the reader can go back from.

```kotlin sample=stream
pushUrl("/quests/7")
```

**Watch out:** Back fires `popstate` on `window` and loads nothing; the page asks the server for
the earlier view. **More:** [The address bar belongs to the server](/live-views/#the-address-bar-belongs-to-the-server).

### send

```kotlin sample=none
suspend fun send(event: DatastarEvent)
```

**Use it when** you already hold an event, built by a function that knows no framework.

```kotlin sample=stream
send(PatchSignals("""{"health":80}"""))
```

**Fails when** the event is refused by the guard, with the stream already open.
**More:** [Ktor, events you already hold](/ktor/#events-you-already-hold).

### sendAll

```kotlin sample=none
suspend fun sendAll(events: Flow<DatastarEvent>)
```

**Use it when** the events come as a flow and each should go out as it arrives.

```kotlin sample=stream
sendAll(flowOf(PatchElements("""<p id="gate">Open</p>"""), PatchSignals("""{"health":80}""")))
```

**Watch out:** it returns when the flow completes; a flow that never does keeps the stream open.
**More:** [Spring WebMVC, a flow as the response](/spring-webmvc/#a-flow-as-the-response).

### sendLatest

```kotlin sample=none
suspend fun <S> sendLatest(
    states: Flow<S>,
    minInterval: Duration = Duration.ZERO,
    resumeFrom: String? = null,
    render: suspend (S) -> List<DatastarEvent>,
)
```

**Use it when** a view should follow a state: it renders the newest state, at most once per
`minInterval`, and sends nothing when the bytes match the last send.

```kotlin sample=stream
val health = MutableStateFlow(80)
sendLatest(health, minInterval = 50.milliseconds) { hp ->
    listOf(PatchElements("""<p id="health">Gorvek has $hp</p>""", selector = "#health"))
}
```

**Watch out:** `minInterval` must be zero or a finite positive duration. **More:**
[Live views](/live-views/).

### comment

```kotlin sample=none
suspend fun comment(text: String = "keep-alive")
```

**Use it when** a quiet stream needs a sign of life for a proxy. The plugin or bean sends one by
itself every `heartbeat`.

```kotlin sample=stream
comment("Merigall still watches")
```

**Watch out:** the client ignores it; it is for what sits between. **More:**
[Heartbeats](/operations/#heartbeats).

## On a request

### readSignals

```kotlin sample=none
suspend fun ApplicationCall.readSignals(): Signals
suspend inline fun <reified T : Any> ApplicationCall.readSignals(): T?
fun HttpServletRequest.readSignals(streamlord: Streamlord = Streamlord.Default): Signals   // and readSignals<T>(streamlord): T?
suspend fun ServerWebExchange.readSignals(streamlord: Streamlord = Streamlord.Default): Signals   // and readSignals<T>(streamlord): T?
```

**Use it when** a handler needs what the page sent. Without a codec you read by name; with one,
`readSignals<T>()` fills your class and gives `null` when no signals came.

```kotlin tab="Ktor" group=read label="Framework" sample=ktor-routing
post("/rest") {
    val hero = call.readSignals().string("hero") ?: "Gorvek"
    val search = call.readSignals<SearchSignals>()
}
```

```kotlin tab="Spring WebMVC" group=read sample=spring-controller
@RestController
class ReadSignalsMvcController(private val streamlord: Streamlord) {
    @PostMapping("/rest")
    fun rest(request: HttpServletRequest): String {
        val hero = request.readSignals(streamlord).string("hero") ?: "Gorvek"
        val search = request.readSignals<SearchSignals>(streamlord)
        return hero + search?.query
    }
}
```

```kotlin tab="Spring WebFlux" group=read sample=spring
@PostMapping("/rest")
suspend fun rest(exchange: ServerWebExchange): String {
    val hero = exchange.readSignals().string("hero") ?: "Gorvek"
    val search = exchange.readSignals<SearchSignals>()
    return hero + search?.query
}
```

**Fails when** the body is not `application/json` (`SignalsMediaTypeException`), is over the limit
(`SignalsTooLargeException`) or the codec cannot read it (`SignalsDecodeException`). Read before
the stream opens, so each can still be a status. **More:** [Signals, without a codec](/signals/#without-a-codec).

### readSignalsOr

```kotlin sample=none
suspend inline fun <reified T : Any> ApplicationCall.readSignalsOr(default: T): T
inline fun <reified T : Any> HttpServletRequest.readSignalsOr(default: T, streamlord: Streamlord = Streamlord.Default): T
suspend inline fun <reified T : Any> ServerWebExchange.readSignalsOr(default: T, streamlord: Streamlord = Streamlord.Default): T
```

**Use it when** a missing set of signals should be your class with its defaults. It is
`readSignals<T>() ?: default`, and it needs a codec.

```kotlin tab="Ktor" group=reador label="Framework" sample=ktor-routing
post("/search") {
    val signals = call.readSignalsOr(SearchSignals())
    call.respondText(signals.query)
}
```

```kotlin tab="Spring WebMVC" group=reador sample=spring-controller
@RestController
class ReadSignalsOrMvcController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    fun search(request: HttpServletRequest): String =
        request.readSignalsOr(SearchSignals(), streamlord).query
}
```

```kotlin tab="Spring WebFlux" group=reador sample=spring-controller
@RestController
class ReadSignalsOrFluxController(private val streamlord: Streamlord) {
    @PostMapping("/search")
    suspend fun search(exchange: org.springframework.web.server.ServerWebExchange): String =
        exchange.readSignalsOr(SearchSignals(), streamlord).query
}
```

**Fails when** `readSignals` does, and the codec on the instance is the built-in one, which cannot
build a class. **More:** [Signals, with a codec](/signals/#with-a-codec).

### readSignalsJson

```kotlin sample=none
suspend fun ApplicationCall.readSignalsJson(): String?
fun HttpServletRequest.readSignalsJson(streamlord: Streamlord = Streamlord.Default): String?
suspend fun ServerWebExchange.readSignalsJson(streamlord: Streamlord = Streamlord.Default): String?
```

**Use it when** you want the raw JSON the page sent, to log it or to pass it on.

```kotlin tab="Ktor" group=readjson label="Framework" sample=ktor-routing
post("/echo") {
    call.respondText(call.readSignalsJson() ?: "{}")
}
```

```kotlin tab="Spring WebMVC" group=readjson sample=spring-controller
@RestController
class ReadJsonMvcController(private val streamlord: Streamlord) {
    @PostMapping("/echo")
    fun echo(request: HttpServletRequest): String = request.readSignalsJson(streamlord) ?: "{}"
}
```

```kotlin tab="Spring WebFlux" group=readjson sample=spring
@PostMapping("/echo")
suspend fun echo(exchange: ServerWebExchange): String = exchange.readSignalsJson() ?: "{}"
```

**Fails when** the body is too large or not declared `application/json`; it gives `null`
when the request carried none. **More:** [Signals, the size limit](/signals/#the-size-limit).

### isDatastarRequest

```kotlin sample=none
val ApplicationCall.isDatastarRequest: Boolean
val HttpServletRequest.isDatastarRequest: Boolean
val ServerWebExchange.isDatastarRequest: Boolean
```

**Use it when** one route answers a bookmark with a whole page and Datastar with a patch.

```kotlin tab="Ktor" group=isdatastar label="Framework" sample=ktor-routing
get("/gate") {
    if (call.isDatastarRequest) call.respondElements("""<p id="gate">Open</p>""")
    else call.respondText("<h1>The gate</h1>", ContentType.Text.Html)
}
```

```kotlin tab="Spring WebMVC" group=isdatastar sample=spring
@GetMapping("/gate")
fun gate(request: HttpServletRequest): ResponseEntity<String> =
    if (request.isDatastarRequest) datastarElements("""<p id="gate">Open</p>""")
    else ResponseEntity.ok("<h1>The gate</h1>")
```

```kotlin tab="Spring WebFlux" group=isdatastar sample=spring
@GetMapping("/gate")
fun gate(exchange: ServerWebExchange): ResponseEntity<String> =
    if (exchange.isDatastarRequest) datastarElements("""<p id="gate">Open</p>""")
    else ResponseEntity.ok("<h1>The gate</h1>")
```

**Watch out:** the header is the client's to send, so it chooses a shape, never grants anything.
**More:** [Live views](/live-views/#the-address-bar-belongs-to-the-server).

## In WebFlux

A flow carries the events these calls send. Each call has an event of the same name:

| On a stream | As an event |
| --- | --- |
| `patchElements(...)` | `PatchElements(...)` |
| `removeElements(selector)` | `PatchElements.remove(selector)` |
| `patchSignals(...)` | `PatchSignals(json)` |
| `removeSignals(names)` | `PatchSignals.remove(names)` |
| `executeScript(script)` | `ExecuteScript(script)` |
| `redirect`, `replaceUrl`, `pushUrl` | `ExecuteScript.redirect`, `.replaceUrl`, `.pushUrl` |

```kotlin sample=spring
@GetMapping("/gate")
fun gate(): ResponseEntity<Flow<ServerSentEvent<String>>> =
    flowOf(
        PatchElements("""<p id="gate">Gorvek opens the gate</p>"""),
        PatchElements.remove("#sentry"),
        ExecuteScript.redirect("/halls/bonereach"),
    ).asDatastarResponse()
```
