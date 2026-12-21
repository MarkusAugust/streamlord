---
title: "Syntax at a glance"
description: "Every piece of Streamlord syntax you write in markup: the form, when to use it, one example, what goes wrong, and where the guide goes on."
---

Where a form works in both [markup styles](/markup/#which-one-to-pick), tabs show each.

## Write HTML

### The kotlinx.html DSL

**Form:** `patchElements { ... }` in a stream, `elements { ... }` for a `String`, and
`elementsResponse { ... }` for a plain reply.

**Use it when** the markup is small, generated, or close to the data.

```kotlin sample=stream
patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
    li { +"Gorvek takes the east tower" }
}
```

**If you get it wrong:** an element holds one attribute of a name, so a second `dataText` with
another value on the same element throws as the page renders. **More:** [Write
markup](/markup/#the-kotlinxhtml-dsl).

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

**If you get it wrong:** a value rendered inside a Datastar attribute, `data-text="'{$name}'"`, runs
as JavaScript even when the engine escapes it. Put it in an attribute of its own and read it with
`el.dataset`. **More:** [Write markup](/markup/#a-template).

## Signals in expressions

### Signals in an expression

**Form:** `signal("heads")` in the DSL, `$heads` in a template.

**Use it when** an expression reads a signal. The DSL helper writes the dollar for you.

```kotlin tab="kotlinx.html DSL" group=dollar label="Markup style" sample=html
span { dataText(signal("heads")) }
```

```html tab="Template" group=dollar
<span data-text="$heads"></span>
```

**If you get it wrong:** `dataText("$heads")` in plain Kotlin sends the variable's value, such
as `3`, which is no signal; an empty one throws `InterpolatedExpressionException` as the page
renders. Templates have no trap. **More:** [The `$` trap](/values/#the-dollar-trap).

### Signal helpers

**Form:** `signal(name)`, `set(name, value)`, `toggle(name)`, plus `setExpr`, `increment`,
`decrement`, `not` and `statements(...)`. They are plain `String` functions and need
`streamlord-kotlinx-html`.

**Use it when** an expression changes or reads a signal and you want no dollar in your source.
`set("keeper", "Gorvek")` writes `$keeper = 'Gorvek'`.

```kotlin sample=html
button {
    dataOnClick(statements(toggle("gate"), set("keeper", "Gorvek")))
    +"Open for Gorvek"
}
```

**If you get it wrong:** a name with a hyphen, `signal("first-name")`, throws
`InvalidKeyException`; write `signal("['first-name']")`. **More:** [Read and write
signals](/signals/#names).

### Signals from properties

**Form:** `dataBind(SearchSignals::query)`, `signal(SearchSignals::page)`, and a nested signal by
a path, `signal(QuestSignals::address then Address::city)`. The helpers above and `dataBind`,
`dataSignals`, `dataComputed` and `dataIndicator` take one.

**Use it when** the server reads the signal into a class: the page and the handler then share one
name, and the compiler checks it.

```kotlin sample=html
input { dataBind(SearchSignals::query) }
button {
    dataOnClick(statements(set(QuestSignals::title, "Ride out"), toggle(QuestSignals::open)))
    +"Ride out"
}
```

**If you get it wrong:** a misspelled property, or a value of another type,
`set(QuestSignals::reward, "ten")`, does not compile. A property the class renames with
`@SerialName` or `@JsonProperty` is an error in the editors and the check, since the DSL writes
the Kotlin name. **More:** [Signals from properties](/signals/#signals-from-properties).

### Modifiers

**Form:** `dataOnInput(...) { debounce = 300.milliseconds }` in the DSL, a suffix such as
`__debounce.300ms` in a template.

**Use it when** Datastar should wait, run once, or prevent the default.

```kotlin tab="kotlinx.html DSL" group=modifiers label="Markup style" sample=html
input {
    placeholder = "Find Gorvek"
    dataOnInput(get("/search")) { debounce = 300.milliseconds }
}
```

```html tab="Template" group=modifiers
<input placeholder="Find Gorvek" data-on:input__debounce.300ms="@get('/search')">
```

**If you get it wrong:** a misspelled modifier does not compile in the DSL, while the browser
silently ignores a misspelled suffix in a template. **More:**
[Write markup](/markup/#the-kotlinxhtml-dsl).

### The aliased prefix

**Form:** `DatastarAttributes.prefix = "data-star-"`, once at startup.

**Use it when** you load the aliased Datastar bundle, which reads `data-star-*` instead of `data-*`.

```kotlin tab="kotlinx.html DSL" group=prefix label="Markup style" sample=statements
DatastarAttributes.prefix = "data-star-"
val line = elements { span { dataText(signal("gorvek")) } }   // data-star-text="$gorvek"
```

```html tab="Template" group=prefix
<span data-star-text="$gorvek"></span>
```

**If you get it wrong:** the DSL then writes `data-star-` for you, but a template keeps the prefix
you typed, so type it there.

## Datastar attributes in the DSL

Every helper, what it writes and an example: [Write markup](/markup/#the-kotlinxhtml-dsl). An
attribute with no helper is `DatastarAttributes.write(this, "my-plugin",
DatastarAttributes.expression("..."))`. As the page renders, `expression` refuses what a helper
refuses, such as a `${}` left empty. The editors and the check in the build read the helpers'
calls, not this one, so they say nothing about the expression it holds.
