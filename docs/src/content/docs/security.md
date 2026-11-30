---
title: "Security checklist"
description: "What Streamlord already protects, and the short list of things that are still yours to do."
---

> *Enterprise is a siege. I have watched the Greycloaks take a village with a single open gate;
> Streamlord leaves none.*

Streamlord already protects the protocol. It refuses a selector or event id that could forge an
extra event, escapes the scripts and JSON it writes, caps incoming signals at 1 MiB, and refuses a
`javascript:` redirect. `patchSignals` refuses a signal name the browser cannot hold safely, such
as `__proto__`, before anything is sent. Values from users are covered by [Values from outside](/values/).

What is left is this list.

## Bounded input

Answer bad input with a status, and never show a stranger your exception messages:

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

On Ktor, without the last line, an unexpected failure answers `500` with the exception's message as
the body. On Spring the handler answers with the status and no body.

Read the signals before the stream starts. Once it has started, the status is fixed.

## Check where you redirect

`redirect()` refuses `javascript:`, but it cannot know which pages are yours. A `returnTo` or
`next` taken from the request can send the reader to another site: `//evil.example/x` is a
relative URL that leads to another host. Check such a URL against the paths you mean to allow.

## Forms from other sites

A page on another site can hold a form that posts to yours, and a signed-in visitor sends it with
their cookies. Such a form can send plain text that happens to be JSON, but it cannot declare it
`application/json` without your server agreeing first.

Datastar declares every body of signals it sends as JSON, so Streamlord refuses signals in a body
declared any other way, with `SignalsMediaTypeException`, answered with `415` above. Keep that check on.
`requireJsonContentType = false` turns it off; do that only for a client of your own that cannot
set the header. Signals in the URL, as `@get` and `@delete` send them, are not checked. A `@post`,
`@put`, `@patch` or `@query` with `contentType: 'form'` sends a form, not JSON, so reading signals
from it fails with the same `415`.

It closes the cheapest way in, not every way. A handler that changes something on `GET`, or a CORS
policy that says yes to other sites, opens it again. Use CSRF tokens or `SameSite` cookies as well. To send
a CSRF token with a Datastar request, render it into an attribute and name it in `headers`:

```html
<button
  data-csrf="TOKEN"
  data-on:click="@post('/quests', {headers: {'X-CSRF-TOKEN': el.dataset.csrf}})"
>Add</button>
```

Name the header your CSRF protection reads.

## A page on another origin

If your page is served from another origin than the server, its clicks do nothing until the server
allows the `Datastar-Request` header that Datastar sends with every request:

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

A strict Content Security Policy blocks how Datastar normally runs expressions. Put a nonce on the
`<html>` element with `data-nonce`, and the same nonce in the policy header, and Datastar switches to
a way the policy allows. Streamlord creates both from one value, so they always match:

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

On WebFlux the filter is yours to write; Streamlord's part is the one call
`exchange.installCspNonce()`.

When a proxy or a header writer of your own writes the policy, set `policy = null`. Streamlord then
makes the nonce and writes no header, and you put the nonce into your policy: read it with
`call.cspNonce`, `request.cspNonce` or `exchange.cspNonce`, or from the attribute
`CspNonceFilter.ATTRIBUTE`. Spring Security's own CSP writer takes one fixed string, so it cannot
carry a nonce.

Datastar reads the nonce from `<html>` once, as the page loads. If `data-nonce` is missing or
differs from the header, the policy blocks every expression, and only the browser console says why. Never give a
script you patch in later a nonce: Datastar sets the page's own nonce on it.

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

A nonce is made per response, so a site served as static files cannot use this.

Without a nonce, Datastar compiles each expression with `Function`, so the policy has to allow
`'unsafe-eval'` in `script-src`. With one, it compiles each expression into a script element that
carries the nonce. Either way every `data-*` expression on the page runs: a nonce does not make an
expression safe, and a value from outside that lands in one still runs. A `<script>` in a patch runs
with the page's nonce too. Keep such values out of expressions and patches, as
[Values from outside](/values/) shows.

The default policy also requires Trusted Types and allows one Trusted Types policy, `datastar`,
which Datastar creates when the page has a nonce, for the markup and the scripts it writes. Keep
both directives in a policy of your own, as above. A browser without Trusted Types ignores them.

With the aliased bundle the attribute is `data-star-nonce`, which `dataNonce` writes once you set
[the aliased prefix](/syntax/#the-aliased-prefix).

## Raw user HTML

HTML a user wrote must go through a sanitizer that keeps only the tags you allow, such as the OWASP
Java HTML Sanitizer. It must strip every `<script>`: Datastar runs each script a patch brings in,
inside `data-ignore` or not. Then wrap it in `data-ignore`, so Datastar never treats an attribute in it as
code:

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

The names in an expression such as `dataSignals("{...}")` are not checked, so never build one from
a request.

## What is still yours

Authentication, authorisation, rate limiting and audit logging. Streamlord adds nothing to your
request chain that you did not install. A stream you allowed once can be checked again while it
runs: [Production](/operations/#check-access-while-a-stream-runs).
