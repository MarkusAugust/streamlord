---
title: "1. A page that remembers a value"
description: "What Datastar does in the browser before any server is involved: a signal, an attribute that shows it, and a button that changes it."
---

Streamlord is a Kotlin library for Datastar. So before any Kotlin, this chapter shows what
Datastar does on its own, in the browser. Every later chapter builds on it.

You do not need to install anything to follow along. The examples on this page run right here.

## Datastar is attributes

Datastar is a small JavaScript file. You load it once in your page:

```html
<script type="module" src="https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js"></script>
```

After that you write no JavaScript. You add attributes that start with `data-` to your HTML, and
Datastar reads them.

## A value the page keeps

Gorvek keeps count of the heads on his wall. Here is a page that keeps that count:

```html
<div data-signals:heads="0">
  <p>Heads on the wall: <span data-text="$heads"></span></p>
  <button data-on:click="$heads++">Hang one more</button>
</div>
```

Try it. This is the same HTML, running on this page:

<div class="live-example">
<div data-signals:heads="0">
  <p>Heads on the wall: <span data-text="$heads"></span></p>
  <button class="lt-button" data-on:click="$heads++">Hang one more</button>
</div>
</div>

Three attributes do the work:

- `data-signals:heads="0"` creates a value named `heads` and sets it to `0`. Datastar calls a
  value like this a **signal**.
- `data-text="$heads"` makes the span show the signal. You read a signal by writing `$` in front
  of its name.
- `data-on:click="$heads++"` runs when the button is clicked. `$heads++` adds one to the signal.

Notice what is missing. Nothing tells the span to change. When a signal changes, every element
that reads it updates by itself.

## Show something only some of the time

`data-show` hides an element while its expression is false, and shows it when it turns true:

```html
<p data-show="$heads >= 3">Merigall stops at the door and stares at the wall.</p>
```

This line reads the same `heads` signal as the counter above. It is hidden now. Click "Hang one
more" until the count reaches 3:

<div class="live-example">
<p data-show="$heads >= 3">Merigall stops at the door and stares at the wall.</p>
</div>

The line sits outside the counter's `div`, and it still sees the count. A signal belongs to the
whole page, not to the element that created it.

## What you have now

- A **signal** is a value Datastar keeps in the page.
- `data-signals` creates a signal, `data-text` shows one, and `data-show` shows or hides an element
  by one.
- `data-on:click` runs an expression when the element is clicked.
- Every element that reads a signal updates when the signal changes.

So far no server has been involved. In the next chapter a button asks the server for something,
and the server sends new HTML into the page.
