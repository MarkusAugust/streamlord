---
title: "Security"
description: "Every byte from the browser is untrusted, and the protocol has more sharp edges than it looks."
lengthException: "shortened in a later step"
---

> *Enterprise is a siege. I have watched the Greycloaks take a village with a single open gate;
> Streamlord leaves none.*

## No SSE injection

Selectors, event ids, retry intervals, header values and script attribute names are validated **at construction**.
A selector carrying a newline cannot forge a second `data:` line and smuggle in an event you did
not send. The guard is called `Wire`, it lives in `core.domain`, and it refuses rather than
sanitises. A selector with a line break is a bug in your code, not something to quietly fix.

## No script breakout

`ExecuteScript` neutralises `</script` inside the script body, and `</body>`, `</head>` and
`</html>`, which would make Datastar's client read the patch as a whole document, and a `<script`
after `<!--`, which would keep the element open past its end tag. It HTML-escapes attribute values.
`redirect()` quotes the URL as a JSON string literal and navigates from a `setTimeout`, the way
the official SDKs do, and refuses a URL with a scheme that does more than navigate, such as
`javascript:`, with `IllegalArgumentException`: only a relative URL or an `http`, `https`,
`mailto` or `tel` one is followed. `replaceUrl()` and `pushUrl()` quote it the same way.
Relative is not the same as on your site: `//evil.example/x`, and `/\evil.example/x`, which the
browser reads as the same, are relative and lead to another host, as `https://evil.example/` does.
A URL taken from the request, a `returnTo` or a `next`, is yours to check against the paths you
mean to send people to before you redirect to it.

## JavaScript-safe JSON

The built-in writer escapes U+2028, U+2029, `</` and `<!`, because the JSON it writes ends up in
JavaScript source as well as in JSON parsers. `data-signals` is compiled as an expression on the
client, and JSON you hand to `executeScript` lands in a `<script>` element.

`</` and `<!` are the two that matter in every browser. Inside a `<script>`, `</script>` ends the
element wherever it stands, in a string or not, and the rest of the JSON becomes markup. A
`<!--<script>` does the opposite: the parser then reads the next `</script>` as part of the
script, so the element stays open and takes in the markup after it as script text, up to the
first `-->` and the `</script>` after that, or to the end of the page if no `-->` comes. In Chrome,
`<script>window.a = {"s":"<!--<script>"}</script>` followed by a paragraph and a second script
leaves one script element, which never runs, and no paragraph; written as `\u003c!--<script>`,
both scripts run and the paragraph is there.

U+2028 and U+2029 are line terminators in JavaScript and ordinary characters in JSON. Since
ES2019 a string literal may hold them, so in a current browser a raw one does no harm: in
Chrome 157 with Datastar 1.0.5, `data-signals:r` set to `'{"s":"a<U+2028>b<U+2029>c"}'`, with the
raw characters, gives the same five-character string as the escaped form. An engine older than
Chrome 66, Firefox 62 or Safari 12, and Edge before 79, ends the string at the character and
throws `SyntaxError`, and so does a tool that reads JavaScript by the older rules. Written as
`\u2028`, the JSON means the same thing to every reader, at a cost of three bytes per character.

