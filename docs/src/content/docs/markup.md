---
title: "Write markup"
description: "Three ways to write the HTML you send: the kotlinx.html DSL, a string, or a template. Pick the one your team reads best."
---

Every Streamlord call that takes HTML takes a string, and `patchElements` also takes a DSL block.
The same line in each:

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
alike.

## Which one to pick

- **The DSL** suits small pieces built from data, such as a row per item. You get
  types, completion, compile errors.
- **A string** suits HTML you want to read as HTML, such as a whole page section.
- **A template** suits HTML that someone who does not write Kotlin edits, or a project that
  already has templates.

Most projects mix them: templates for whole pages, the DSL for the pieces a stream sends.

## The kotlinx.html DSL

Add `streamlord-html`, as [Install](/install/) shows, for a Kotlin function per Datastar
attribute:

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
writes `data-on:click="@post('/increment')"`. A misspelled helper does not compile.

Options such as a debounce are a block after the call:

```kotlin sample=html
input {
    dataOnInput("@get('/search')") { debounce = 300.milliseconds }
}
```

That writes `data-on:input__debounce.300ms`.

<details>
<summary>Every helper</summary>

Each helper extends a kotlinx.html tag and writes one attribute once. A signal name is a plain
string, an expression comes from the helpers above, and an action's options, `post("/save") { ... }`,
are written only when set.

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

Write HTML with Datastar in it as `$$"""..."""`. In such a string a single `$` stays a
dollar, so `$count` reaches the browser as the signal:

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

`$$count` is the Kotlin value the counter starts at. A plain `"..."` string fills in
`$count` itself, which is [the $ trap](/values/#the-dollar-trap). `@Language("HTML")` makes
IntelliJ highlight and complete the string as HTML.

A user's value must not go into HTML as it is. Write the string in
`interpolate { }` with `+` before the value:

```kotlin sample=declarations
fun greeting(name: String): Html = interpolate { "<p>Gorvek greets ${+name}</p>" }
```

[Values from outside](/values/#markup-you-built-yourself) explains what `interpolate` does with it.

## A template

Render the template to a string and pass that on:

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

Kotlin never reads the template, so `$count` in it is always the
signal.

Never render a value inside a Datastar expression, such as
`data-text="'{{ name }}'"`. The browser turns the escaped value back into text, and Datastar runs
it as code. Put the value in an attribute of its own and read it from there:

```html
<span data-value="{{ name }}" data-text="el.dataset.value"></span>
```

This is safe only while the engine escapes the value inside a quoted attribute. Unescaped output
breaks it, such as Pebble's `|raw`, or Thymeleaf's `th:utext` and `[(...)]`. And
the value stays text only where the expression uses it as text. Never use it as a URL:
`@get(el.dataset.value)` sends the page's signals to wherever the value points; only signals
with a name part that starts with `_` stay behind. Never write it with `data-attr` into
`href`, `src`, an `on*` attribute, `srcdoc` or `style` either.

## Your own JavaScript and custom elements

Datastar touches only its own attributes, so your custom elements and scripts can share the
page:

- **Talk through attributes and events.** Pass values in with `data-attr`, and send them back as
  an event a `data-on` attribute reads:

  ```html
  <color-picker data-attr:value="$color"
                data-on:color-input="$color = evt.detail.value"></color-picker>
  ```

  List `value` in the element's `observedAttributes` to get it in `attributeChangedCallback`, and
  dispatch the event on the element or with `bubbles: true`.

- **Protect what the widget builds.** A patch removes what a widget added inside its element; render
  `data-ignore-morph` on it every time to keep it whole, attributes and content; change the widget through the signals it reads with `data-attr`.
  A morph keeps an element's listeners and `ElementPatchMode.REPLACE` drops them, so listen on an
  element no patch replaces, or on `window`.

- **Keep what the browser set.** For one attribute, such as `open`, render `data-preserve-attr`
  every time; on `class` it freezes the whole list.

- **Take ids from your data.** Patches match by id: ids from a running count make typed text jump rows, and a
  changed top-level id only logs `PatchElementsNoTargetsFound`. Ids below the top level need to be
  unique only within the patch.
