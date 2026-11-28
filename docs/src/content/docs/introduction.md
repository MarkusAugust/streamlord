---
title: "Introduction"
description: "A Datastar toolchain for Kotlin: an SDK for Ktor and Spring, assertions for your tests, an analysis for your CI, and two editor extensions."
---

Streamlord is a [Datastar](https://data-star.dev) toolchain for Kotlin: an SDK for Ktor and Spring,
assertions for your tests, an analysis for your CI, and two editor extensions.

**Start here:** [install it](/install/) and [send your first stream](/first-stream/).

## The same endpoint, twice

One route that adds a line to a list and updates a counter. First by hand, against the protocol:

```kotlin sample=ktor-routing
get("/feed") {
    call.response.header("Cache-Control", "no-cache")
    call.response.header("X-Accel-Buffering", "no")
    if (call.request.local.version == "HTTP/1.1") {
        call.response.header("Connection", "keep-alive")
    }
    call.respondBytesWriter(ContentType.Text.EventStream) {
        writeStringUtf8("event: datastar-patch-elements\n")
        writeStringUtf8("data: selector #feed\n")
        writeStringUtf8("data: mode append\n")
        writeStringUtf8("data: elements <li>A new head hangs on the wall</li>\n\n")
        flush()
        writeStringUtf8("event: datastar-patch-signals\n")
        writeStringUtf8("data: signals {\"heads\":13}\n\n")
        flush()
    }
}
```

Then with Streamlord:

```kotlin sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
            li { +"A new head hangs on the wall" }
        }
        patchSignals("heads" to 13)
    }
}
```

Both send the same bytes, and the same headers to a request that keeps the connection open. The
difference is what the first one leaves to you: flushing every [event](/words/#event), prefixing every line of
markup, refusing a [mode](/words/#mode) that has no [selector](/words/#selector), escaping the JSON, and the three headers a [stream](/words/#stream)
needs. [What a hand-written stream gets wrong](/operations-in-depth/#what-a-hand-written-stream-gets-wrong)
lists each one.

## Four tools, designed together

With Datastar your server
sends HTML and [signal](/words/#signal) [patches](/words/#patch) down one Server-Sent Events connection, and the browser applies
them. There is no client bundle of yours to build, no JSON API to design, and no second model of
your page living in a framework.

Streamlord is four tools, designed together. Adopt one, or all four:

- **The SDK.** Adapters for [Ktor](/ktor/) and [Spring](/spring-webmvc/) over one core that
  speaks the Datastar 1.0.5 protocol exactly. Ktor is the Sword, Spring is the Shield. Neither is
  the port the other was bolted onto, and Ktor and Spring WebMVC put identical bytes on the wire.
- **Assertions for your tests.** `streamlord-test` reads a response back into the events it
  carried, so a [test](/testing/) says what the endpoint meant instead of comparing bytes. It
  binds no test framework, and it reads a Ktor test response, a Spring one, or a stream that stays
  open.
- **The analysis.** Datastar lives inside attribute values and Kotlin strings, where no compiler
  looks. [`streamlord-analysis`](/analysis/) reads them, and one test fails the build on a
  mistake in CI, even in a file no editor ever opened.
- **The editors.** A [VS Code extension and an IntelliJ plugin](/editors/) run the same analysis
  as you type, with the fix a click away. The code on this site is highlighted by the very same
  grammars.

The last two are the ones no other Datastar library on the JVM has.

![VS Code with dataText("$count") underlined in red, and the hover: Kotlin interpolates $count here; the browser will never see a signal. Write signal("count").](../../assets/editor-dollar-trap.png)

That is `dataText("$count")` in VS Code. It compiles, because `count` is a parameter, and it would
send the browser whatever number `count` held instead of the signal `$count`. The editor marks it as an error before you
build, and the quick fix rewrites it to `signal("count")`. The same check runs in IntelliJ, and
[in CI](/analysis/) as a test you add, with no editor at all.

## Three ways to write markup

The DSL above is one of three, and none of them is the real one with the others tolerated beside
it. The same patch inside `respondDatastar`, written each way:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=stream
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +"A new head hangs on the wall" }
}
```

```kotlin tab="String" group=markup sample=stream
patchElements(
    """<li>A new head hangs on the wall</li>""",
    selector = "#feed",
    mode = ElementPatchMode.APPEND,
)
```

```kotlin tab="Template" group=markup sample=stream
patchElements(
    pebble.render("feed/head.peb", mapOf("text" to "A new head hangs on the wall")),
    selector = "#feed",
    mode = ElementPatchMode.APPEND,
)
```

The template tab renders `feed/head.peb`, which holds `<li>{{ text }}</li>`. Every entry point
that takes HTML takes a `String`, so a template engine needs no integration: render, then pass
the result. [Pick a markup style](/choosing-a-style/) compares them.

## Does it fit?

It runs on Ktor 3.0 and newer, and on Spring Boot 4 with WebMVC or WebFlux; Spring Boot 3 is not
supported. Your project needs Kotlin 2.2 or newer and JDK 17 or newer.
[Versions](/install/#versions) has the detail.

It replaces the JSON endpoint and the client component you would write for a form, a search box or
a list that updates: the handler reads the signals and answers with the HTML. It keeps your
server-rendered pages, which gain `data-*` attributes. It is not for an application that must work
offline, since every patch comes from your server, and it has nothing to do where the page never
asks the server: Datastar's attributes do that in the browser alone.

## What it costs you

Almost nothing, and that is deliberate. The core carries the Kotlin standard library and
coroutines, and nothing else, not even a JSON library, because it has its own strict RFC 8259
parser and writer. The framework adapters compile against your framework and add no version of
their own. You reach for a codec module only when you want data classes as signals.

[Install Streamlord](/install/) shows the one artifact, or two, that you take.

## What it does not do

It does not render your pages for you, and it has no opinion about how you build HTML beyond
giving you three ways to do it. It does not ship Datastar itself: the client bundle is yours to
include, from a CDN or from your own static files. It does not ship Datastar Pro, and it never
will; the Pro helpers emit the documented attribute names and nothing more, and the bundle and
the licence are yours to bring.

And it does not guess. Where the protocol is ambiguous, Streamlord refuses rather than picks.

> *Every soul in Gallowmark knows my name, and not one knows my face. I took three rubies from
> the Iron Crown of Kell and the land fell apart in my hands. Now I will take one thing from you:
> the belief that the browser must be bought with JavaScript.*
>
> Sarn the Faceless, whom the river-priests of Thurn call the Lord of Streams
