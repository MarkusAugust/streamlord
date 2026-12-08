---
title: "Values from outside"
description: "How to put a user's name, a search word or any other value from outside into your HTML, and why Streamlord sometimes refuses one."
---

A value that comes from a user must never go into HTML as it is.

## Why it matters

Suppose a user types this as their name:

```html
<img src=x onerror="steal()">
```

Write that name straight into your page, and the browser does not show it as text. It reads it as
HTML and runs `steal()`. That is called an injection.

## Mark the value with +

Write the HTML inside `interpolate { }`, and put `+` in front of each value from outside:

```kotlin sample=statements
val name = "<b>Merigall</b>"

interpolate { "<p>Welcome, ${+name}</p>" }   // <p>Welcome, &lt;b&gt;Merigall&lt;/b&gt;</p>
```

The `+` marks where the value goes, and `interpolate` makes it safe where it landed. In text it
escapes the value, so `<b>` shows as the characters `<b>`. Try your own name:

```kotlin run=escape
patchElements(interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }, selector = "#greeting")
```

In the kotlinx.html DSL you need none of this. `p { +name }` escapes the text too. In a template
your engine escapes it, as long as you never put the value inside a Datastar expression, as
[Write markup](/markup/#a-template) shows.

## Where escaping is not enough

In some places the browser does not show a value, it runs it. Escaping cannot help there, so
`interpolate` throws instead of writing the page:

| Where the value lands | What `interpolate` does |
|---|---|
| Element text, a quoted ordinary attribute such as `title`, a `<textarea>` | Escapes it |
| A Datastar attribute that is not an expression: `data-nonce`, `data-preserve-attr`, `data-ignore`, `data-ignore-morph` | Escapes it |
| A link such as `href` or `src`, or a `<meta>` refresh URL | Escapes it, and throws unless the link is relative or starts with `http`, `https`, `mailto` or `tel` |
| A link that loads code: `src` of `<script>`, `<iframe>`, `<embed>`; `href` of `<link>`, `<base>`, SVG `<script>`; `data` of `<object>` | Throws, unless the markup before it fixes the host, such as `/js/` or `https://cdn.example/`; a lone `/` does not |
| `style`, or a Datastar attribute that runs an expression or names a signal, such as `data-text` or `data-bind` | Throws, unless it is a number (or a boolean, in a Datastar attribute) |
| `onclick` and other event handlers, `srcdoc`, `<script>`, `<style>`, a tag or attribute name, a value in an attribute without quotes | Throws |

A signed Kotlin number, such as an `Int`, is written as it is everywhere: `+` on it is Kotlin's own
and marks nothing.

Here a name lands in `onclick`, and `interpolate` refuses it. Run it and see the message:

```kotlin run=onclick
patchElements(
    interpolate { """<button onclick="greet('${+name}')">Greet Merigall</button>""" },
    selector = "#greet",
)
```

A refusal is a mistake in your markup, not in the user's input. Fix the markup: put the value in
text or in an ordinary attribute, and let Datastar or your script read it from there.

Signal names are not checked for safety: `signal()`, `set()` and the text of
`dataSignals("{...}")` go into the page as they stand, so a signal name taken from a request runs
as code. Name your signals in your own code.

## Markup you built yourself

Sometimes the value is HTML you made yourself, such as a list of rows, to be written as HTML, not
escaped.

If you built it with `interpolate`, it is an `Html`, and `interpolate` writes it as HTML when it
lands in element text:

```kotlin sample=statements
val heading = interpolate { "<h2>${+"The gate"}</h2>" }

interpolate { "<section>${+heading}</section>" }   // <section><h2>The gate</h2></section>
```

If it came from somewhere else, such as your own renderer, wrap it in `Trusted`. That is your word
that it is safe, and `interpolate` writes it exactly as it is:

```kotlin sample=statements
val badge = "<b>Gorvek</b>"

interpolate { "<p>${+Trusted(badge)}</p>" }   // <p><b>Gorvek</b></p>
```

`Trusted` does not check or clean its text. Never wrap text that came from a user, or the
injection above is back. The editors warn when a `String` from outside goes into `Trusted`, and
offer to drop `Trusted` where `interpolate` would escape the value itself. See
[`trusted-outside-text`](/messages/#trusted-outside-text).

## Attributes from a map

Some component libraries give a tag's attributes as a `Map`, or a class that is one. Mark the map
inside the tag, with a space before it, and `interpolate` writes each entry as an attribute:

```kotlin sample=statements
val button = mapOf("class" to "primary", "title" to "Pay \"now\"")

interpolate { "<button ${+button}>Pay</button>" }
// <button class="primary" title="Pay &quot;now&quot;">Pay</button>
```

Each value is judged as the attribute it belongs to, by the table above, so a `javascript:` link or an
`onclick` in the map throws. Wrap a value of your own that is refused, such as an expression for Datastar
or the `src` of a script, in `Trusted`.

- An entry whose value is `null` is left out. `false` is written as `"false"`, so leave `disabled` out of
  the map rather than set it to `false`.
- A name may hold letters, digits, `_`, `:`, `.` and `-`.
- Of two attributes with one name the browser keeps the first, so `class="mine" ${+button}` loses the
  library's class.

## The dollar trap

Datastar writes a signal as `$count`. Kotlin also uses `$` in strings, to fill in a variable. In
a normal Kotlin string, Kotlin wins:

```kotlin sample=none
dataOnClick("$count++")   // if count is 3, the browser gets "3++"
```

It compiles, the button does nothing, and the only sign is an error in the browser console. Three
ways to write it right:

```kotlin sample=html
button { dataOnClick(increment("count")) }   // a helper writes the expression for you
button { dataOnClick($$"$count++") }         // Kotlin 2.2+: in $$"..." a single $ is a dollar
button { dataOnClick("${'$'}count++") }      // any Kotlin version
```

## How you find out

Streamlord tells you:

- **In the editor.** The VS Code and IntelliJ plugins mark a value without `+`, a refused value
  and the `$` trap as you type. The missing `+` and the `$` trap have a fix a click away. See
  [Editors and CI](/editors/).
- **In CI.** The same check runs as a test, so a refused value or the `$` trap in a file nobody
  opened fails the build. A value without `+` fails it only with `checkProject(strict = true)`. See
  [Editors and CI](/editors/#check-the-same-in-ci).
- **When the page is built.** `interpolate` throws for a refused value, and the DSL throws for an
  expression the `$` trap has emptied.

### The guard

A string you build without `interpolate` is not checked at all. To check every piece of HTML before
it is sent, turn on `guardElements`:

```kotlin sample=statements
val streamlord = Streamlord(guardElements = true)
```

It throws for three mistakes: a Datastar attribute whose expression is empty or only operators, as
the `$` trap leaves it when the variable was empty; a misspelled attribute such as `data-onn:click`;
and a patch with no selector whose top-level element has no `id`. It misses the `$` trap when the
variable held a value, so keep the editor and CI checks. In a test, `ElementsGuard.check(html)` runs
its attribute checks on one piece.
