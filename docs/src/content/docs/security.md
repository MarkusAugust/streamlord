---
title: "Security checklist"
description: "What Streamlord already protects, and the short list of things that are still yours to do."
---

> *Enterprise is a siege. I have watched the Greycloaks take a village with a single open gate;
> Streamlord leaves none.*

Streamlord already protects the protocol. It refuses a selector or event id that could forge an
extra event, escapes the scripts and JSON it writes, caps incoming signals at 1 MiB, and refuses a
`javascript:` redirect. `patchSignals` refuses a signal name the browser cannot hold safely, such
as `__proto__`, before anything is sent. Values from users are covered by
[Values from outside](/values/).

The rest is this list.

## Bounded input

Answer bad input with a status. Never show a stranger your exception messages, and never log or keep
a request body, which holds user input:

```kotlin tab="Ktor" group=status label="Framework" sample=ktor-application
install(StatusPages) {
    exception<SignalsTooLargeException> { call, _ ->
        call.respond(io.ktor.http.HttpStatusCode.PayloadTooLarge)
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

On Ktor, without the last line, an unexpected failure answers `500` with the exception's message as
the body. On Spring the handler answers with the status and no body.

Read the signals before the stream starts: once it starts, the status is fixed.

## Check where you redirect

`redirect()` refuses `javascript:`, but it cannot know which pages are yours. A `returnTo` or `next`
from the request can send the reader to another site: `//evil.example/x` is a relative URL that
leads to another host. Check such a URL against the paths you allow.

## Forms from other sites

A page on another site can hold a form that posts to yours, and a signed-in visitor sends it with
their cookies. Such a form can send plain text that happens to be JSON, but it cannot declare it
`application/json` without your server agreeing first.

Datastar declares every body of signals it sends as JSON, so Streamlord refuses signals in a body
declared any other way, with `SignalsMediaTypeException`, answered with `415` above. Keep that
check on. `requireJsonContentType = false` turns it off; do that only for a client of your own that
cannot set the header. Signals in the URL, as `@get` and `@delete` send them, are not checked.

It closes the cheapest way in, not every way. A handler that changes something on `GET` lets such a
form through anyway, and so does a CORS policy that allows other sites. Use CSRF tokens or
`SameSite` cookies as well. To send a CSRF token with a Datastar request, render it into an
attribute and name it in `headers`:

```html
<button
  data-csrf="TOKEN"
  data-on:click="@post('/quests', {headers: {'X-CSRF-TOKEN': el.dataset.csrf}})"
>Add</button>
```

Name the header your CSRF protection reads.

## A page on another origin

If your page is served from another origin than the server, its clicks do nothing until the server
allows the `Datastar-Request` header Datastar sends with every request:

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

Ktor needs `ktor-server-cors`. In development the page on `http://localhost` with a port is
another origin too.

## CSP

A strict Content Security Policy forbids `'unsafe-eval'`, which Datastar normally needs to compile
each expression with `Function`. Put a nonce on the `<html>` element with `data-nonce`, and the
same nonce in the policy header, and Datastar compiles each expression into a script element that
carries the nonce. Streamlord creates both from one value, so they always match:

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

On WebFlux the filter is yours; Streamlord's part is `exchange.installCspNonce()`.

The default policy allows scripts from your own server and those that carry the nonce. Datastar from
a CDN is neither, so give its script the nonce too, or the page never starts:

```kotlin sample=none
script(type = "module", src = "https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js") {
    attributes["nonce"] = nonce
}
```

The default policy is strict and small. Replace it with your own as soon as you know what your page
loads, and try it in report-only mode first, where the browser logs what it would block:

```kotlin sample=ktor-application
install(CspNoncePlugin) {
    policy = { nonce ->
        "default-src 'self'; script-src 'self' 'nonce-$nonce'; " +
            "img-src https://cdn.example.com; " +
            "require-trusted-types-for 'script'; trusted-types datastar"
    }
    reportOnly = true
}
```

The default policy requires Trusted Types and allows one Trusted Types policy, `datastar`, which
Datastar creates when the page has a nonce, for the markup and the scripts it writes. Keep both
directives in a policy of your own, as above. With them the browser refuses three things: a
`<script src>` in a patch; an inline `on*` attribute that a patch morphs onto an element, since
Datastar sets both with `setAttribute`; and markup or a script that any other script on the page
writes. If your page needs any of these, leave both directives out. A browser without
Trusted Types ignores them.

A nonce is made per response, so a site served as static files cannot use this. The plugin and the
filter write the header on every response they see, so a bare `CspNonceFilter()` bean puts the
default policy on every page, a page without `data-nonce` and an error page included. Give it a
policy of your own, or register it for the paths that need it.

When a proxy or a header writer of your own writes the policy, set `policy = null`. Spring
Security's CSP writer cannot be that writer: it takes one fixed string, so it cannot carry a nonce.
With `policy = null` Streamlord makes the nonce and writes no header, and you put the nonce into
your policy: read it with `call.cspNonce`, `request.cspNonce` or `exchange.cspNonce`, or from the
attribute `CspNonceFilter.ATTRIBUTE`.

Datastar reads the nonce from `<html>` once, as the page loads. If `data-nonce` is missing or
differs from the header, the policy blocks every expression, and only the browser console says
why.

A nonce does not make an expression safe. Every `data-*` expression on the page runs, and so does
every inline `<script>` in a patch, because Datastar gives it the page's nonce. Such a script needs
no nonce of its own. Keep values from outside out of expressions and patches, as [Values from
outside](/values/) shows.

With the aliased bundle the attribute is `data-star-nonce`, which `dataNonce` writes once you set
[the aliased prefix](/syntax/#the-aliased-prefix).

## Raw user HTML

HTML a user wrote must go through a sanitizer that keeps only the tags you allow, such as the OWASP
Java HTML Sanitizer. It must strip every `<script>`: Datastar runs each script a patch brings in,
inside `data-ignore` or not. Then wrap the sanitized HTML in `data-ignore`, so Datastar never
treats an attribute in it as code:

```kotlin sample=html
val fromTheUser = "<p>Merigall's note, sanitized</p>"

div {
    dataIgnore()
    unsafe { +fromTheUser }
}
```

`data-ignore` alone is not enough: a `</div>` in the user's HTML would close your wrapper.

## Never trust signals

The reader can change every signal from the browser's console. Put nothing in a signal the reader
may not see, and check every signal you read on the server, as you would a form field.

## What is still yours

Authentication, authorisation, rate limiting and audit logging. Streamlord adds nothing to your
request chain that you did not install. A stream you allowed once can be checked again while it
runs: [Production](/operations/#check-access-while-a-stream-runs).
