---
title: "Words used here"
description: "Signal, patch, stream, event, selector, mode, morph, one-off answer, codec, Html, Trusted and the mark, in a sentence or two each."
---

## Signal

A named value Datastar keeps in the browser, such as `$heads`. An element that shows it, as
`<span data-text="$heads">` does, updates when it changes, and an action such as `@get` or `@post`
sends the signals with its request, all but those with a `_` at the start of their name or of
any part of their path.
[Read and write signals](/signals/) reads them on the server.

## Patch

A change the server sends to the page. Patching elements puts HTML into the page, where a
[selector](#selector) and a [mode](#mode) say; patching signals sets signals, and a signal patched to
`null` is removed. `patchElements` and `patchSignals` write one each.

## Stream

A `text/event-stream` response that carries [events](#event) one after another. `respondDatastar`
on Ktor and `datastarStream` on Spring WebMVC open one. It closes when your block returns. Hand
over a flow instead and it stays open while the flow produces, except that Spring WebMVC ends it
after its async timeout, 30 seconds on Tomcat, unless you pass `timeout`.

## Event

One message in a stream. Datastar 1.0.5 knows two, `datastar-patch-elements` and
`datastar-patch-signals`. `executeScript` sends its script as the first: a `<script>` appended to
`body`.

## Selector

A CSS selector, such as `#feed`, naming the elements a patch is aimed at: every element it matches. Without one, in the default
mode, Datastar takes the `id` of each top-level element in the patch and [morphs](#morph) the element
on the page with that `id`.

## Mode

How a patch goes in, `ElementPatchMode` in Kotlin. `OUTER`, the default, morphs the target, `INNER`
morphs what is inside it, and `APPEND` adds the patch after its last child.
[The eight patch modes](/protocol/#the-eight-patch-modes) lists them all.

## Morph

How Datastar applies `OUTER` and `INNER`: it compares the new HTML with what is on the page and
changes only what differs. An element that stays is the same element, so it keeps focus, and an
input keeps what the reader typed unless the patch changes its `value`.

## One-off answer

A response that is not a stream: one body of HTML, of signals as JSON, or of JavaScript, which
Datastar patches into the page or runs. `respondElements`, `respondSignals` and `respondScript` send
one on Ktor, and `datastarElements`, `datastarSignals` and `datastarScript` on Spring.

## Codec

What turns signals into a data class of yours and a data class into signals: `readSignals<T>()`
decodes with it, and `patchSignals(value)` and `respondSignals(value)` encode with it. Reading
signals by name, `readSignals().string("title")`, never uses it. The built-in codec handles maps,
lists and plain values, and throws `SignalsCodecException` for a data class either way.
[Which codec](/signals/#which-codec) names the modules that bring one.

## `Html`

Markup that [`interpolate`](/syntax/#html-and-text) built. `patchElements` takes it as it is, and
`.text` is the string.

## `Trusted`

[`Trusted(text)`](/syntax/#trusted) wraps a string you vouch for as markup: `interpolate` writes its
text as it is, not escaped, and not refused where a `String` would be. It is not a sanitizer.

## Mark (`+`)

Inside `interpolate { }`, [`${+value}`](/syntax/#value) marks where a value goes. The `+` does not
escape anything: `interpolate` decides by the kind of value and where it landed. In kotlinx.html,
`p { +name }` is a different function, which adds text, escaped.
