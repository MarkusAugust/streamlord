---
title: "Syntax at a glance"
description: "Every piece of Streamlord syntax you write in markup: the form, when to use it, one example, what goes wrong, and where the guide goes on."
---

Where a form works in all three [markup styles](/choosing-a-style/), the tabs show the DSL, a
string and a template.

## Write HTML

### Put a user's value into HTML

**Form:** `+name` in the DSL, which is kotlinx.html's own "add text" and escapes what it adds;
`${+name}` inside `interpolate { }`, where the `+` marks where a value goes and `interpolate`
escapes a `String`; your engine's tag in a template.

**Use it when** a value comes from outside your code, such as a name a user typed.

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=html
val name = "Gorvek"
p { +name }
```

```kotlin tab="String" group=markup sample=declarations
fun keeperLine(name: String): Html = interpolate { "<p>${+name}</p>" }
```

```html tab="Template" group=markup
<p>{{ name }}</p>
```

**If you get it wrong:** in the DSL, `p { name }` without the `+` drops the text, and nothing
appears. In a string, a value written without the `+` goes in unescaped, and a template engine
with escaping switched off does the same. **More:** [Strings](/strings/#values-from-outside).

### `interpolate { }`

**Form:** `interpolate { "...${+value}..." }`, which returns `Html`.

**Use it when** you write markup as a string and some of its values come from outside.

```kotlin sample=ktor-routing
get("/gate") {
    val keeper = call.request.queryParameters["keeper"] ?: "Merigall"
    call.respondDatastar {
        patchElements(interpolate { """<p id="gate">${+keeper} bars the gate</p>""" })
    }
}
```

**If you get it wrong:** a `+` only marks a value inside the block's own string.
**More:** [Why interpolate refuses a value](/why-values-are-refused/#how-a-value-is-marked).

### `+value`

**Form:** `${+name}` inside `interpolate { }`.

**Use it when** a value comes from outside your code, such as a name a user typed. The `+` only
marks where a value goes; `interpolate` then looks at what kind of value it is. A `String` is
escaped, or refused where escaping cannot make it safe. An `Html` you built is written as markup,
and a `Trusted` as it is: that is why `Trusted` is written `${+Trusted(text)}`. (In the
kotlinx.html DSL, `li { +"text" }` is kotlinx.html's own "add text", a different `+`.)

```kotlin sample=declarations
fun welcome(name: String = "Gorvek"): Html =
    interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }
```

Type a name with a tag in it and run it:

```kotlin run=escape
patchElements(interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }, selector = "#greeting")
```

**If you get it wrong:** `${name}` without the `+` goes in unescaped. The editors warn, and a test
with `checkProject(strict = true)` fails the build. **More:**
[the strict check](/analysis/#fail-on-a-value-written-without-its-mark).

### `Trusted(...)`

**Form:** `${+Trusted(text)}`.

**Use it when** `interpolate` stops a value you wrote yourself, such as a style or an `onclick`:
`Trusted` writes it unchanged, with no escaping. Alone in a link it is not checked; beside other
values, the whole link is.

```kotlin sample=statements
val banner = Trusted("color: crimson")

interpolate { """<p style="${+banner}">Merigall holds the wall</p>""" }
```

The colour is yours to pick from a list, since a style is a place for your own values:

```kotlin run=trusted
val banner = Trusted("color: $color")

patchElements(interpolate { """<p style="${+banner}">Merigall holds the wall</p>""" }, selector = "#banner")
```

**If you get it wrong:** a user's text inside `Trusted` reaches the page unchanged and can run
script. **More:** [When Trusted is needed](/trusted/).

### `Html` and `.text`

**Form:** `val html: Html = interpolate { ... }`, and `html.text` for the string.

**Use it when** a function returns markup `interpolate` built, or a test compares it. Hand the
`Html` to `patchElements` as it is.

```kotlin sample=test
@Test
fun `the keeper bars the gate`() {
    val html = interpolate { """<p>${+"Merigall"} bars the gate</p>""" }
    assertEquals("<p>Merigall bars the gate</p>", html.text)
}
```

**If you get it wrong:** an `Html` never equals a `String`, so `assertEquals("<p>x</p>", html)`
compiles and fails with two identical printouts. On Spring, no converter writes an `Html` as
markup, so use `datastarElements(html)` or `html.text`. **More:**
[Why interpolate refuses a value](/why-values-are-refused/#markup-built-from-markup).

### `joinToHtml()`

**Form:** `rows.joinToHtml()`, on a list of `Html`.

**Use it when** a list of rows is one value inside a bigger piece of markup.

```kotlin sample=statements
val hits = repository.search("gate")
val rows = hits.map { interpolate { """<li><a href="${+it.url}">${+it.title}</a></li>""" } }

