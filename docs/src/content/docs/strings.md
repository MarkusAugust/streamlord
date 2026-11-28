---
title: "Write markup with strings"
description: "Write markup as a Kotlin string: interpolate with +, the multi-dollar literal, @Language, Trusted, composing Html and Spring."
---

To put a value in an HTML string, write the string inside `interpolate { }` and mark each value with `+`.

```kotlin sample=declarations
fun greeting(name: String): Html = interpolate { "<p>Gorvek greets ${+name}</p>" }
// greeting("Merigall") gives <p>Gorvek greets Merigall</p>
```

`interpolate` escapes the value for the place it is written in, and throws where escaping cannot
make it safe, such as a `javascript:` link. [`+value`](/syntax/#value) has the entry. The same
greeting in the three markup styles:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=html
val name = "Merigall"
p {
    +"Gorvek greets "
    +name
}
```

```kotlin tab="String" group=markup sample=statements
val name = "Merigall"
interpolate { "<p>Gorvek greets ${+name}</p>" }
```

```html tab="Template" group=markup
<p>Gorvek greets {{ name }}</p>
```

In the DSL the `+` is kotlinx.html's own "add text", a different `+`. The Template tab is Pebble;
[Render markup from templates](/templates/) has the others.

## Multi-dollar strings

A string with Datastar signals in it is easiest in `$$"""..."""`, on Kotlin 2.2 and newer. A single
`$` stays a dollar, so `$count` reaches the browser as the signal, and `$$count` is Kotlin's own:

```kotlin sample=declarations
@org.intellij.lang.annotations.Language("HTML")
fun counter(count: Int): String =
    $$"""
    <div id="counter" data-signals="{count: $$count}">
        <button data-on:click="$count++">Raise</button>
        <span data-text="$count"></span>
    </div>
    """.trimIndent()
```

On older Kotlin write `${'$'}count`. What goes wrong without it is in
[the `$` trap](/dollar-trap/), and the entry is
[Multi-dollar string](/syntax/#multi-dollar-string).

## `@Language("HTML")`

The annotation on `counter` above makes IntelliJ treat the string as HTML: highlighting, tag
completion, and `data-*` completion with the official Datastar plugin. It comes from
`org.intellij.lang.annotations`, which your build has through the Kotlin standard library, and
Streamlord declares it `compileOnly`. Streamlord's own parameters (`patchElements`,
`PatchElements`, `respondElements`, `datastarElements`, `ElementsResponse`, and `JSON` and
`JavaScript` for signals and scripts) already carry it, so a literal passed straight in needs
nothing. The VS Code extension reads it by its short or qualified name, or a string that opens with
a tag, and treats the string like a template file. Both editors judge the values written into it.

## Values from outside

A string arrives finished, so a check on it cannot tell where a value came from. `interpolate`
keeps each marked value out of the string until the markup is whole, so it knows where each value
lands, and decides by that place and by the kind of value whether to escape it, refuse it, or write
it as markup. Your own `hit` function would be:

```kotlin sample=declarations
fun hit(title: String, url: String): Html =
    interpolate { """<li><a class="lt-link" href="${+url}">${+title}</a></li>""" }
```

A number needs no mark. A value you forget to mark is warned about by the editors, and one test
holds a whole project to it: [the analysis](/analysis/#a-test-over-your-own-sources). Java takes the
values as arguments, [`interpolate("..%s..", value)`](/syntax/#interpolates-value). The places that
refuse a value, and why, are in [Why interpolate refuses a value](/why-values-are-refused/), and the opt-in
check for finished strings is [the guard](/why-values-are-refused/#the-guard).

### When you mean it to be markup

A fragment you rendered yourself is not a user's value. Wrap it in `Trusted`, which writes it as it
stands:

```kotlin sample=statements
val hits = repository.search("gate")

interpolate { """<ul class="lt-list">${+Trusted(renderResults(hits))}</ul>""" }
```

Never wrap anything that came out of a request. Most values need no `Trusted`: see
[When Trusted is needed](/trusted/).

### Markup built from markup

What `interpolate` returns is `Html`. Hand it to `patchElements`, or to another `interpolate`:

```kotlin sample=statements
val heading = interpolate { """<h2 class="lt-heading">${+"Gorvek"}</h2>""" }

interpolate { """<section id="hero">${+heading}<p>${+"<the oath>"}</p></section>""" }
```

In element text it is written as it is, provided it closes what it opens and ends nothing it did not
open. Anywhere else it is judged like a `String`: escaped in `title="..."`, refused in `style` or a
Datastar attribute. Join a list of rows with `joinToHtml()`, never
`joinToString`, which gives a `String` and shows the tags as text: see
[`Html`](/syntax/#html-and-text) and [`joinToHtml()`](/syntax/#jointohtml). The exact cases are in
[Why interpolate refuses a value](/why-values-are-refused/#markup-built-from-markup).

### This is the editors' rule, at run time

As you type, the editors judge each `$name`, `${...}` and `+` value in an HTML string by the place
it is written in. `unescaped-interpolation` means Kotlin writes the value in unescaped, in a place where escaping
would be enough, `unsafe-interpolation` means escaping cannot make it safe, and `interpolate-template` means
a `$name` was written inside an `interpolate` string, so Kotlin fills it in before it can be
escaped. The quick fix marks the values with `+` in `interpolate { }`. Each code is on
[Editor messages](/messages/#unescaped-interpolation), and
[the table](/why-values-are-refused/#the-editors-rule-at-run-time) says what each one says where.

## On Spring

Spring has no auto-configuration, so pass your configured `Streamlord` explicitly:
`datastarElements(html, streamlord = bean)`, `response.toResponseEntity(streamlord = bean)` and
`events.asDatastarResponse(bean)`. With `Streamlord.Default`, which MVC uses otherwise, the guard is
off.

Hand an `Html` to `datastarElements(html)`, not to `ResponseEntity.ok(...)`. That compiles, but
`StringHttpMessageConverter` takes a `String` only, so no converter writes an `Html` as markup.
Where you need the `ResponseEntity` yourself, pass `html.text`.
