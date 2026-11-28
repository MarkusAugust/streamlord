---
title: "Introduction"
description: "Streamlord lets you build interactive web pages in Kotlin, with no JavaScript of your own. It is the Kotlin side of Datastar (data-star.dev)."
---

## How Datastar works

[Datastar](https://data-star.dev) is a small script in the browser. A page that uses it works like this:

1. Your HTML carries attributes that start with `data-`. They say what should happen.
2. The user clicks a button, and Datastar sends a request to your server.
3. Your server answers with new HTML, and Datastar puts it into the page.

There is no JSON API to design and no front-end app to build. The server decides what the page
shows.

```html
<ul id="feed"></ul>
<button data-on:click="@get('/feed')">Hang one more</button>
```

## What Streamlord does

Streamlord writes step 3 for you. This Ktor route answers that button by adding a line to the
list:

```kotlin sample=ktor-routing
get("/feed") {
    call.respondDatastar {
        patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
            li { +"A new head hangs on the wall" }
        }
    }
}
```

`selector = "#feed"` says which element to change, and `APPEND` says to add to the end of it. The
same route on Spring is just as short.

## Why use it

**Your whole page in Kotlin.** You write the HTML and the handlers in one language, in Ktor or in
Spring, as a DSL, a string or a template, whichever you already use.

**Mistakes caught before the browser.** Datastar lives inside attribute values and strings, where
the compiler cannot look. Streamlord's editor plugins for VS Code and IntelliJ read them as you
type, and the same check runs as a test in CI.

![VS Code with dataText("$count") underlined in red, and the hover: Kotlin interpolates $count here; the browser will never see a signal. Write signal("count").](../../assets/editor-dollar-trap.png)

Here Kotlin would fill in `$count` before the browser ever sees it. It compiles, so nothing else
would have told you.

**Tests that read like what you meant.** A test can ask "did this endpoint add a line to `#feed`?"
instead of comparing bytes.

**Small.** The core needs only the Kotlin standard library and coroutines.

## Does it fit?

- Ktor 3.0 or newer, or Spring Boot 4 with WebMVC or WebFlux. Spring Boot 3 is not supported.
- Kotlin 2.2 or newer, and JDK 17 or newer.
- A service written in Java should use the official
  [Datastar Java SDK](https://github.com/starfederation/datastar-java) instead.
- An app that must work offline is a poor fit, since every change comes from your server.

## Start here

[Install Streamlord](/install/), then [send your first stream](/first-stream/). Each page
builds on the one before.

> *Every soul in Gallowmark knows my name, and not one knows my face. I took three rubies from
> the Iron Crown of Kell and the land fell apart in my hands. Now I will take one thing from you:
> the belief that the browser must be bought with JavaScript.*
>
> Sarn the Faceless, whom the river-priests of Thurn call the Lord of Streams
