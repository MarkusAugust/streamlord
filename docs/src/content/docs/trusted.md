---
title: "When Trusted is needed"
description: "Where a value lands decides whether interpolate escapes it, refuses it or takes it only as Trusted."
---

<!--
  Compiled with the site, not shown: every example cell of the table, so a rule that changes breaks
  the build.

```kotlin sample=statements
val name = "Gorvek"
val url = "/heads/1"
val file = "app.js"
interpolate { """<p>${+name}</p>""" }
interpolate { """<p title="${+name}"></p>""" }
interpolate { """<a href="${+url}">Gate</a>""" }
interpolate { """<script src="https://cdn.example/${+file}"></script>""" }
interpolate { """<p style="${+Trusted("color: red")}"></p>""" }
interpolate { """<p data-text="${+Trusted(signal("count"))}"></p>""" }
interpolate { """<p data-nonce="${+name}"></p>""" }
interpolate { """<button onclick="${+Trusted("openGate()")}">Open</button>""" }
interpolate { """<${+Trusted("b")}>${+name}</${+Trusted("b")}>""" }
interpolate { """<style>p { color: ${+Trusted("red")} }</style>""" }
```
-->

`interpolate` judges a marked value by where it lands: it escapes it, refuses it, or takes it only
when you wrap it in `Trusted`.

| Where the value lands | `+value` does | `Trusted(...)` | Example |
|---|---|---|---|
| Element text | Escapes | Not needed; writes markup as it is | `<p>${+name}</p>` |
| A plain quoted attribute | Escapes | Not needed | `<p title="${+name}">` |
| A URL attribute: `href`, `src`, `action` | Escapes; refuses a scheme that runs | Accepted, but the URL is still judged whole | `<a href="${+url}">` |
| A URL that loads code: `<script src>`, `<iframe src>`, `<link href>` | Refuses unless the markup fixes the host | Accepted | `<script src="https://cdn.example/${+file}">` |
| `style` | Refuses, unless a number | Accepted | `<p style="${+Trusted("color: red")}">` |
| A `data-*` that Datastar evaluates | Refuses, unless a number or boolean | Accepted | `<p data-text="${+Trusted(signal("count"))}">` |
| A `data-*` that Datastar reads as text | Escapes | Not needed | `<p data-nonce="${+name}">` |
| An event handler `on*`, or `srcdoc` | Refuses | Accepted | `<button onclick="${+Trusted("openGate()")}">` |
| A tag or attribute name, an unquoted value | Refuses | Accepted | `<${+Trusted("b")}>` |
| Inside `<script>` or `<style>` | Refuses | Accepted | `<style>p { color: ${+Trusted("red")} }</style>` |

Accepted means a word in your source that waives the refusal for that value, and it is right only
for something you wrote. It vouches for itself alone: the other values around it are judged where
its text puts them.

## A link from a request

A URL that is relative, `http`, `https`, `mailto` or `tel` goes in as it is. Anything else throws
`UnsafeInterpolationException` instead of becoming a link that runs.

```kotlin sample=statements
val url = "javascript:alert(1)"

interpolate { """<a href="${+url}">Gorvek's gate</a>""" }   // throws
```

## A script with a file name

`https://` is not enough for a script, since the value could still name another host. Write the
host in the markup, and the value is only a file name.

```kotlin sample=statements
val file = "gate.js"

interpolate { """<script src="https://cdn.example/${+file}"></script>""" }   // passes
interpolate { """<script src="${+file}"></script>""" }                       // throws
```

## A fragment you rendered

Markup from your own renderer goes in as `Trusted`, or better as the `Html` that `interpolate`
made, which needs no waiver.

```kotlin sample=statements
val hits = repository.search("gate")

interpolate { """<ul class="lt-list">${+Trusted(renderResults(hits))}</ul>""" }
```

## A colour you chose

CSS in a `<style>` is yours to vouch for.

```kotlin sample=statements
val colour = Trusted("crimson")

interpolate { """<style>.lt-banner { color: ${+colour} }</style>""" }
```

## What never to wrap

Text from a request is the one thing `Trusted` is not for. Here a reader's name becomes a program.

```kotlin sample=statements
val name = "x'); steal(); ('"

interpolate { """<button onclick="greet('${+Trusted(name)}')">Greet</button>""" }   // passes, and runs it
```

Pass `name` as a plain `+name` and `interpolate` throws, which is the point. **More:**
[Strings, values from outside](/strings/#values-from-outside).
