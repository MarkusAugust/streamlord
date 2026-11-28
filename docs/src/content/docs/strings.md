---
title: "Write markup with strings"
description: "Write markup as a Kotlin string: the multi-dollar literal, @Language, interpolate with +, Trusted, composing Html and Spring."
---

A function that returns a triple-quoted string is one of the three supported ways to write markup. Every
place Streamlord takes HTML takes a `String`, and the `Html` that `interpolate` returns.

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

```kotlin sample=ktor-routing
get("/counter") {
    call.respondDatastar { patchElements(counter(3)) }
}
```

The same widget in the three styles, so you can pick:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=html
p {
    +"Gorvek holds the gate against "
    +"three heads"
}
```

```kotlin tab="String" group=markup sample=declarations
fun gorvekGateLine(): Html = interpolate { "<p>Gorvek holds the gate against ${+"three heads"}</p>" }
```

```html tab="Template" group=markup
<p>Gorvek holds the gate against {{ enemy }}</p>
```

## `$$"""..."""`

Kotlin 2.2 and newer. In a multi-dollar string a single `$` is a dollar, so `$count` reaches the
browser as the signal it is, and `$$count` is the Kotlin template. On older Kotlin write
`${'$'}count`. What goes wrong without it is in [the `$` trap](/dollar-trap/), and the entry is in
[Syntax at a glance](/syntax/#multi-dollar-string).

## `@Language("HTML")`

Put `@org.intellij.lang.annotations.Language("HTML")` on a function or parameter, as in the example,
and IntelliJ treats the string as HTML: highlighting, tag completion and `data-*` completion.
Streamlord's own parameters already carry it, so a literal passed straight in needs nothing. The VS
Code extension also reads a string that opens with a tag, or has a `// language=HTML` comment. See
[Syntax at a glance](/syntax/#languagehtml).

## Values from outside

When a value comes from a user, mark it with `+` inside `interpolate { }`. Streamlord escapes it for
where it lands, and refuses it where escaping cannot help:

```kotlin sample=declarations
fun hit(title: String, url: String): Html =
    interpolate { """<li><a class="lt-link" href="${+url}">${+title}</a></li>""" }
```

A `javascript:` URL throws instead of becoming a link that runs. A number needs no mark. The
editors warn about a value you forgot to mark and offer the fix, and one test holds a whole project
to it:

```kotlin sample=test
@Test
fun `no value reaches a page without its mark`() = Analyzer().checkProject(strict = true)
```

The entries are [`interpolate { }`](/syntax/#interpolate--), [`+value`](/syntax/#value) and
[`interpolate("..%s..", value)`](/syntax/#interpolates-value) for Java. Which places refuse which
values, and the reasoning, is in [Why values are refused](/why-values-are-refused/). To turn on
the walk that checks finished strings, see
[the guard](/why-values-are-refused/#the-guard).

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

What `interpolate` returns is `Html`, which you can hand to `patchElements`, or to another
`interpolate`, and it is written as it stands:

```kotlin sample=statements
val heading = interpolate { """<h2 class="lt-heading">${+"Gorvek"}</h2>""" }

interpolate { """<section id="hero">${+heading}<p>${+"<the oath>"}</p></section>""" }
```

A list of rows is joined with `joinToHtml()`, never `joinToString`, which would give a `String` and
show the tags as text. See [`Html`](/syntax/#html-and-text) and
[`joinToHtml()`](/syntax/#jointohtml). The rules for when an `Html` is escaped anyway are in
[Why values are refused](/why-values-are-refused/#markup-built-from-markup).

### This is the editors' rule, at run time

The editors ask the same question of a Kotlin template in an HTML string as you type, and offer
the rewrite to `interpolate` with the values marked. What they say at each place, and the rewrite
before and after, are in
[Why values are refused](/why-values-are-refused/#the-editors-rule-at-run-time).

## On Spring

Spring has no auto-configuration, so the helpers take the bean: `datastarElements(html, streamlord = bean)`.
Hand an `Html` to `datastarElements(html)`, not to `ResponseEntity.ok(...)`: no Spring converter
writes an `Html` as markup. Where you need the `ResponseEntity` yourself, pass `html.text`.
