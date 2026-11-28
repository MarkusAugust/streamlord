---
title: "Security checklist"
description: "What to map, set and sanitise so that a Streamlord application holds up against what the browser sends."
---

> *Enterprise is a siege. I have watched the Greycloaks take a village with a single open gate;
> Streamlord leaves none.*

Every byte from the browser is untrusted. Streamlord protects the protocol for you: it refuses a
selector or event id that could forge an extra event, escapes script bodies and JSON, and caps incoming
signals. What is left is a short list of things only you can do. Why each guard exists, and the
measurements, are in [Security checklist, in depth](/security-in-depth/).

## Bounded input

Incoming signals are capped at 1 MiB while they are read ([`maxSignalsSize`](/signals/#the-size-limit)
changes it). Two things are yours: map `SignalsTooLargeException` to `413`, and map a body that is
not the signals you expected to `400`. Unmapped, Ktor 3.6 answers a failure with a `500` whose body
is the exception's message, so a stranger reads your internals; add a catch-all that answers `500`
without it.

```kotlin tab="Ktor" group=status label="Framework" sample=ktor-application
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

```kotlin tab="Spring WebMVC" group=status sample=spring-controller
@org.springframework.context.annotation.Configuration
@org.springframework.context.annotation.Import(StreamlordExceptionHandler::class)
class WebConfig
```

```kotlin tab="Spring WebFlux" group=status sample=spring-controller
@org.springframework.context.annotation.Configuration
@org.springframework.context.annotation.Import(StreamlordExceptionHandler::class)
class FluxWebConfig
```

On Spring, WebMVC and WebFlux annotated controllers alike, the advice answers with the status and no
body. Read the signals before the stream opens: a status needs a response that has not started.
Send signals that can grow, such as a long text, with `@post`, since a server refuses a long
request line before your handler runs. The limits, the nesting cap and the codec details are in
[the depth page](/security-in-depth/#bounded-input-in-detail).

## No script breakout

`executeScript` and the URL calls neutralise what would end a script early, and `redirect()`
refuses a scheme such as `javascript:`. One thing stays with you. A URL taken from the request, a
`returnTo` or a `next`, is yours to check against the paths you mean to send people to before you
redirect to it, because `//evil.example/x` is relative and leads to another host. What the guards
cover is in [the depth page](/security-in-depth/#no-script-breakout).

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
first, with a check request called a CORS preflight, and your server does not say yes.

Datastar's client declares every body that carries signals `Content-Type: application/json`, so
Streamlord refuses a body declared any other way, or not at all, with `SignalsMediaTypeException`,
which the handlers above answer with `415`. Signals in the query string and a request with neither
a body nor a `Content-Type` are not affected. A client of your own that cannot set the header can be
let through, at the cost of the check:

```kotlin sample=statements
val streamlord = Streamlord(requireJsonContentType = false)
```

On Ktor, `install(StreamlordPlugin) { requireJsonContentType = false }` does the same. This closes
the cheapest way in, not every way. A handler that changes something on `GET`, or a CORS policy
that answers yes to other sites, opens it again, so keep CSRF tokens or `SameSite` cookies as well.
The edge cases are in [the depth page](/security-in-depth/#forms-from-other-sites-in-detail).

## A CSRF token on a request

Render the token into an attribute of its own, and name it in the action's `headers`:

```html
<button
  data-csrf="TOKEN"
  data-on:click="@post('/quests', {headers: {'X-CSRF-TOKEN': el.dataset.csrf}})"
>Add</button>
```

Datastar adds each header in `headers` to the request, beside the signals in the body; name the
one your CSRF protection reads. `el.dataset.csrf` reads the token as text, the way
[a value in an expression](/templates/#do-not-render-a-value-into-an-expression) should be read,
and `interpolate` and the kotlinx.html DSL both escape a token you put in `data-csrf`.

## A page on another origin

The page does nothing when clicked, and the console says the request was blocked by CORS policy.
Datastar sets `Datastar-Request: true` on every request, so the browser sends a check request first
even for `@get`, and the service has to say yes to the header by name:

```kotlin tab="Ktor" group=cors label="Framework" sample=ktor-application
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

```kotlin tab="Spring WebMVC" group=cors sample=declarations
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

@Configuration
class MvcCorsConfig : WebMvcConfigurer {
    override fun addCorsMappings(registry: CorsRegistry) {
        registry
            .addMapping("/**")
            .allowedOrigins("https://docs.example")
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE")
    }
}
```

```kotlin tab="Spring WebFlux" group=cors sample=declarations
import org.springframework.context.annotation.Configuration
import org.springframework.web.reactive.config.CorsRegistry
import org.springframework.web.reactive.config.WebFluxConfigurer

@Configuration
class FluxCorsConfig : WebFluxConfigurer {
    override fun addCorsMappings(registry: CorsRegistry) {
        registry
            .addMapping("/**")
            .allowedOrigins("https://docs.example")
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE")
    }
}
```

Ktor needs `ktor-server-cors`. On Spring, naming origins and methods replaces both default lists,
so name them all. In development the page is on `http://localhost` with a port, which is another
origin too: add `allowHost("localhost:4321", schemes = listOf("http"))` from a setting production
does not have.

The client sends no cookies to another origin, so such a service knows its reader by a token it
issued, sent in the signals or the URL. Allow the origins you serve, by name, over `https`. Why each
Ktor line is there, and what the page shows while it is refused, is in
[the depth page](/security-in-depth/#cors-in-detail).

## CSP

Datastar compiles attribute expressions with `new Function`, which a strict `script-src` blocks.
A `data-nonce` on the `<html>` element switches the client to script elements that carry the nonce,
and its value has to be the value in the response's `Content-Security-Policy` header. Install the
plugin and read the nonce off the call; both ends come from one variable, so they cannot drift.
`CspNoncePlugin` is opt-in like everything else:

```kotlin tab="Ktor" group=csp label="Framework" sample=ktor-application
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

```kotlin tab="Spring WebMVC" group=csp sample=spring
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

```kotlin tab="Spring WebFlux" group=csp sample=none
class CspNonceWebFilter : WebFilter {
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        exchange.installCspNonce()
        return chain.filter(exchange)
    }
}
```

On WebFlux the filter is yours; the Streamlord half is the single call `exchange.installCspNonce()`.
A page written as a string takes the nonce through `interpolate`, which escapes it:

```kotlin sample=statements
val nonce = CspNonce.generate()

interpolate { """<html data-nonce="${+nonce}"><body></body></html>""" }
```

CSP mode changes how an expression is compiled, not what it may do, so keep user input out of
expressions. The nonce is per response, so a statically served site cannot use CSP mode. The three
quiet failures and the test worth writing are in [the depth page](/security-in-depth/#csp-in-detail).

### The policy is yours

The default policy is `CspNonce.starterPolicy`, deliberately strict and small: same-origin
everything, scripts from this origin or carrying the nonce, and Trusted Types required. It is
somewhere to start, and the first thing it does in a real application is break something you then
have to name. Replace it as soon as you know what your page loads, and run it in report-only mode
for a deploy or two first:

```kotlin sample=ktor-application
install(CspNoncePlugin) {
    policy = { nonce ->
        "default-src 'self'; script-src 'self' 'nonce-$nonce'; " +
            "img-src https://cdn.example.com"
    }
    reportOnly = true
}
```

`reportOnly = true` makes the browser log what the policy would have blocked and block nothing.
The Trusted Types policy, the plain variant without it and `policy = null` are in
[the depth page](/security-in-depth/#the-policy-without-trusted-types).

### A page that really runs under one

[streamlord-live/csp](https://streamlord-live-production.up.railway.app/csp) is served by the
service behind this site, under a policy with no `unsafe-eval` and no `unsafe-inline`, with the
nonce generated per response by the plugin above. The button's label, its click handler and the
counter are all Datastar expressions, so if it counts, every one of them was compiled through a
script element that carries the nonce. The policy it is served under is printed on the page.

## Raw user HTML

HTML a user wrote has to go through a sanitizer that keeps only the tags and attributes you allow,
such as the OWASP Java HTML Sanitizer. `data-ignore` does not contain it on its own: the user's
`</div>` closes your wrapper, and what follows it is live markup again, and Datastar's client runs
every `<script>` it patches in, `data-ignore` or not. So wrap the sanitized HTML in `data-ignore`
as well: Datastar then skips that element, and a `data-*` attribute that got past the sanitizer
stays markup and never becomes an expression.

```kotlin sample=html
val fromTheUser = "<p>Merigall's note, sanitized</p>"

div {
    dataIgnore()
    unsafe { +fromTheUser }
}
```

Escaping is the other half. [`interpolate`](/syntax/#value) escapes every plain value you mark
or put in a placeholder, and writes a `Trusted` or an `Html` it built as markup, so never wrap a
value from the request in `Trusted`. Hand it a finished string and the escaping was your template
engine's job.

## Signals are the reader's

Signals live in the page, where the reader can change every one of them from the console. Put
nothing in a signal the reader may not see, and read nothing from one that the server has not
checked: a role, a total or an id from the signals is what the reader sent. Validate them on the
server as you would a form. Streamlord refuses signal names such as `__proto__` on the way out; see
[the depth page](/security-in-depth/#signal-names-the-client-cannot-hold).

## What is still yours

Authentication, authorisation, CSRF tokens, rate limiting and audit logging. Streamlord takes no
view, and nothing enters your chain that you did not install. It touches CSRF in two places: it
refuses signals a form on another site can send, as
[Forms from other sites](#forms-from-other-sites) describes, and your CSRF token is just another
value in the markup. A stream you authorised once can be checked again while it runs:
[Streams in production](/operations/#asking-again-while-the-stream-runs).
