---
title: "Syntax at a glance"
description: "Every piece of Streamlord syntax you write in markup: the form, when to use it, one example, what goes wrong, and where the guide goes on."
---

<!--
  Compiled with the site, not shown: one element per helper in the table under "Datastar attributes
  in the DSL", so a renamed helper or a changed attribute breaks the build.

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

One entry per piece of syntax, in one shape: the form, when to use it, one example, what goes
wrong, and where the guide goes on. Every example is compiled with the site. Where a form works in
all three [markup styles](/choosing-a-style/), the tabs show the DSL, a string and a template.

## Write HTML

### Multi-dollar string

**Form:** `$$"""..."""`, on Kotlin 2.2 and newer.

**Use it when** the markup is a string and holds Datastar signals. A single `$` stays a dollar, and `$$` opens a Kotlin template.

```kotlin sample=declarations
fun heads(count: Int): String =
    $$"""<span data-signals:heads="$$count" data-text="$heads"></span>"""
```

**If you get it wrong:** in a plain `"""` string `$heads` either fails to compile or ships the value
of a variable that happens to be in scope. On older Kotlin write `${'$'}heads`.
**More:** [Strings](/strings/), [the `$` trap](/dollar-trap/).

### `@Language("HTML")`

**Form:** `@org.intellij.lang.annotations.Language("HTML")` on a function or a parameter that holds markup.

**Use it when** you write a function that returns markup as a string, so IntelliJ highlights it
and completes its tags and `data-*` attributes.

```kotlin sample=declarations
@org.intellij.lang.annotations.Language("HTML")
fun gate(keeper: String): String = $$"""<p id="gate">$$keeper bars the gate</p>"""
```

**If you get it wrong:** nothing fails when it is missing, and the string is plain text to
IntelliJ. VS Code reads a string that opens with a tag without it.
**More:** [Strings](/strings/).

### `interpolate { }`

**Form:** `interpolate { "...${+value}..." }`, which returns `Html`.

**Use it when** a value from a request, a form or a database goes into markup. Each marked value is
escaped, or refused where escaping cannot help.

```kotlin sample=ktor-routing
get("/gate") {
    val keeper = call.request.queryParameters["keeper"] ?: "Merigall"
    call.respondDatastar {
        patchElements(interpolate { """<p id="gate">${+keeper} bars the gate</p>""" })
    }
}
```

