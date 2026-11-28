---
title: "Syntax at a glance"
description: "Every piece of Streamlord syntax you write in markup: the form, when to use it, one example, what goes wrong, and where the guide goes on."
---

Where a form works in all three [markup styles](/choosing-a-style/), tabs show each.

## Write HTML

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

**More:** [Why interpolate refuses a value](/why-values-are-refused/#how-a-value-is-marked).

### `+value`

**What it is:** inside `interpolate { }`, `${+value}` marks where a value goes. The `+` does not
escape anything. `interpolate` reads the finished markup, finds each mark, and then decides by the
kind of value and where it landed:

| The value | What `interpolate` does with it |
|---|---|
| A `String`, or any other object, written as its text (`null` is empty, a list or an array in brackets) | Escapes it in element text, an ordinary attribute and a link. Throws `UnsafeInterpolationException` where escaping cannot make it safe: an unsafe link such as `javascript:`, `style`, a Datastar attribute, `onclick`, `<script>`, a tag or attribute name, an unquoted value. A `Number` is let into `style`, and a `Number` or `Boolean` into a Datastar attribute. |
| An `Html`, from `interpolate` or `joinToHtml()` | Writes it as markup in element text, when it closes every tag it opens and ends none it did not open. Anywhere else it is judged like a `String`. |
| A `Trusted` | Writes its text as markup, unescaped and not refused. The values beside it are judged with its text in place, and a link holding other values is checked whole. |

`Int`, `Long`, `Double` and Kotlin's other number types are never marked: `+` on them is Kotlin's
own, so Kotlin writes the digits. A `Boolean`, an `Int?` or a value typed `Number` is marked.

The same user's value in each markup style:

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

**What it is not:**

- Not escaping. The `+` is only the mark.
- Not the DSL's `+`. In kotlinx.html, `p { +name }` is kotlinx.html's "add text", which escapes.
  A different function.
- Not optional. `${value}` without the `+` is Kotlin's own template: Kotlin writes the value into
  the string before `interpolate` sees it, unescaped and unchecked. The editors warn, and
  [the strict check](/analysis/#fail-on-a-value-written-without-its-mark) fails the build.
- Not a mark outside its own block: only in the string its `interpolate { }` returns.

```kotlin sample=declarations
fun welcome(name: String = "Gorvek"): Html =
    interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }
```

Type a name with a tag in it and run it:

```kotlin run=escape
patchElements(interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }, selector = "#greeting")
```


### `Trusted(...)`

**What it is:** `Trusted(text)` wraps a string you vouch for as markup. `interpolate` writes its
text as it is: not escaped, and not refused where a `String` would be. Write it
`${+Trusted(text)}` in the block, or pass it as a value: `interpolate("<p>%s</p>", Trusted(text))`.
In the block, `${Trusted(text)}` without the `+` writes the same.

**What it is not:**

- Not a sanitizer. It does not read or clean the HTML. A user's text inside it reaches the page
  as code.
- Not a pass for the values beside it. They are judged with its text in the markup:
  `<a ${+Trusted("onclick")}="${+name}">` throws, since `name` now lands in an event handler.
- Not checked alone in a link, but checked with the rest of the link when other values stand in
  it.
- Not anything outside `interpolate`. The kotlinx.html DSL does not use it.

**Use it when** `interpolate` refuses a value you wrote yourself, such as a style:

```kotlin sample=statements
val banner = Trusted("color: crimson")

interpolate { """<p style="${+banner}">Merigall holds the wall</p>""" }
```

Run it with a colour from the list:

```kotlin run=trusted
val banner = Trusted("color: $color")

patchElements(interpolate { """<p style="${+banner}">Merigall holds the wall</p>""" }, selector = "#banner")
```

**More:** [When Trusted is needed](/trusted/).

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
compiles and fails, and the message shows the same text twice, as a `String` and as an `Html`. On Spring, no converter writes an `Html` as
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

Every helper, what it writes and an example: [Write markup with the DSL](/html-dsl/#every-helper).
