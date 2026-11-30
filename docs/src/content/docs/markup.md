---
title: "Write markup"
description: "Three ways to write the HTML you send: the kotlinx.html DSL, a string, or a template. Pick the one your team reads best."
---

Every Streamlord call that takes HTML takes a string, and `patchElements` also takes a DSL block.
Here is the same line in each:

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

The Template tab uses Pebble, and `feed/head.peb` holds `<li>{{ text }}</li>`. Any engine works
the same way.

## Which one to pick

- **The DSL** suits small pieces built from data, such as a row per item in a list. You get
  types, completion and compile errors.
- **A string** suits HTML you want to read as HTML, such as a whole section of a page.
- **A template** suits HTML that someone who does not write Kotlin edits, or a project that
  already has templates.

You can mix them. Most projects use templates for whole pages and the DSL for the pieces a
stream sends.

## The kotlinx.html DSL

Add `streamlord-html` to your build, as [Install](/install/) shows. It gives every Datastar
attribute a Kotlin function:

```kotlin sample=html
div {
    dataSignals("count" to 0)
    span { dataText(signal("count")) }
    button {
        dataOnClick(post("/increment"))
        +"Raise"
    }
}
```

`dataText(signal("count"))` writes `data-text="$count"`, and `dataOnClick(post("/increment"))`
writes `data-on:click="@post('/increment')"`. A misspelled function name does not compile, so a
mistake shows up in the editor and not in the browser.

Options such as a debounce are a block after the call:

```kotlin sample=html
input {
    dataOnInput("@get('/search')") { debounce = 300.milliseconds }
}
```

That writes `data-on:input__debounce.300ms`.

<details>
<summary>Every helper</summary>

Each helper is an extension on a kotlinx.html tag and writes one attribute once. A signal name
goes in as a plain string, an expression is built with the helpers above, and the options of an
action, `post("/save") { ... }`, are written only when set.

| Helper | Writes | Example |
|---|---|---|
| `dataSignals` | `data-signals:name` | `dataSignals("count", "0")` |
| `dataComputed` | `data-computed:name` | `dataComputed("double", "${signal("count")} * 2")` |
| `dataOnClick`, `dataOn` | `data-on:click` | `dataOnClick(post("/save"))` |
| `dataOnIntersect` | `data-on-intersect` | `dataOnIntersect(get("/more")) { once = true }` |
| `dataInit` | `data-init` | `dataInit(get("/feed"))` |
| `dataEffect` | `data-effect` | `dataEffect("console.log('Gorvek')")` |
| `dataBind` | `data-bind` | `dataBind("search")` |
| `dataRef` | `data-ref` | `dataRef("gate")` |
| `dataIndicator` | `data-indicator` | `dataIndicator("busy")` |
| `dataText` | `data-text` | `dataText(signal("count"))` |
| `dataShow` | `data-show` | `dataShow(not("open"))` |
| `dataClass` | `data-class:name` | `dataClass("active", signal("open"))` |
| `dataStyle` | `data-style:property` | `dataStyle("color", "'red'")` |
| `dataAttr` | `data-attr:name` | `dataAttr("title", signal("tip"))` |
| `dataIgnore`, `dataIgnoreMorph` | `data-ignore`, `data-ignore-morph` | `dataIgnoreMorph()` |
| `dataPreserveAttr` | `data-preserve-attr` | `dataPreserveAttr("open")` |
| `dataNonce` | `data-nonce` | `dataNonce("abc123")` |

Also in the same shape: `dataOnSubmit`, `dataOnChange`, `dataOnInput`, `dataOnKeydown`,
`dataOnInterval`, `dataOnSignalPatch`, `dataJsonSignals`, and the Pro helpers of
`streamlord-html-pro` (`dataAnimate`, `dataPersist`, `dataQueryString`, `dataScrollIntoView`,
`dataViewTransition` and others; see [Datastar Pro](/install/#later-if-you-need-it)). `dataSignals("{count: 0}")`
takes an object expression.

<!-- Compiled with the site, not shown.

```kotlin sample=html
div { dataSignals("count", "0") }
div { dataComputed("double", "${signal("count")} * 2") }
div { dataOnClick(post("/save")) }
div { dataOnIntersect(get("/more")) { once = true } }
div { dataInit(get("/feed")) }
div { dataEffect("console.log('Gorvek')") }
div { dataBind("search") }
div { dataRef("gate") }
div { dataIndicator("busy") }
div { dataText(signal("count")) }
div { dataShow(not("open")) }
div { dataClass("active", signal("open")) }
div { dataStyle("color", "'red'") }
div { dataAttr("title", signal("tip")) }
div { dataIgnore() }
div { dataIgnoreMorph() }
div { dataPreserveAttr("open") }
div { dataNonce("abc123") }
```
-->

</details>

## A string

Write HTML with Datastar in it as `$$"""..."""`. In such a string a single `$` stays a dollar
sign, so `$count` reaches the browser as the signal:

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

`$$count` is a Kotlin value, here the number the counter starts at. A plain `"..."` string would
have filled in `$count` itself, which is [the $ trap](/values/#the-dollar-trap). `@Language("HTML")` makes
IntelliJ highlight and complete the string as HTML.

A value that comes from a user, such as a name, must not go into HTML as it is. Write the string
inside `interpolate { }` and put `+` in front of the value:

```kotlin sample=declarations
fun greeting(name: String): Html = interpolate { "<p>Gorvek greets ${+name}</p>" }
```

[Values from outside](/values/#markup-you-built-yourself) explains what `interpolate` does with it.

## A template

Render the template to a string, and pass the string on:

```kotlin sample=ktor-routing
get("/cases") {
    call.respondDatastar {
        patchElements(
            pebble.render("cards/case.peb", mapOf("case" to 1)),
            selector = "#cases",
            mode = ElementPatchMode.APPEND,
        )
    }
}
```

There is nothing to set up. Kotlin never reads the template, so `$count` in it is always the
signal.

One rule matters: never render a value inside a Datastar expression, such as
`data-text="'{{ name }}'"`. The browser turns the escaped value back into text, and Datastar runs
it as code. Put the value in an attribute of its own and read it from there:

```html
<span data-value="{{ name }}" data-text="el.dataset.value"></span>
```

This is safe only while the engine escapes the value inside a quoted attribute. An output that
does not escape breaks it, such as Pebble's `|raw`, or Thymeleaf's `th:utext` and `[(...)]`. And
the value stays text only where the expression uses it as text. Never use it as a URL:
`@get(el.dataset.value)` sends the page's signals to wherever the value points; only a signal
with a part of its name that starts with `_` stays behind. Never write it with `data-attr` into `href`, `src`, an `on*`
attribute, `srcdoc` or `style` either.

## Your own JavaScript and custom elements

Datastar only touches the attributes it knows. A custom element or a script of yours can live on
the same page. Two rules keep them apart:

- **Talk through attributes and events.** Pass values in with `data-attr`, and send them back as
  an event that a `data-on` attribute reads:

  ```html
  <color-picker data-attr:value="$color"
                data-on:color-input="$color = evt.detail.value"></color-picker>
  ```

- **Protect what the widget builds.** When the server updates an element, Datastar makes it match
  the new HTML, which removes anything a widget added inside it. Add `data-ignore-morph` to the element every time you render it. Datastar then leaves the
  whole element alone, its attributes and what is inside it. To change the widget, change the
  signals it reads through `data-attr`.