interpolate { """<ul class="lt-list">${+rows.joinToHtml()}</ul>""" }
```

**If you get it wrong:** `joinToString` gives a `String`, which `interpolate` escapes, so the rows
show as their own tags. **More:** [Strings](/strings/#markup-built-from-markup).

### `interpolate("..%s..", value)`

**Form:** `interpolate(format, vararg values)`, the same rule with the values as arguments.

**Use it when** you call from Java, or the markup is one constant with a few values.

```kotlin sample=declarations
fun rowByFormat(url: String): Html =
    interpolate("""<li><a href="%s">%s</a></li>""", url, "Gorvek")
```

**If you get it wrong:** a miscounted `%s` throws `IllegalArgumentException`, and a Kotlin `$name`
inside the format is filled in by Kotlin before `interpolate` can escape it. `%%` writes one `%`.
**More:** [Why interpolate refuses a value](/why-values-are-refused/#the-same-rule-with-arguments).

### Templates: render, then pass the string

**Form:** `engine.render(...)` gives a `String`, and Streamlord takes the string.

**Use it when** the markup lives in files your engine owns, such as Pebble, Thymeleaf or JTE.
Nothing to install, and no `$` trap.

```kotlin sample=ktor-routing
get("/cases") {
    call.respondDatastar {
        patchElements(
            pebble.render("cards/hero.peb", mapOf("hero" to "Gorvek")),
            selector = "#cases",
            mode = ElementPatchMode.APPEND,
        )
    }
}
```

**If you get it wrong:** a value rendered inside a Datastar attribute, `data-text="'{$name}'"`, runs as
JavaScript even when the engine escapes it. Put it in an attribute of its own and read it with
`el.dataset`. **More:** [Render markup from templates](/templates/#do-not-render-a-value-into-an-expression).

### The kotlinx.html DSL

**Form:** `patchElements { ... }` in a stream, `elements { ... }` for a `String`, and
`elementsResponse { ... }` for a plain reply.

**Use it when** the markup is small, generated, or close to the data.

```kotlin sample=stream
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +"Gorvek takes the east tower" }
}
```

**If you get it wrong:** an element holds one attribute of a name, so a second `dataText` on the
same element throws as the page renders. **More:** [Write markup with the DSL](/html-dsl/).

### Multi-dollar string

**Form:** `$$"""..."""`, on Kotlin 2.2 and newer.

**Use it when** the markup is a string with Datastar signals in it. A single `$` stays a dollar,
and `$$` opens a Kotlin template.

```kotlin sample=declarations
fun gorvekHeads(heads: Int): String =
    $$"""<span data-signals:heads="$$heads" data-text="$heads"></span>"""