In `data-signals`, Streamlord also writes `\` as `\u005c`. Before compiling the value of
an attribute it reads, such as `data-signals` or `data-text`, Datastar's client cuts it into
statements at each `;` outside a string, and it reads a quote after a `\` as escaped. Written
as `\\`, `{"path": "C:\\", "sep": ";"}` would be cut inside the second value, and every
signal in the attribute would be lost. The literals the HTML helpers write (`js()`, `set()`,
`setAll()`, the fetch options, the Pro actions and regex filters) write `\`, quotes and `&` as
`\xHH`. In a value attribute they stay whole, and between the double quotes of an attribute
written in a string or a template, a quote in a value cannot end it.

## Signal names the client cannot hold

Every object in a browser already has `constructor`, `toString` and ten other properties from
`Object.prototype`. In Datastar 1.0.5's store, what `__proto__` holds becomes the prototype of the
object holding it. With `{"x": 1}`, `{"0": 1}` or `{"length": 5}` under it the merge throws
halfway, and the bindings already on the page stop redrawing until it is reloaded. With `{}` or
`{"x": null}` it throws nothing, and a second `__proto__` under the first throws nothing either:
`{"__proto__": {"__proto__": {"y": 1}}}` sets `y` on `String.prototype`, so every string on the
page has it, measured under Bun, in Chrome and over a real SSE stream. An object under one of
the others is written into the built-in property before every request that sends signals:
`{"constructor": {"prototype": {"x": 1}}}` sets `x` on `Object.prototype`, and
`{"toString": {"name": 1}}` makes every later request on the page fail. A map of names typed by
users, broadcast to every viewer, could otherwise do any of this to every page that shows it.

So a signal patch never carries such a key, at any depth, whether it came from pairs, a codec or
a JSON string. `patchSignals` checks every key with `SignalNames` and refuses `__proto__` with
any value. A name the DSL writes is checked as the client will read it, after the browser
lowercases the key and the client cuts it at `__` and applies any `__case`, and never has such
a part. Streamlord throws instead, before anything is sent;
[Patching signals back](/signals/#patching-signals-back) has the rule. The client itself refuses
nothing, so a server that sends `datastar-patch-signals` without Streamlord has to refuse these
keys the same way.
What you write yourself as an expression, such as `dataSignals("{constructor: {...}}")`, is
JavaScript, and is not checked.

## Bounded input

Incoming signals are capped (1 MiB by default; [`maxSignalsSize`](/signals/#the-size-limit) changes it) and the cap applies *while
reading*:

- a declared `Content-Length` above the limit is rejected before a single byte is read;
- a chunked body is cut off one byte past the limit;
- nothing larger than the cap ever sits in memory.

The cap is the same for the `datastar` query parameter that `@get` and `@delete` send, but the
server's limit on the request line comes long before it. Measured with the signal `{"q": "aaa…"}`:

| Server | Refused from a request line of about | With |
|---|---|---|
| Ktor on Netty | 4 KiB | 400 |
| Spring WebFlux (Reactor Netty) | 4 KiB | 414 |
| Ktor on CIO, Ktor on Tomcat, Spring on Tomcat | 8 KiB | 400 |
| Ktor on Jetty, Spring on Jetty | 8 KiB | 431, then 414 |

The request never reaches your handler, and Datastar's client reports an `error` and does not
try again. Send signals that can grow, such as a long text or a list, with `@post`, which carries
them in the body.

Signals read into a type are refused when objects and arrays nest more than 64 deep, before any
codec sees them. kotlinx.serialization reads a `JsonElement` by recursion, and twenty kilobytes
of `[` overflowed its stack: a `StackOverflowError` is no exception, so it went past every
handler to a 500. The limit is `Streamlord.MAX_SIGNALS_DEPTH`, the same 64 the built-in parser
and writer keep, so Jackson's own limits, 500 in Jackson 3 and 1000 in Jackson 2, are never
reached.

The parser caps nesting depth at 64 and the length of a number at 1000 characters, rejects
everything RFC 8259 rejects, and is run on every build against twenty thousand random inputs and
twenty thousand mutated documents, from fixed seeds, so the same ones each time. The second cap is there because a
million digits fit inside one mebibyte, and turning them into a number took over twenty seconds.

**You have two things to do here:** map `SignalsTooLargeException` to `413`, and map a body that
is not the signals you expected to `400`. The second is `JsonParseException` from the built-in
reader and `SignalsDecodeException` from a codec, and unmapped they are a `500`: a stranger
posting `query=gate` where JSON was expected gets a stack trace's worth of blame put on your
server. Any other `SignalsCodecException`, a value JSON cannot hold on the way out, is your own
bug, and a `500` is right for it. A third, `SignalsMediaTypeException`, is a body not declared
`application/json`, which [Forms from other sites](#forms-from-other-sites) explains; it is a
`SignalsDecodeException`, so it is a `400` if you map nothing more, and a `415` if you do.
Streamlord will not register a handler behind your back. On Spring it ships one you import
yourself, `StreamlordExceptionHandler`; on Ktor it is four handlers in `StatusPages`.

Without `StatusPages`, Ktor 3.6 answers an unhandled exception with a `500` whose body is the
exception's message, as `text/plain`, on CIO, Netty, Tomcat and Jetty alike. Streamlord's
messages then reach whoever sent the request: `Unexpected end of input (at position 5)` for
`?datastar={"a":`, `Incoming signals are 1100008 in size; the limit is 1048576` for a body that
is too large, and the type a codec failed to decode into. Map the four exceptions below, and
put a catch-all `exception<Throwable>` in `StatusPages` that answers `500` without the message,
so that nothing your own code throws is shown either.

```kotlin sample=ktor-application
install(StatusPages) {
    exception<SignalsTooLargeException> { call, _ ->
        call.respond(io.ktor.http.HttpStatusCode.PayloadTooLarge)
    }
    exception<JsonParseException> { call, _ ->
        call.respond(io.ktor.http.HttpStatusCode.BadRequest)
    }
    exception<SignalsDecodeException> { call, _ ->
        call.respond(io.ktor.http.HttpStatusCode.BadRequest)
    }
    exception<SignalsMediaTypeException> { call, _ ->
        call.respond(io.ktor.http.HttpStatusCode.UnsupportedMediaType)
    }
    // Everything else: a 500 that does not show the message.
    exception<Throwable> { call, _ ->
        call.respond(io.ktor.http.HttpStatusCode.InternalServerError)
    }
}
```

On Spring, WebMVC and WebFlux annotated controllers alike, import the advice where you configure
the application:

```kotlin sample=spring-controller
@org.springframework.context.annotation.Configuration
@org.springframework.context.annotation.Import(StreamlordExceptionHandler::class)
class WebConfig
```

It answers with the status and no body, so nothing of a codec's message reaches the client, and
it has the lowest precedence: an advice of your own that handles the same exceptions, or
`Exception`, decides instead when its `@Order` comes first; one with no `@Order` of its own ties
with it, and Spring's registration order picks. A status needs a response that has not started, so
read the signals before the stream opens: once a stream has sent its first event, or its first
heartbeat comment, at most five seconds after it opened while a heartbeat is on, the handler throws
the exception on and the container cuts the stream off, which Datastar's client retries. An advice
of your own should do the same when `response.isCommitted`: an answer there ends the stream as if
it had finished, and the client does not come back.

## CSP

Datastar compiles attribute expressions with `new Function`, which a strict `script-src` blocks:
without CSP mode, a policy has to allow `'unsafe-eval'` in `script-src` or no expression on the
page runs. A `data-nonce` on the `<html>` element switches the client to compiling through
nonce-bearing script elements instead, and the value in that attribute has to be the value in the
response's `Content-Security-Policy` header. The aliased bundle, which reads `data-star-*`
attributes, reads it from `data-star-nonce`; `dataNonce` writes the name
[`DatastarAttributes.prefix`](/html-dsl/#the-aliased-bundle) gives.

CSP mode changes how an expression is compiled, not what it may do. Every `data-*` expression is
still code your page runs, with the page's own rights, so a value from a user written into one is
script injection whatever the policy says. Keep user input out of expressions: put it in markup
through `interpolate` or the DSL, which escape it, or in a signal the expression reads.

Install the plugin and read the nonce off the call. Both ends come from one variable, so they
cannot drift:

```kotlin sample=ktor-application
install(CspNoncePlugin)

routing {
    get("/dashboard") {
        val nonce = call.cspNonce

        call.respondText(contentType = io.ktor.http.ContentType.Text.Html) {
            kotlinx.html.stream.createHTML().html {
                dataNonce(nonce)
                body {
                    div { dataSignals("count" to 0) }
                }
            }
        }
    }
}
```

Spring WebMVC is the same thing as a filter bean:

```kotlin sample=spring
@Bean
fun cspNonceFilter(): CspNonceFilter = CspNonceFilter()

@GetMapping("/dashboard", produces = ["text/html;charset=UTF-8"])
fun dashboard(request: HttpServletRequest): String =
    kotlinx.html.stream.createHTML().html {
        dataNonce(request.cspNonce)
        body {
            div { dataSignals("count" to 0) }
        }
    }
```

On WebFlux the filter is yours, because a `WebFilter` returns a `Mono` and that is the one
dependency this adapter will not take. The Streamlord half is a single call:

```kotlin sample=none
class CspNonceWebFilter : WebFilter {
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        exchange.installCspNonce()
        return chain.filter(exchange)
    }
}
```

`exchange.cspNonce` then reads it back in the handler, exactly as `call.cspNonce` does.

A page written as a string takes the nonce through `interpolate`, which escapes it: the client
reads `data-nonce` as it stands, never as an expression, so the placeholder is an ordinary one.

```kotlin sample=statements
val nonce = CspNonce.generate()

interpolate { """<html data-nonce="${+nonce}"><body></body></html>""" }
```

### The policy is yours

The default policy is `CspNonce.starterPolicy`, which is deliberately strict and deliberately
small: same-origin everything, scripts from this origin or carrying the nonce, no plugins, a
`<base>` that cannot be moved, and [Trusted Types](https://developer.mozilla.org/en-US/docs/Web/API/Trusted_Types_API)
required:

```text
default-src 'self'; script-src 'self' 'nonce-…'; object-src 'none'; base-uri 'self';
require-trusted-types-for 'script'; trusted-types datastar
```

In CSP mode Datastar's client creates one Trusted Types policy, named `datastar`
(`CspNonce.TRUSTED_TYPES_POLICY`), and passes through it every string it turns into markup or a
script: a patch, a script it patches in, a compiled expression. The browser then refuses any other
code on the page that writes a string into the DOM as markup or a script, which is where most
script injection lands. Two things a patch can carry are refused as well, because the client
copies them with `setAttribute`, which takes no Trusted Types value: an inline `on*` attribute,
which the nonce policy blocks anyway, and a `<script src>`; load such a script from the page
instead. A library of your own that creates a policy needs its name added after `datastar`. A
browser without Trusted Types ignores both directives.

The policy name is allowed once, and Datastar creates it once: a second copy of the bundle on the
page, from another URL, finds the `data-nonce` the first removed, so it never enters CSP mode or
creates the policy, and its expressions are blocked by the nonce policy instead (measured in
headless Chrome 153 on the 1.0.5 bundle). Load one copy. The starter policy does not add
`'allow-duplicates'`, which would let any script that runs after Datastar create a `datastar`
policy of its own that passes every string through.

To go back to the policy without Trusted Types, name it yourself:

```kotlin sample=ktor-application
install(CspNoncePlugin) {
    policy = { n -> "default-src 'self'; script-src 'self' 'nonce-$n'; object-src 'none'; base-uri 'self'" }
}
```

```kotlin sample=spring
@Bean
fun cspNonceFilter(): CspNonceFilter =
    CspNonceFilter(policy = { n -> "default-src 'self'; script-src 'self' 'nonce-$n'; object-src 'none'; base-uri 'self'" })
```

The starter policy is somewhere to start, not an answer, and the first thing it does in a real
application is break something you then have to name. Replace it as soon as you know what your
page loads:

```kotlin sample=ktor-application
install(CspNoncePlugin) {
    policy = { nonce ->
        "default-src 'self'; script-src 'self' 'nonce-$nonce'; " +
            "img-src https://cdn.example.com"
    }
    reportOnly = true
}
```

`reportOnly = true` writes `Content-Security-Policy-Report-Only` instead, so the browser logs
what the policy would have blocked and blocks nothing. On an application that has never had a
policy, spend a deploy or two there first. Setting `policy = null` generates the nonce and writes
no header at all, for when a proxy or a header writer of your own already writes the policy. That
writer has to take the nonce from the request, `call.cspNonce` on Ktor and the
`CspNonceFilter.ATTRIBUTE` request attribute on Spring, so the two halves agree; Spring Security's
own CSP writer takes one fixed string and cannot.

### Three things the client does that will catch you out

All three are in Datastar 1.0.5's `engine/csp.ts`, and none of them announce themselves:

- **The nonce is read once, from `<html>`, when the client loads**, and the attribute is removed
  immediately after. A nonce patched into the page later does nothing, because CSP mode was
  already decided.
- **A missing `data-nonce` fails quietly.** The client stays on `Function(...)` and your
  `script-src` is what blocks the expressions. A page that loads is not evidence that the nonce
  arrived, which is why the test below is worth writing.
- **An empty `data-nonce` throws `NonceRequired`** and the client does not start. The plugin, the
  filter and `dataNonce` all refuse an empty nonce before it reaches the markup, so this one can
  only happen if you write the attribute yourself, and then both editors flag it. They warn too on
  a nonce that is no base64 value, which a browser ignores in the policy, and say nothing of one a
  template fills in.

Patched-in scripts are the exception that needs no work from you: Datastar re-creates every
`<script>` it patches in and gives it the page's nonce. Never put a stream response's nonce on an
injected script, because the policy that governs it is the one that came with the document.

### CSP mode needs a server that answers the document

A nonce is per response, so the document itself has to be generated per request. A site served
from static files or a CDN cannot have one: every reader would get the same value out of the same
file, which is a constant, and a constant is not a nonce. This documentation site is in exactly
that position, which is why it runs Datastar without CSP while the page below, served by a Ktor
route, runs under a real policy.

If your pages are static, the honest answer is that Datastar's CSP mode is not available to you,
since the client has no hash-based alternative to `data-nonce`. What is still worth doing is the
rest of a policy, `object-src 'none'` and `base-uri 'self'` and a tight `default-src`, set as
headers by your host, with the expression compiler left out of it.

### A page that really runs under one

[streamlord-live/csp](https://streamlord-live-production.up.railway.app/csp) is served by the
service behind this site, under a policy with no `unsafe-eval` and no `unsafe-inline`, with the
nonce generated per response by the plugin above. The button's label, its click handler and the
counter are all Datastar expressions, so if it counts, every one of them was compiled through a
nonce-bearing script element. The policy it is served under is printed on the page.

### The test worth writing

Request the page from the test host, the way [Testing](/testing/) shows, and assert three things
about the one response: that the body carries a `data-nonce` at all, that the
`Content-Security-Policy` header contains `'nonce-'` followed by that same value, and that a
second request gets a different value. A nonce that repeats is a constant, and a constant is not
a nonce.

## Ordered delivery

Always on, and nothing you configure: every stream Streamlord hands you is locked this way.
One mutex per stream. Concurrent coroutines writing to the same stream never interleave their
frames, so a half-written `data: elements` line cannot appear in the middle of another event.

It matters the moment one endpoint feeds two parts of the page at their own pace. Here a clock
ticks every second while raids are appended to the `<ul id="raids">` already on the page:

```kotlin sample=ktor-routing
get("/watch") {
    call.respondDatastar {
        coroutineScope {
            launch {
                repeat(60) { tick ->
                    patchElements("""<span id="clock">$tick</span>""")
                    delay(1.seconds)
                }
            }
            launch {
                repeat(60) { n ->
                    patchElements(
                        """<li id="raid-$n">The Greycloaks took a village.</li>""",
                        selector = "#raids",
                        mode = ElementPatchMode.APPEND,
                    )
                    delay(2.5.seconds)
                }
            }
        }
    }
}
```

Each coroutine keeps its own pace, and when both are due at the same moment, which goes first is
up to the scheduler. Either way, what reaches the browser is one whole event after another. Two
and a half seconds in, the second raid, `raid-1`, lands between ticks 2 and 3:

```text
event: datastar-patch-elements
data: elements <span id="clock">2</span>

event: datastar-patch-elements
data: selector #raids
data: mode append
data: elements <li id="raid-1">The Greycloaks took a village.</li>

event: datastar-patch-elements
data: elements <span id="clock">3</span>
```

## Explicit API

This is about how Streamlord itself is built, so there is nothing for you to turn on; what you
notice is that autocomplete only offers what was meant to be public. Every published module is
compiled with `explicitApi()` and warnings as errors. Nothing leaves a module by accident, which
means the surface you can depend on is the surface that was meant.

## Raw user HTML

HTML a user wrote has to go through an allowlist sanitizer before it is patched in, such as the
OWASP Java HTML Sanitizer, keeping the tags and attributes you mean to allow and nothing else.
`data-ignore` does not contain it on its own: the user's `</div>` closes your wrapper, and what
follows it is live markup again, and Datastar's client runs every `<script>` it patches in,
`data-ignore` or not.

Wrap the sanitized HTML in `data-ignore` as well. Datastar then skips that element and everything
under it, so a `data-*` attribute that got past the sanitizer is markup and never an expression.

```kotlin sample=html
val fromTheUser = "<p>whatever they typed, sanitized</p>"

div {
    dataIgnore()
    unsafe { +fromTheUser }
}
```

Escaping is the other half, and it belongs wherever the interpolation happens. Hand Streamlord the
placeholders and that is Streamlord, which is what [`interpolate`](/strings/) does. Hand it a
finished string and the provenance is already gone, so the escaping was your template engine's job
and stays there.

## Forms from other sites

A page on any other site can hold this form, and a visitor who is signed in to yours sends it
with their cookies:

```html
<form method="post" action="https://your.site/transfer" enctype="text/plain">
  <input name='{"amount":1000,"to":"gorvek","pad":"' value='"}'>
</form>
```

The body is `{"amount":1000,"to":"gorvek","pad":"="}`, which is JSON. A form may send only
`text/plain`, `application/x-www-form-urlencoded` and `multipart/form-data`, and the browser sends
those without asking your server first. To send `application/json` to another site it has to ask
first, with a CORS preflight, and your server does not say yes.

Datastar's client declares every body that carries signals `Content-Type: application/json`, so
Streamlord refuses a body declared any other way, or not at all, with `SignalsMediaTypeException`
before any codec reads it. `StreamlordExceptionHandler` answers it with `415`, as does the
`StatusPages` block above. A declared type is checked before the body is read. Signals in the
query string, which `@get` and `@delete` send, are not affected, nor is a request with neither a
body nor a `Content-Type`. A request your own page sends with `contentType: 'form'` carries a
form rather than signals: from `@post`, `@put`, `@patch` or `@query` it is refused the same way,
while from `@get` or `@delete` the fields travel in the query string, where no `datastar` parameter
is found, so reading signals from it gives none.

A client of your own that cannot set the header can be let through, at the cost of the check:

```kotlin sample=statements
val streamlord = Streamlord(requireJsonContentType = false)
```

On Ktor, `install(StreamlordPlugin) { requireJsonContentType = false }` does the same.

This closes the cheapest way in, not every way. A handler that changes something on `GET`, or a
CORS policy that answers yes to other sites, opens it again, so keep CSRF tokens or `SameSite`
cookies as well.

## A page on another origin

The page does nothing when clicked, and the console says the request was blocked by CORS policy.
That is a page calling a service on another origin, a documentation site and its demo, a front
end and its API, whose service has not said yes. A refusal is quiet on the page and loud in the
console: the browser names the CORS policy there and not the `403`, the client asks ten more
times over about three minutes, and then gives up with `FetchFailed`. The `datastar-fetch` event
says `retrying` and `retries-failed` on the way, for a page that wants to show it.

The browser asks first. Datastar's client sets `Datastar-Request: true` on every request it
sends, and that header is not one a browser sends unasked, so `@get` is preflighted as well as
`@post`. The service has to answer yes to the header by name:

```kotlin sample=ktor-application
install(CORS) {
    allowHost("docs.example", schemes = listOf("https"))
    allowHeader("Datastar-Request")
    allowHeader(HttpHeaders.ContentType)
    allowHeader("last-event-id")
    allowMethod(HttpMethod.Put)
    allowMethod(HttpMethod.Patch)
    allowMethod(HttpMethod.Delete)
}
```

Needs `ktor-server-cors`. Each line is one refusal less, measured with Chrome 148 against Ktor
3.6.1:

- Without `Datastar-Request` every preflight is a `403` and your handler never runs.
- `Content-Type` is what `@post`, `@put`, `@patch` and `@query` need, since they declare their
  body `application/json`.
- `last-event-id` is sent when a stream whose events carried an `eventId` reconnects. Without the
  line the stream opens, and its first reconnect is refused, which no first test shows.
- Ktor answers yes to `GET`, `POST` and `HEAD` on its own; `@put`, `@patch` and `@delete` are
  named, and `@query` needs `allowMethod(HttpMethod("QUERY"))` as well.

`Accept` needs no line, and Ktor tells the browser it may keep a preflight for a day without
being asked to. The browser keeps it by URL, method and header names, and `@get` carries the
signals in the URL, so each new set of signals is asked about again; `@post` to one URL is asked
about once.

In development the page is usually on `http://localhost` with a port. That is another origin too,
and the port is part of its name:

```kotlin sample=ktor-application
install(CORS) {
    allowHost("localhost:4321", schemes = listOf("http"))
}
```

Add that line from a setting production does not have.

On Spring the defaults allow every request header, so `Datastar-Request` needs no line. They also
allow every origin, and `GET`, `HEAD` and `POST` only. Naming origins and methods replaces both
lists, so name them all:

```kotlin sample=spring-controller
@org.springframework.context.annotation.Configuration
class CorsConfig : org.springframework.web.servlet.config.annotation.WebMvcConfigurer {
    override fun addCorsMappings(registry: org.springframework.web.servlet.config.annotation.CorsRegistry) {
        registry
            .addMapping("/**")
            .allowedOrigins("https://docs.example")
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE")
    }
}
```

`@query` needs `"QUERY"` in that list. Once you list `allowedHeaders` yourself,
`Datastar-Request`, `Content-Type` and `last-event-id` go in it. Measured on WebMVC with Spring
7.0; WebFlux is not measured here.

The client sends no cookies to another origin and has no setting that makes it, so a session
cookie does not travel: such a service knows its reader by a token it issued and checks, sent in
the signals or the URL, or sits on the page's own origin. And a policy that answers yes to an
origin answers yes to every page on it, which is what
[Forms from other sites](#forms-from-other-sites) counted on not happening: allow the origins you
serve, by name, over `https`, and `localhost` only where you develop.

## Signals are the reader's

Signals live in the page, where the reader can read and change every one of them from the
browser's console, and they come back with every request as the reader left them. Put nothing in a
signal the reader may not see, a price the server decides or another user's data, and read
nothing from one that the server has not checked: a role, a total or an id from the signals is
what the reader sent, not what you sent. Validate them on the server as you would a form.

## What is still yours

Authentication, authorisation, CSRF tokens, rate limiting and audit logging. Streamlord takes no
view, and nothing enters your chain that you did not install: `CspNoncePlugin` above is opt-in
like everything else. It touches CSRF in two places: it refuses signals a form on another site
can send, as [Forms from other sites](#forms-from-other-sites) describes, and your CSRF token is
just another value in the markup, which the DSL will put wherever you say.
