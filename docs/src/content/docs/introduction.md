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

`selector = "#feed"` says which element to change, and `APPEND` says to add to the end of it. On Spring the same call goes inside a controller, as [your first stream](/first-stream/) shows.

## Why use it

**Everything is Kotlin.** You write both the page and the code that answers it in Kotlin. You use
the framework you already have, Ktor or Spring. The HTML can be written with the kotlinx.html DSL
or with a template engine.

**Mistakes show up while you type.** Datastar code is text inside HTML attributes, such as
`data-on:click="@get('/feed')"`. The Kotlin compiler does not check that text, so a mistake there
would only show up in the browser. Streamlord's plugins for VS Code and IntelliJ check it as you
type:

![VS Code with dataText("$count") underlined in red, and the hover: Kotlin fills in $count here, so the browser never gets the signal. Write signal("count") instead of the string, or count.toString() if you mean Kotlin's value.](../../assets/editor-dollar-trap.png)

This code compiles, but Kotlin replaces `$count` with a number before the browser sees it. The
editor marks it in red. The same check can also run as a test, so your CI catches it too.

**Tests say what you mean.** A test can check that an endpoint added a line to `#feed`. You do not
have to compare raw text.

**Few dependencies.** The core and the adapters need only the Kotlin standard library and
coroutines. `streamlord-kotlinx-html` adds kotlinx.html.

## Does it fit?

- Ktor 3.0 or newer, or Spring Boot 4.1 or newer with WebMVC or WebFlux. Spring Boot 4.0 works with
  Kotlin raised to 2.3. Spring Boot 3 is not supported.
- Kotlin 2.3 or newer, and JDK 17 or newer.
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