**If you get it wrong:** a value you forget to mark compiles and is written as it is, neither escaped
nor refused. The editors warn, and one test over your sources catches it everywhere.
**More:** [Strings, values from outside](/strings/#values-from-outside).

### `interpolate("..%s..", value)`

**Form:** `interpolate(format, vararg values)`, the same rule with the values as arguments.

**Use it when** you call from Java, or the markup is one constant and the values are few.

```kotlin sample=declarations
fun rowByFormat(title: String, url: String): Html =
    interpolate("""<li><a href="%s">%s</a></li>""", url, title)
```

**If you get it wrong:** a miscounted `%s` throws `IllegalArgumentException`. `%%` writes one `%`, and
every other `%` is literal. A Kotlin template in the format, `"<p>$name</p>"`, is filled in by Kotlin
first and escapes nothing. **More:** [Strings](/strings/#values-from-outside).

### `Html` and `.text`

**Form:** `val html: Html = interpolate { ... }`, and `html.text` for the string.

**Use it when** a function returns markup that `interpolate` built, or a test compares it. Hand the `Html`
to `patchElements` as it is.

```kotlin sample=test
@Test
fun `the keeper bars the gate`() {
    val html = interpolate { """<p>${+"Merigall"} bars the gate</p>""" }
    assertEquals("<p>Merigall bars the gate</p>", html.text)
}
```

**If you get it wrong:** an `Html` never equals a `String`, so `assertEquals("<p>x</p>", html)`
compiles and fails with two identical printouts. On Spring, `ResponseEntity.ok(html)` has no
converter; use `datastarElements(html)` or `html.text`. **More:** [Strings, markup built from markup](/strings/#markup-built-from-markup).

### `joinToHtml()`

**Form:** `rows.joinToHtml()`, on a list of `Html`.

**Use it when** a list of rows is one value of a bigger piece of markup.

```kotlin sample=statements
val hits = repository.search("gate")
val rows = hits.map { interpolate { """<li><a href="${+it.url}">${+it.title}</a></li>""" } }

interpolate { """<ul class="lt-list">${+rows.joinToHtml()}</ul>""" }
```

**If you get it wrong:** `joinToString` gives a `String`, which `interpolate` escapes, so the rows
show as their own tags. **More:** [Strings](/strings/#markup-built-from-markup).

### Templates: render, then pass the string

**Form:** `engine.render(...)` gives a `String`, and Streamlord takes the string.

**Use it when** the markup lives in files your engine owns, Pebble, Thymeleaf, JTE and the like.
There is nothing to install and no `$` trap.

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

**If you get it wrong:** a value rendered into a Datastar expression, `data-text="'{$name}'"`, is
code injection even when the engine escapes it. Put the value in its own attribute and read it with
`el.dataset`. **More:** [Templates](/templates/#do-not-render-a-value-into-an-expression).

### The kotlinx.html DSL

**Form:** `patchElements { ... }` inside a stream, `elements { ... }` for a `String`, and
`elementsResponse { ... }` for a plain reply.

**Use it when** the markup is small, generated, or close to the data.

```kotlin sample=stream
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +"Gorvek takes the east tower" }
}
```

**If you get it wrong:** an element holds one attribute of a name, so a second `dataText` on the
same element throws as the page renders. **More:** [The kotlinx.html DSL](/html-dsl/).

## Values

### `+value`

**Form:** `${+value}` inside `interpolate { }`, wherever the value stands in the markup.

**Use it when** the value is not yours. It may stand in a loop or be written twice.

```kotlin sample=declarations
fun roll(names: List<String>): Html =
    interpolate { "<ul>" + names.joinToString("") { "<li>${+it}</li>" } + "</ul>" }
```

**If you get it wrong:** a mark written outside the block is no mark and no value stands there. A
number is never marked, since `+` on a number is Kotlin's own; write `$count` as it is.
**More:** [Strings](/strings/#values-from-outside), [when `Trusted` is needed](/trusted/).

### `Trusted(...)`

**Form:** `${+Trusted(markup)}`, a value written as it stands, wherever it lands.

**Use it when** the value is a fragment you rendered yourself, or a URL or style you chose.

```kotlin sample=statements
val hits = repository.search("gate")

interpolate { """<ul class="lt-list">${+Trusted(renderResults(hits))}</ul>""" }
```

**If you get it wrong:** it waives the escaping and every refusal for that value, so text from a
request inside it is an injection. Search your source for the word in review.
**More:** [When Trusted is needed](/trusted/).

### Signals in an expression

**Form:** `signal("count")`, never `"$count"`.

**Use it when** an expression reads a signal. The DSL helper writes `$count` without a dollar in
your source; a string or a template carries the dollar itself.

```kotlin tab="DSL" group=dollar label="Markup style" sample=html
span { dataText(signal("count")) }
```

```kotlin tab="String" group=dollar sample=declarations
fun counter(): String = $$"""<span data-text="$count"></span>"""
```

```html tab="Template" group=dollar
<span data-text="$count"></span>
```

**If you get it wrong:** `dataText("$count")` in plain Kotlin sends the variable's value, `3`, or
nothing at all, and the page does nothing. The editors and the analysis flag it. In a template the
engine owns the file, so the trap does not apply. **More:** [The `$` trap](/dollar-trap/).

### Signal helpers

**Form:** `signal(name)`, `set(name, value)`, `toggle(name)`, plus `setExpr`, `increment`,
`decrement`, `not` and `statements(...)`. DSL only.

**Use it when** an expression changes or reads a signal and you want no dollar in your source.
`set("count", 0)` writes `$count = 0`, and a string value is a JavaScript literal.

```kotlin sample=html
button {
    dataOnClick(statements(toggle("open"), set("count", 0)))
    +"Reset"
}
```

**If you get it wrong:** a name with a hyphen, `signal("first-name")`, throws
`InvalidSignalNameException`. For a key a name cannot reach, write `signal("['first-name']")`.
**More:** [Signals](/signals/#declaring-them-from-the-class).

### Modifiers

**Form:** a block after the helper, `dataOnInput(...) { debounce = 300.milliseconds }`.

**Use it when** Datastar would take a suffix, `__debounce.300ms`, `__once`, `__prevent`.

```kotlin sample=html
input {
    dataOnInput(get("/search")) { debounce = 300.milliseconds }
}
```

**If you get it wrong:** a misspelled modifier does not compile, where a misspelled suffix is
ignored by the browser. A duration is written in whole milliseconds, and one under a millisecond is
refused. **More:** [The kotlinx.html DSL](/html-dsl/#modifiers-are-a-block-not-a-string).

### The aliased prefix

**Form:** `DatastarAttributes.prefix = "data-star-"`, once at startup.

**Use it when** you load the aliased Datastar bundle, which reads `data-star-*`. Every DSL helper
then writes that prefix.

```kotlin sample=statements
DatastarAttributes.prefix = "data-star-"
```

**If you get it wrong:** the DSL writes `data-text`, which the aliased bundle ignores. A string or a
template keeps the prefix you typed. `interpolate` knows `data-` and `data-star-`; any other alias
goes in as `interpolate(prefixes, ...)`. **More:** [The kotlinx.html DSL](/html-dsl/#the-aliased-bundle).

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
`dataViewTransition` and others; see [Datastar Pro](/datastar-pro/)). A bare `dataSignals("{count: 0}")`
takes an object expression. **More:** [The kotlinx.html DSL](/html-dsl/).