```

**If you get it wrong:** in a plain `"""` string `$heads` either fails to compile or sends the value of
a variable that happens to be in scope. On older Kotlin write `${'$'}heads`.
**More:** [the `$` trap](/dollar-trap/#three-ways-to-write-it-right).

### `@Language("HTML")`

**Form:** `@org.intellij.lang.annotations.Language("HTML")` on a function or a parameter.

**Use it when** a function returns markup and the editor should treat it as HTML: highlighting,
tag completion, `data-*` completion.

```kotlin sample=declarations
@org.intellij.lang.annotations.Language("HTML")
fun gate(keeper: String): String = $$"""<p id="gate">$$keeper bars the gate</p>"""
```

**If you get it wrong:** nothing breaks without it. The annotation comes from
`org.intellij.lang.annotations`, which your build already has through the Kotlin standard library;
Streamlord declares it `compileOnly`, so nothing new reaches you. Streamlord's own parameters carry
it (`patchElements`, `PatchElements`, `respondElements`, `datastarElements`, `ElementsResponse`,
with `JSON` for signals and `JavaScript` for scripts), so a literal passed straight in needs
nothing. IntelliJ gives `data-*` completion once the official Datastar plugin is there. The VS Code
extension reads the annotation by its short or its qualified name, or a string that opens with a
tag, and gives the string the diagnostics, completion, hover and highlighting of a template file. A
string passed to an annotated parameter in the same file gets all of it but the highlighting. Both
editors judge the values written into such a string.

## Signals in expressions

### Signals in an expression

**Form:** `signal("heads")` in the DSL, `$heads` in a string or a template.

**Use it when** an expression reads a signal. The DSL helper writes the dollar for you, so none
appears in your source.

```kotlin tab="kotlinx.html DSL" group=dollar label="Markup style" sample=html
span { dataText(signal("heads")) }
```

```kotlin tab="String" group=dollar sample=declarations
fun headsLine(): String = $$"""<span data-text="$heads"></span>"""
```

```html tab="Template" group=dollar
<span data-text="$heads"></span>
```

**If you get it wrong:** `dataText("$heads")` in plain Kotlin sends the variable's value, such
as `3`, which is no signal; an empty one throws `InterpolatedExpressionException` as the page
renders. Templates have no trap. **More:** [The `$` trap](/dollar-trap/#the-guard-in-the-dsl).

### Signal helpers

**Form:** `signal(name)`, `set(name, value)`, `toggle(name)`, plus `setExpr`, `increment`,
`decrement`, `not` and `statements(...)`. They are plain `String` functions and need
`streamlord-html`.

**Use it when** an expression changes or reads a signal and you want no dollar in your source.
`set("keeper", "Gorvek")` writes `$keeper = 'Gorvek'`.

```kotlin sample=html
button {
    dataOnClick(statements(toggle("gate"), set("keeper", "Gorvek")))
    +"Open for Gorvek"
}
```

**If you get it wrong:** a name with a hyphen, `signal("first-name")`, throws
`InvalidSignalNameException`; write `signal("['first-name']")`. **More:** [Casing](/casing/#why-a-signal-name-has-no-hyphen).

### Modifiers

**Form:** `dataOnInput(...) { debounce = 300.milliseconds }` in the DSL, a suffix such as
`__debounce.300ms` in a string or a template.

**Use it when** Datastar should wait, run once, or prevent the default.

```kotlin tab="kotlinx.html DSL" group=modifiers label="Markup style" sample=html
input {
    placeholder = "Find Gorvek"
    dataOnInput(get("/search")) { debounce = 300.milliseconds }
}
```

```kotlin tab="String" group=modifiers sample=declarations
fun gorvekSearch(): String =
    """<input placeholder="Find Gorvek" data-on:input__debounce.300ms="@get('/search')">"""
```

```html tab="Template" group=modifiers
<input placeholder="Find Gorvek" data-on:input__debounce.300ms="@get('/search')">
```

**If you get it wrong:** a misspelled modifier does not compile in the DSL, while the browser
silently ignores a misspelled suffix in a string. **More:**
[Write markup with the DSL](/html-dsl/#modifiers-are-a-block-not-a-string).

### The aliased prefix

**Form:** `DatastarAttributes.prefix = "data-star-"`, once at startup.

**Use it when** you load the aliased Datastar bundle, which reads `data-star-*` instead of `data-*`.

```kotlin tab="kotlinx.html DSL" group=prefix label="Markup style" sample=statements
DatastarAttributes.prefix = "data-star-"
val line = elements { span { dataText(signal("gorvek")) } }   // data-star-text="$gorvek"
```

```kotlin tab="String" group=prefix sample=declarations
fun gorvekLine(): String = $$"""<span data-star-text="$gorvek"></span>"""
```

```html tab="Template" group=prefix
<span data-star-text="$gorvek"></span>
```

**If you get it wrong:** the DSL then writes `data-star-` for you, but a string or a template keeps
the prefix you typed, so type it there. `interpolate` knows `data-` and `data-star-`; any other
alias goes in as `interpolate(prefixes, ...)`. **More:**
[Write markup with the DSL](/html-dsl/#the-aliased-bundle).

## Datastar attributes in the DSL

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
`dataViewTransition` and others; see [Datastar Pro](/datastar-pro/)). `dataSignals("{count: 0}")`
takes an object expression. **More:** [Write markup with the DSL](/html-dsl/).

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
