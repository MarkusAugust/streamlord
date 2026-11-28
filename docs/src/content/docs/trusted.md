---
title: "When Trusted is needed"
description: "Most values need no Trusted: where a value lands decides whether interpolate escapes it, stops it, or needs your word."
---

`Trusted` is your word that a value is markup you wrote yourself. `interpolate` then writes it
into the page exactly as it is: not escaped, and not refused where a `String` would be:

```kotlin sample=statements
val badge = "<b>Gorvek</b>"

interpolate { """<p>${+badge}</p>""" }            // <p>&lt;b&gt;Gorvek&lt;/b&gt;</p>
interpolate { """<p>${+Trusted(badge)}</p>""" }   // <p><b>Gorvek</b></p>
```

The `+` only marks where a value goes; `Trusted` says how it is written. Wrap only markup you
built. Never wrap what a user typed: it would reach the page as code.

## Where it is needed

A `String` marked with `+` is already escaped in text and attributes, and an unsafe link is
stopped.

| Where the value lands | Need Trusted? |
|---|---|
| Element text, a comment, `<textarea>`, a plain attribute | No. Escaped. |
| A link: `<a href>`, `<img src>` | No. Escaped; unsafe links throw. |
| A link that loads code, such as `<script src>` or `<base href>` | Yes, unless the markup before the value fixes the host: a whole origin such as `https://cdn.example/`, or a path such as `/js/`. A lone `/` is not enough. |
| A `style` attribute | Yes, unless a number. |
| A Datastar attribute such as `data-text`, `data-on:click` or `data-bind` | Yes, unless a number or boolean. |
| `onclick`, `srcdoc`, a tag or attribute name, an unquoted value, inside `<script>` or `<style>` | Yes. |

Where it says yes, a value without `Trusted` throws.

## A link

```kotlin sample=statements
val url = "javascript:alert(1)"

interpolate { """<a href="${+url}">Gorvek's gate</a>""" }   // throws
```

A relative, `http`, `https`, `mailto` or `tel` link goes in; anything else throws. A `Trusted`
value alone in a link is written as it is, so a `javascript:` link would pass. With other values
beside it, the whole link is checked.

## A script with a file name

`https://` alone does not say whose script it is. Write the site in the markup, and the value is only a
file name.

```kotlin sample=statements
val file = "merigall.js"

interpolate { """<script src="https://cdn.example/${+file}"></script>""" }   // passes
interpolate { """<script src="${+file}"></script>""" }                       // throws
```

## A fragment you rendered

Markup from your own renderer goes in as `Trusted`, or better as the `Html` that `interpolate`
made, which needs nothing extra.

```kotlin sample=statements
val hits = repository.search("gate")

interpolate { """<ul class="lt-list">${+Trusted(renderResults(hits))}</ul>""" }
```

## A color you chose

CSS in a `<style>` is yours to vouch for.

```kotlin sample=statements
val color = Trusted("crimson")

interpolate { """<style>.gorvek-banner { color: ${+color} }</style>""" }
```

## What never to wrap

Text from a request is the one thing `Trusted` is not for. Here a reader's name becomes a program.

```kotlin sample=statements
val name = "x'); steal(); ('"

interpolate { """<button onclick="greet('${+Trusted(name)}')">Greet Merigall</button>""" }   // passes, and runs it
```

Write `+name` there and `interpolate` throws, which is the point. The same button with
`+name`, and the name yours to type:

```kotlin run=onclick
patchElements(
    interpolate { """<button onclick="greet('${+name}')">Greet Merigall</button>""" },
    selector = "#greet",
)
```

**More:** [Why values are refused, Trusted in full](/why-values-are-refused/#trusted-in-full).
