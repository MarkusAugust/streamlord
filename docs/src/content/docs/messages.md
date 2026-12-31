---
title: "Editor messages"
description: "Every message the editors and checkProject give, what it means and how to fix it."
lengthException: "a catalog with one entry per code; each entry's length is held by MessagesPageJvmTest"
---

Each warning, error and hint from the editors and [the
analysis](/editors/#check-the-same-in-ci) carries a code in brackets, such as
`[unsafe-interpolation]`; in an editor, click it for its entry here.

A Kotlin value written into a Datastar expression or a script is judged by its type. See [Values
from outside](/values/#where-escaping-is-not-enough).

Met most often: [`kotlin-interpolation`](#kotlin-interpolation) and
[`unsafe-interpolation`](#unsafe-interpolation).


## Values from Kotlin in expressions

### `kotlin-interpolation`

Kotlin fills in `$count` itself, so the browser never gets a signal named `count`.

If you mean the server's value, a number or a boolean can stand in an expression as it is. Write text
with `js(name)`.

Severity: Error. Also in an attribute or a DSL call that takes a signal's name, such as `data-bind`
or `dataBind("$query")`, where the name is written without the dollar. There `"$query"` alone is the
trap whatever `query` holds, a number or a boolean too. Two forms stay silent, since they name a
signal on purpose: a `const val` of text, `dataBind("$FIELD")` with `const val FIELD = "query"`, and a
value that is only part of the name, `dataBind("row$i")` or `dataBind("form.$field")`.

In an expression, these are yours, and silent: a constant in capitals, `dataShow("$LIMIT > 0")`; a
`val` that holds an expression, `"$query !== ''"` with `val query = signal("query")`; and a value
beside a signal written as one, `\$slide === $index`. Where Kotlin has a number or a boolean of that
name, as in `$count * 2`, either may be meant, so it is a hint. It is an error where the
page declares a signal `count`, where the value is changed, `$count++`, and in `dataText("$count")`,
which without a signal would show a number that never changes.

Quick fix: write the helper that says it, `signal("count")`, or `increment("count")` for
`$count++`. The message names the one that fits. Where none does, as for `$count + 1`, make the
literal `$$"..."` or escape the dollar: `\$count`, or `${'$'}count` in a raw string. Where a name is
taken, write it without the dollar.

```kotlin sample=none
// wrong
dataText("$count")
// right
dataText(signal("count"))
```

More: [The dollar trap](/values/#the-dollar-trap).

### `unsafe-interpolation`

The value goes into code the browser runs: a Datastar expression, as in
`dataOnClick("@get('/heroes/$name')")`, or a script you send with `executeScript`. Escaping cannot
make text safe there: a `'` in it ends the string, and the rest runs. A number or a boolean is safe,
and so are your own words: a constant, a literal, the `name` of an enum value, or a `val` set to such
words and numbers.

In a script, what a call of your own gives, `escape(name)`, is let be: the call may make it safe. A
signal's text is not, wherever the script is sent, in `call.respondDatastar { }` too: `signals.string("q")`
and `call.readSignals().string("q")`, also held in a `val` or trimmed, hold what the browser sent.

What to write instead:

- In a DSL call: `get("/heroes/$name")` for a whole request, and `js(name)` inside a longer
  expression, joined to the text around it: `"'Hello ' + ${js(name)}"`, not `"'Hello $name'"`. Both
  write the text as a JavaScript string of its own. The quick fix writes it so.
- In an attribute written by hand: put the value in an attribute of its own and read it from there, as in
  `el.dataset.label`.
- In a script you send with `executeScript` and its like: `JsonWriter.writeString`, outside the script's own
  quotes, as in `executeScript("say('Hi ' + ${JsonWriter.writeString(name)})")`. With Datastar's own Kotlin
  library, put the value in a signal or a `data-*` attribute: it does not escape a `</script>` in the text.

Severity: Warning, which `checkProject` fails on too. Hint where the editor cannot tell the type of
a value written as a plain name or a chain of properties.

```kotlin sample=none
// wrong
button { dataOnClick("@get('/heroes/$name')") }
// right
button { dataOnClick(get("/heroes/$name")) }
```

More: [Values from outside](/values/#where-escaping-is-not-enough).

### `value-as-expression`

A DSL call that takes an expression was handed a value, not a literal: `dataText(userName)` writes
whatever `userName` holds into code the browser runs. If it holds text from outside, that text runs.

It stays silent where the expression is shown to be yours: a constant, a `val` set to your own
words, or one of Streamlord's helpers. Those are silent whatever they are given: `signal(name)`,
`toggle(name)` and `set(name, value)` refuse a name that is no signal's, and `post(url)` and
`js(text)` write their argument as a JavaScript string. So is text joined from such parts with `+`, in any order:
`signal("heads") + " > 0"`. IntelliJ and the check in the build know the types, so they are
also silent for a value the compiler shows is yours, such as a `val` of words in another file.

The same is judged wherever a value becomes part of an expression:

- `attributes["data-on:click"] = value`, and the same with `attributes.put(...)`, `attributes.set(...)`,
  `attributes.putAll(...)` and `attributes += "data-on:click" to value`;
- the options of an action that take an expression, `payloadExpr`, `selectorExpr` and `headerExprs`, also in a
  function of your own on `FetchOptions`. Each value of the map `headerExprs` is given is judged where you write
  it, in `mapOf`, `buildMap` or a `val` that holds the map. A map from somewhere else is warned of as a whole;
- `includeExpr`, `excludeExpr` and `filterExpr` of a `SignalFilter`;
- what a function, a property or a parameter marked with `@DatastarExpression` returns or is given.

In a template, a tag that writes a value into an attribute Datastar runs is the same mistake,
wherever it stands in the expression: `data-text="'{{ name }}'"` or
`data-on:click="@get('/cards/{{ id }}')"`. The engine escapes the value for HTML, the browser undoes
that before Datastar reads the attribute, and a `'` in the value ends the string. Thymeleaf's
`th:data-text="${name}"` and `th:attr` are warned of too. A tag that writes nothing, such as
`{% if %}`, `{{#each}}` or a comment, is silent, and so is any tag in an attribute Datastar takes as
a name or as text, such as `data-value="{{ name }}"`: that is the safe form.

JSON from the engine's own filter is the usual way to start a page's signals, so `data-signals` is
silent about it: `data-signals="{{ state|json_encode }}"` in Twig, `|dump` in Nunjucks, `|json`,
`{{ toJson .State }}` in Go, `<%= state.to_json %>` in Rails, `${page?c}` in FreeMarker. Jinja's
`|tojson` leaves its `"` as they are, so it needs the attribute in single quotes:
`data-signals='{{ signals|tojson }}'`. Any other value there, `{page: {{ page }}}`, goes in an attribute
of its own and is read with `JSON.parse(el.dataset.page)`, since `el.dataset.page` alone is always
text, and `"3" + 1` is `31`. The same goes for `data-show` and `data-class`: the text `"false"` counts as
true there. A filter, `data-json-signals`, cannot read the element, so write its pattern in the template.

No escaping filter counts as safe in another attribute. `|e('js')` escapes for JavaScript in Twig and
Pebble but only for HTML in Nunjucks. The `"` that a JSON encoder such as `|tojson` writes, or
that FreeMarker's `?js_string` leaves as `\"`, ends the attribute unless the engine also escapes
it for HTML. The file shows neither, so the tag is warned of.

Severity: Warning, which `checkProject` fails on too. A function of yours that gives an expression,
or passes one on, `fun HTMLTag.label(e: String) = dataText(e)`, is warned of until you mark it with
`@DatastarExpression`: `fun HTMLTag.label(@DatastarExpression e: String)`. What it returns or is given
is then judged there, as [Components of your own](/values/#components-of-your-own) shows. In a template,
where you know the value is safe, such as a number in `@delete('/rows/{{ row.id }}')`,
`<!--suppress KotlinInterpolationInspection -->` right before the tag says so, in every editor and
in the check.

Quick fix, where the same file declares what gives the value and it is read by its name alone, `load()`
and not `table.load()`: mark it with `@DatastarExpression`.
Another, where the attribute shows or sets the value as text (`dataText`, and `dataAttr`,
`dataStyle` and `dataComputed` with a key): move the value into a `data-*` attribute and read it
with `el.dataset`. Both are your choice, so neither is applied for you. The second is not offered for `dataAttr`
into `href`, `src`, `srcdoc`, `style`, `action`, `formaction` or an `on*` attribute, where a value
from outside is as unsafe read from `el.dataset`, as [Write markup](/markup/#a-template) says. In a
template the fix is offered for a tag inside a JavaScript string of `data-text`, or of `data-attr`,
`data-style` and `data-computed` with a key, with the same exceptions.

```kotlin sample=none
// wrong
span { dataText(userName) }
// right
span {
    attributes["data-user-name"] = userName
    dataText("el.dataset.userName")
}
```

```html
<!-- wrong -->
<span data-text="'{{ name }}'"></span>
<!-- right -->
<span data-value="{{ name }}" data-text="el.dataset.value"></span>
```

More: [Values from outside](/values/#where-escaping-is-not-enough).

## Expressions

### `expression-syntax`

A Datastar attribute's value is not an expression the browser can parse.

Severity: Error.

The message names what the parser met, or, for the slips below, what to write.

An assignment after `&&`, `||` or `??` needs parentheses in JavaScript, and `set`, `setExpr` and `toggle` write one:
`"evt.key === 'Escape' && (${set("open", false)})"`.

Quick fix: the parentheses around such an assignment, quotes around words in `data-text`, the missing braces of an object, `data-signals="count: 0"`
and `data-style="color: red"`, single quotes inside a value that a `"` cuts short, `@get("/x")`, and a
signal without the `{{ }}` or `${ }` of another library, in a page no template engine writes.

```html
<!-- wrong -->
<button data-on:click="@get('/rides'">Ride</button>
<!-- right -->
<button data-on:click="@get('/rides')">Ride</button>
```

More: [Datastar expressions](https://data-star.dev/guide/datastar_expressions).

### `empty-expression`

A Datastar attribute that needs an expression has none.

Severity: Warning in HTML for a value of only spaces or an empty `data-signals`, and for an empty
expression in an action helper such as `dataOnClick(postExpr(""))`. Error for `dataShow("  ")` and
other attribute helpers, which throw as the page renders. An empty value where one is needed is
[`missing-value`](#missing-value).

```kotlin sample=none
// wrong
dataShow("")
// right
dataShow(signal("open"))
```

More: [Datastar: data-show](https://data-star.dev/reference/attributes#data-show) and [The dollar trap](/values/#the-dollar-trap).

### `one-value`

A helper ending in `Expr`, such as `postExpr`, writes its text in parentheses as one value, so a
comma in it is JavaScript's comma operator and only what follows is kept.

Severity: Warning.

Put the options in the lambda after the call.

```kotlin sample=none
// wrong
dataOnClick(postExpr("'/ride', {contentType: 'form'}"))
// right
dataOnClick(post("/ride") { contentType = FetchOptions.ContentType.FORM })
```

More: [Write markup with the DSL](/markup/#the-kotlinxhtml-dsl).

### `statement-split`

Where Datastar uses an expression's value, it splits it at each `;` outside a string or regular
expression, inside brackets too, and returns only the last piece. A `;` in brackets in a statement
before the value does no harm.

Severity: Error where what is left does not parse, otherwise warning.

Quick fix: start the expression with `return`, where no statement comes before the value. Datastar
then leaves it whole. Otherwise put it all in a function without parameters, called at once.

```html
<!-- wrong -->
<p data-text="(x => { $a; return $b })(1)"></p>
<!-- right -->
<p data-text="(() => { $a; return $b })()"></p>
```

More: [Datastar expressions](https://data-star.dev/guide/datastar_expressions).

### `literal-rewritten`

Datastar rewrites a `$name` inside a regular expression, in the text of a template literal whose
`${...}` holds a brace, in a string inside a `${...}`, or in some other strings, into `$['name']`,
which breaks the quote or changes the pattern.

Severity: Warning.

Build the pattern with `new RegExp(...)`, before the template literal if it stands in one. In a
string inside `${...}`, write `\x24name`.

```html
<!-- wrong -->
<p data-show="/^$prefix/.test($name)"></p>
<!-- right -->
<p data-show="new RegExp('^' + $prefix).test($name)"></p>
```

More: [Datastar expressions](https://data-star.dev/guide/datastar_expressions).

### `signal-not-read`

After a `$` Datastar reads only ASCII letters, digits and `_`, so `$år` is no signal, and a quote
or a comment before the `$` can throw its pattern off. The browser then looks for a
JavaScript variable of that name.

Severity: Warning.

Quick fix: remove an extra `$`.

```html
<!-- wrong -->
<p data-text="$år"></p>
<!-- right -->
<p data-text="$year"></p>
```

More: [Read and write signals](/signals/#names).

### `bare-name`

A name without its `$` or its `@` is JavaScript's own. `count++` counts a variable no script has
declared, and `data-show="open"` reads `window.open`, which every page has, so the element always
shows. `get('/rides')` calls a function that does not exist, and `delete('/rides')` is JavaScript's
`delete` operator, which sends nothing.

Severity: Warning.

Quick fix: write the `$` or the `@`, or put quotes around a word that is a text.

```html
<!-- wrong -->
<div data-signals:count="0">
  <button data-on:click="count++; get('/rides')">Ride</button>
</div>
<!-- right -->
<div data-signals:count="0">
  <button data-on:click="$count++; @get('/rides')">Ride</button>
</div>
```

A function or an object of your own, `openModal()` and `chart.reset()`, is not reported, and neither
is a name that a script in the same file writes. A variable that a script in another file declares,
read as a value of its own, is: write `window.limit`.

More: [Read and write signals](/signals/#names) and [Datastar
expressions](https://data-star.dev/guide/datastar_expressions).

### `signal-kebab`

Datastar reads `$total-1` as one signal named `total-1`, not as a subtraction.

Severity: Warning.

Quick fix: write the camel-case signal, or a subtraction with spaces and a `$` before the second
signal. A name that is assigned to gets no subtraction.

```html
<!-- wrong -->
<p data-text="$total-1"></p>
<!-- right -->
<p data-text="$total - 1"></p>
```

More: [Read and write signals](/signals/#names).

### `scope-name`

The expression reads a name Datastar hands only to another attribute: `evt` exists only in
`data-on`, and `patch` only in `data-on-signal-patch`.

Severity: Warning.

```html
<!-- wrong -->
<p data-text="evt.type"></p>
<!-- right -->
<button data-on:click="$kind = evt.type"></button>
```

More: [Datastar: data-on](https://data-star.dev/reference/attributes#data-on) and [Datastar
expressions](https://data-star.dev/guide/datastar_expressions).

## Actions

### `unknown-action`

The action after `@` is not one Datastar has.

Severity: Warning.

Quick fix: change to the nearest real action.

```html
<!-- wrong -->
<button data-on:click="@Post('/ride')"></button>
<!-- right -->
<button data-on:click="@post('/ride')"></button>
```

More: [Datastar: actions](https://data-star.dev/reference/actions).

### `action-space`

A space between an action and its `(` stops Datastar reading it as an action, so the browser gets
a bare `@`.

Severity: Error.

Quick fix: remove the space.

```html
<!-- wrong -->
<button data-on:click="@get ('/rides')"></button>
<!-- right -->
<button data-on:click="@get('/rides')"></button>
```

More: [Datastar: @get](https://data-star.dev/reference/actions#get).

### `pro-action`

The action is Datastar Pro's, a separate bundle: add it, or ignore the hint if you have it.

Severity: Hint.

```html
<!-- needs the Pro bundle -->
<button data-on:click="@clipboard('Gorvek')"></button>
```

More: [Datastar Pro](/install/#later-if-you-need-it) and [Datastar:
actions](https://data-star.dev/reference/actions).

### `action-arity`

The action is given too few arguments to run, or too many, and Datastar ignores the extra ones.

Severity: Warning.

```html
<!-- wrong -->
<button data-on:click="@get()"></button>
<!-- right -->
<button data-on:click="@get('/rides')"></button>
```

More: [Datastar: @get](https://data-star.dev/reference/actions#get).

### `action-argument`

An argument has the wrong type, such as a number where the action wants a string.

Severity: Warning.

Quick fix: where the argument must be one of a few words, change to the nearest.

```html
<!-- wrong -->
<button data-on:click="@get(42)"></button>
<!-- right -->
<button data-on:click="@get('/rides')"></button>
```

More: [Datastar: @get](https://data-star.dev/reference/actions#get).

### `unknown-option`

The options of an action, or a signal filter, have a key Datastar does not read, so it is ignored.

Severity: Warning.

Quick fix: change to the nearest real option.

```html
<!-- wrong -->
<button data-on:click="@get('/rides', {retyr: 'never'})"></button>
<!-- right -->
<button data-on:click="@get('/rides', {retry: 'never'})"></button>
```

More: [Datastar: @get](https://data-star.dev/reference/actions#get).

### `option-value`

An option has a value of the wrong kind, so Datastar throws or falls back to its default.

Severity: Warning.

```html
<!-- wrong -->
<button data-on:click="@get('/rides', {retry: 3})"></button>
<!-- right -->
<button data-on:click="@get('/rides', {retryMaxCount: 3})"></button>
```

More: [Datastar: @get](https://data-star.dev/reference/actions#get).

### `fetch-event-type`

`datastar-fetch` is never sent with that type, so the comparison is never true.

Severity: Warning.

Quick fix: change to the nearest type, such as `datastar-patch-elements` for `patch-elements`, or to
any of `started`, `finished`, `error`, `retrying` and `retries-failed` where none is near.

```html
<!-- wrong -->
<div data-on:datastar-fetch="evt.detail.type == 'done' && ($busy = false)"></div>
<!-- right -->
<div data-on:datastar-fetch="evt.detail.type == 'finished' && ($busy = false)"></div>
```

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running) and
[Datastar: data-on](https://data-star.dev/reference/attributes#data-on).

### `filter-pattern`

Datastar cuts one `/` from each end of a filter written as a string and matches the rest as text,
so flags such as `/i` are not read.

Severity: Warning.

Quick fix: write the regular expression literal.

```html
<!-- wrong -->
<div data-on-signal-patch="@get('/save')" data-on-signal-patch-filter="{include: '/^user/i'}"></div>
<!-- right -->
<div data-on-signal-patch="@get('/save')" data-on-signal-patch-filter="{include: /^user/i}"></div>
```

More: [Read and write signals](/signals/) and [Datastar:
data-on-signal-patch-filter](https://data-star.dev/reference/attributes#data-on-signal-patch-filter).

## Attributes

### `unknown-attribute`

The name looks like a Datastar attribute but is not one.

Severity: Warning. A hint where the name could belong to another library.

Quick fix: change to the nearest real attribute, or write a modifier after a dot with two underscores:
`data-on-interval.500ms` is `data-on-interval__duration.500ms`.

```html
<!-- wrong -->
<div data-signal:count="0"></div>
<!-- right -->
<div data-signals:count="0"></div>
```

More: [Datastar: data-signals](https://data-star.dev/reference/attributes#data-signals) and [The
editors](/editors/).

### `pro-attribute`

The attribute is Datastar Pro's, a separate bundle: add it, or ignore the hint if you have it.

Severity: Hint.

```html
<!-- needs the Pro bundle -->
<div data-persist></div>
```

More: [Datastar Pro](/install/#later-if-you-need-it) and [Datastar:
data-persist](https://data-star.dev/reference/attributes#data-persist).

### `prefix-mismatch`

The prefix Streamlord is set to is `data-star-`, so Datastar ignores an attribute written with
plain `data-`, and the other way round. The prefix is `streamlord.attributePrefix` in VS Code, Attribute
prefix in IntelliJ's Streamlord settings, and `prefix` in the build: `streamlord { prefix = ... }` with
Gradle, `<prefix>` or `-Dstreamlord.prefix` with Maven.

Severity: Warning.

Quick fix: change to the name with the prefix the setting names.

```html
<!-- wrong -->
<button data-on:click="@get('/rides')"></button>
<!-- right -->
<button data-star-on:click="@get('/rides')"></button>
```

More: [Write markup with the DSL](/syntax/#the-aliased-prefix) and [Datastar:
data-on](https://data-star.dev/reference/attributes#data-on).

### `unknown-modifier`

The part after `__` is not a modifier this attribute has, so Datastar ignores it.

Severity: Warning. Error for a key written with a dot, such as `data-on:click.debounce`, which
Datastar reads as part of the event name.

Quick fix: change to the nearest real modifier.

```html
<!-- wrong -->
<input data-on:input__debunce.300ms="@get('/search')">
<!-- right -->
<input data-on:input__debounce.300ms="@get('/search')">
```

More: [Write markup with the DSL](/markup/#the-kotlinxhtml-dsl) and [Datastar:
data-on](https://data-star.dev/reference/attributes#data-on).

### `modifier-args`

A modifier has no argument, or one Datastar reads as something other than you wrote. `__debounce`
with no time waits 0 ms.

Severity: Warning. Error where the modifier cannot work.

Quick fix: add or change the argument.

```html
<!-- wrong -->
<input data-on:input__debounce="@get('/search')">
<!-- right -->
<input data-on:input__debounce.500ms="@get('/search')">
```

More: [Write markup with the DSL](/markup/#the-kotlinxhtml-dsl) and [Datastar:
data-on](https://data-star.dev/reference/attributes#data-on).

### `missing-key`

The attribute needs a key after the colon, such as the event for `data-on`.

Severity: Error.

```html
<!-- wrong -->
<button data-on="@get('/rides')"></button>
<!-- right -->
<button data-on:click="@get('/rides')"></button>
```

More: [Datastar: data-on](https://data-star.dev/reference/attributes#data-on).

### `unexpected-key`

The attribute takes no key.

Severity: Error.

```html
<!-- wrong -->
<p data-text:name="$name"></p>
<!-- right -->
<p data-text="$name"></p>
```

More: [Datastar: data-text](https://data-star.dev/reference/attributes#data-text).

### `wrong-element`

The attribute works only on another element, or only beside another attribute.

Severity: Warning.

```html
<!-- wrong -->
<body data-nonce="YWJjMTIz"></body>
<!-- right -->
<html data-nonce="YWJjMTIz"></html>
```

In the kotlinx.html DSL too, by the element a call stands in: `body { dataNonce(nonce) }`. An
extension function's receiver, `fun BODY.nonce() { dataNonce(it) }`, is not read as the element.

More: [Security](/security/#csp) and [Datastar:
CSP](https://data-star.dev/reference/security#content-security-policy).

### `signal-name-expected`

`data-bind` takes a signal name, and this value is an expression.

Severity: Warning.

```html
<!-- wrong -->
<input data-bind="user.name + 1">
<!-- right -->
<input data-bind="user.name">
```

More: [Datastar: data-bind](https://data-star.dev/reference/attributes#data-bind) and [Signals and
codecs](/signals/).

### `unexpected-value`

The attribute takes no value, and works whatever the value is. To turn it off, remove the attribute.

Severity: Warning.

```html
<!-- wrong -->
<div data-ignore="true"></div>
<!-- right -->
<div data-ignore></div>
```

More: [Datastar: data-ignore](https://data-star.dev/reference/attributes#data-ignore).

### `missing-value`

The attribute needs a value, and Datastar raises `ValueRequired` without one.

Severity: Error.

```html
<!-- wrong -->
<p data-text></p>
<!-- right -->
<p data-text="$name"></p>
```

More: [Datastar: data-text](https://data-star.dev/reference/attributes#data-text).

### `key-and-value`

The signal is given both as a key and as a value, and Datastar raises `KeyAndValueProvided`.

Severity: Error.

```html
<!-- wrong -->
<input data-bind:name="name">
<!-- right -->
<input data-bind:name>
```

More: [Datastar: data-bind](https://data-star.dev/reference/attributes#data-bind).

### `missing-key-or-value`

The attribute needs a signal, as a key or as a value, and Datastar raises `KeyOrValueRequired`
without one.

Severity: Error.

```html
<!-- wrong -->
<input data-bind>
<!-- right -->
<input data-bind:name>
```

More: [Datastar: data-bind](https://data-star.dev/reference/attributes#data-bind).

### `repeated-attribute`

The browser keeps the first attribute of a name on an element and drops the next, so Datastar
never reads it.

Severity: Warning.

Move the second value into the first.

```html
<!-- wrong -->
<p data-show="$open" data-show="$ready"></p>
<!-- right -->
<p data-show="$open && $ready"></p>
```

More: [Datastar: data-show](https://data-star.dev/reference/attributes#data-show).

### `object-expected`

`data-class`, `data-attr` and `data-style` without a key take an object. Datastar goes through a
string one character at a time, so the element gets classes or attributes named `0`, `1` and `2`,
or no style.

Severity: Warning.

```html
<!-- wrong -->
<div data-class="$open ? 'wide' : 'narrow'"></div>
<!-- right -->
<div data-class="{wide: $open, narrow: !$open}"></div>
```

More: [Datastar: data-class](https://data-star.dev/reference/attributes#data-class).

### `unknown-event`

Nothing sends this event to the element. The name is one slip from an event of the browser, or the
browser sends the event elsewhere: `load` goes to an image, a script or a frame and not to a `<div>`,
and `submit` goes to the form and not to the button in it.

Severity: Warning.

Quick fix: change to the nearest event, or `data-on:load` to `data-init`.

```html
<!-- wrong -->
<div data-on:load="@get('/rides')"></div>
<button data-on:clik="@get('/rides')"></button>
<!-- right -->
<div data-init="@get('/rides')"></div>
<button data-on:click="@get('/rides')"></button>
```

An event your own script dispatches is not reported when its name has a hyphen or is a word, such as
`clone` and `preset`.

More: [Datastar: data-on](https://data-star.dev/reference/attributes#data-on) and [Datastar:
data-init](https://data-star.dev/reference/attributes#data-init).

### `computed-value`

Datastar does not accept this `data-computed` value. Without a key it must be an object of
functions, with a key it is the value itself, and it must not change signals or call actions.

Severity: Error where a value in the object is no function, since Datastar then raises
`ComputedExpectedFunction`. Warning where the whole value is no object, so that Datastar declares
nothing from it, and where it calls an action, which runs again each time a signal it reads changes.

```html
<!-- wrong -->
<p data-computed="{total: $a + $b}"></p>
<!-- right -->
<p data-computed="{total: () => $a + $b}"></p>
```

More: [Datastar: data-computed](https://data-star.dev/reference/attributes#data-computed).

### `indicator-without-action`

`data-indicator` tracks the requests its own element sends, and nothing on this element sends one.

Severity: Warning.

```html
<!-- wrong -->
<div data-indicator:busy><button data-on:click="@get('/rides')"></button></div>
<!-- right -->
<button data-indicator:busy data-on:click="@get('/rides')"></button>
```

In the kotlinx.html DSL it is told of the same way:
`div { dataIndicator("busy"); button { dataOnClick(get("/rides")) } }`.

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running) and
[Datastar: data-indicator](https://data-star.dev/reference/attributes#data-indicator).

### `indicator-order`

`data-indicator` comes after an attribute that starts its request first, so the indicator does not
exist yet and its signal stays false.

Severity: Warning.

`data-on-interval` with `.leading` runs at once too, and there only the first request is missed.

Quick fix: move the indicator before it. In the DSL it is offered where `dataIndicator("busy")` and
`dataInit` are statements of the same block.

```html
<!-- wrong -->
<div data-init="@get('/rides')" data-indicator:busy></div>
<!-- right -->
<div data-indicator:busy data-init="@get('/rides')"></div>
```

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running) and
[Datastar: data-indicator](https://data-star.dev/reference/attributes#data-indicator).

### `indicator-shared`

Another element's `data-indicator` writes the same signal. Each counts only its own element's
requests, so the first to end sets the signal false while the other still runs.

Severity: Warning, on the second element and each after it.

Give each its own signal.

```html
<!-- wrong -->
<button data-indicator:busy data-on:click="@get('/a')"></button>
<button data-indicator:busy data-on:click="@get('/b')"></button>
<!-- right -->
<button data-indicator:loading data-on:click="@get('/a')"></button>
<button data-indicator:saving data-on:click="@get('/b')"></button>
```

In the kotlinx.html DSL too, for two elements both written whatever the code does; two in the
branches of an `if`, or in a loop, are left alone.

More: [Datastar: data-indicator](https://data-star.dev/reference/attributes#data-indicator).

### `indicator-invalid-form`

The element sends a form, `contentType: 'form'`, from an event other than `submit`, which fires
only for a valid form. While it is invalid Datastar never ends the request, so the indicator stays
on.

Severity: Warning.

Move both the action and `data-indicator` to the form, with `data-on:submit`.

```html
<!-- wrong -->
<form><input required><button data-indicator:busy data-on:click="@post('/ride', {contentType: 'form'})"></button></form>
<!-- right -->
<form data-indicator:busy data-on:submit="@post('/ride', {contentType: 'form'})"></form>
```

In the kotlinx.html DSL too, for a `button` inside `form { }` with
`dataIndicator("riding")` and `dataOnClick(post("/ride") { contentType = FetchOptions.ContentType.FORM })`.
The warning stands on the `dataOnClick` call, which sends the form.

More: [Datastar: actions](https://data-star.dev/reference/actions).

### `show-with-hidden`

`data-show` sets only `style.display`, so the `hidden` attribute keeps the element hidden when it
is shown.

Severity: Warning.

Quick fix: change `data-show` to `data-attr:hidden`, with the expression negated.

```html
<!-- wrong -->
<p hidden data-show="$open"></p>
<!-- right -->
<p hidden data-attr:hidden="!$open"></p>
```

In the kotlinx.html DSL too: `p { hidden = true; dataShow("\$open") }`, where the fix writes `dataAttr` for
an expression that is one literal.

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running).

## Signals and keys

### `signal-name`

The signal name is one Datastar cannot hold, or that a `$` cannot reach.

Severity: Error where the client holds the signal under another name than the one written, or the
name is blank. Warning where the client holds it as written, but no `$` can reach it, as with
`data-bind="$user"`.

Quick fix: change to a name Datastar can reach.

```html
<!-- wrong -->
<input data-bind="$user">
<!-- right -->
<input data-bind="user">
```

More: [Read and write signals](/signals/#names) and [Datastar:
data-bind](https://data-star.dev/reference/attributes#data-bind).

### `signal-null`

Datastar's client holds no `null`: a null among the signals removes the key, so the signal is
never declared and reads as an empty string.

Severity: Warning.

Declare the value the signal starts as.

```kotlin sample=none
// wrong
dataSignals("selected" to null)
// right
dataSignals("selected" to "")
```

`data-signals:name` with no value, an empty one, `null` or `undefined` is the same to the client:
it removes the signal `name`, and with `__ifmissing` it leaves the signal as it is.

```html
<!-- wrong -->
<div data-signals:selected></div>
<!-- right -->
<div data-signals:selected="''"></div>
```

More: [Read and write signals](/signals/#with-a-codec) and [Datastar:
data-signals](https://data-star.dev/reference/attributes#data-signals).

### `unknown-signal`

Nothing in the project declares the signal read here.

Severity: Warning.

Quick fix: change to the nearest declared signal, where the name looks like a slip of the hand.

```html
<!-- wrong -->
<div data-signals="{userName: ''}"><p data-text="$username"></p></div>
<!-- right -->
<div data-signals="{userName: ''}"><p data-text="$userName"></p></div>
```

More: [What declares a signal](/signals/#what-declares-a-signal) and [The
analysis](/editors/#signals-no-page-declares).

### `signal-never-declared`

No page declares a signal the server reads through a class
(`call.readSignals<Ride>()` or `call.readSignalsOr(Ride())`) or a lookup (`signals.string("query")`),
so it holds its default or null, and `has` is false. Where the property has no default, reading the
class fails. The warning stands on the name: on the class's property, `seats` in
`class Ride(val seats: Int = 0)`, in the file that declares the class, not on the read; and on the
name a lookup is given. A patch of a class, `patchSignals(Form(...))`, declares as a page does, and so
do the keys of an action's `payload`.

A class without `@Serializable` is checked too, since a Jackson mapper reads one.
`KotlinxSignalsCodec` does not: reading such a class through it fails at run time.

Severity: Warning. A hint, once a file, where a page declares signals by a codec whose names the check
cannot read, or, for a class without `@Serializable` alone, by a patch of a class it cannot read, or at
run time, or where the code computes a `payload`.

```kotlin sample=none
@Serializable
class Ride(val seats: Int = 0)
fun Route.ride() = post("/ride") { val ride = call.readSignals<Ride>() }
// wrong
fun page() = div { dataSignals("name" to "") }
// right
fun page() = div { dataSignals("seats" to 0) }
```

More: [The analysis](/editors/#signals-no-page-declares).

### `signal-property-renamed`

The DSL names a signal by a Kotlin property, `dataBind(Search::page)`, and writes the property's
name in Kotlin. The class renames the property for its codec, with `@SerialName` or `@JsonProperty`,
so the server reads a signal of another name, and the one the page binds never reaches it.

Severity: Error.

```kotlin sample=none
@Serializable
data class Search(@SerialName("page_no") val page: Int = 0)
// wrong
fun page() = input { dataBind(Search::page) }
// right
fun page() = input { dataBind("page_no") }
```

A naming strategy set on a Jackson mapper renames every property in the same way, and the check
cannot see it. More: [Signals from properties](/signals/#signals-from-properties).

### `indicator-loop`

A request sent by `data-effect` never stops when the element has a `data-indicator`. The request sets
the indicator's signal while the effect runs, so the effect reads that signal as well, and sends the
request again each time it changes.

Severity: Warning.

Quick fix: change to `data-init`, or put the request in `@peek` where the effect reads a signal.

```html
<!-- wrong -->
<div data-indicator:busy data-effect="$q && @get('/rides')"></div>
<!-- right -->
<div data-indicator:busy data-effect="$q && @peek(() => @get('/rides'))"></div>
```

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running) and
[Datastar: data-indicator](https://data-star.dev/reference/attributes#data-indicator).

### `key-case`

The browser lowercases attribute names, so a camel-case key reaches Datastar lowercased.
`__case.camel` has Datastar read a hyphenated key as camelCase. A property is written the same way:
`__prop.value-as-number`.

Severity: Warning. A hint where the lowercased name is the right one, such as `tabIndex`, or a
DOM event the browser fires in lowercase.

Quick fix: write the key as HTML, SVG, CSS or the DOM has it, or in kebab-case with its `__case`, or
use the object form.

```html
<!-- wrong -->
<div data-on:widgetLoaded="x()"></div>
<!-- right -->
<div data-on:widget-loaded__case.camel="x()"></div>
```

More: [Datastar: casing](https://data-star.dev/reference/attributes#attribute-casing) and
[Read and write signals](/signals/#names).

### `key-case-wire`

A helper writes a key that does not come back as you wrote it.

Severity: Warning where the event you name, such as `keyDown`, is one no browser fires. Hint for
how the key is written and read back.

Quick fix: change to the event the browser fires.

```kotlin sample=none
// wrong
dataOn("keyDown", "x()")
// right
dataOn("keydown", "x()")
```

More: [Read and write signals](/signals/#names) and [Datastar:
casing](https://data-star.dev/reference/attributes#attribute-casing).

### `signal-name-hyphen`

A signal name holds a hyphen, which Datastar reads as a capital in an attribute key and as a
hyphen in an expression. The helper throws as the page renders.

Severity: Error.

Quick fix: change to camel case.

```kotlin sample=none
// wrong
dataSignals("first-name" to "")
// right
dataSignals("firstName" to "")
```

More: [Read and write signals](/signals/#names) and [Datastar:
data-signals](https://data-star.dev/reference/attributes#data-signals).

### `attribute-name-case`

A capital in an attribute name is lowercased by the browser, so `dataAttr` and `dataAnimate` throw
as the page renders.

Severity: Error.

Quick fix: change to the name HTML has, `stroke-width` or `aria-label`. For a name with capitals in
SVG, such as `viewBox`, use the object form, `dataAttr("{viewBox: ...}")`.

```kotlin sample=none
// wrong
dataAttr("strokeWidth", "2")
// right
dataAttr("stroke-width", "2")
```

More: [Read and write signals](/signals/#names) and [Datastar:
data-attr](https://data-star.dev/reference/attributes#data-attr).

### `key-refused`

The helper throws as the page renders: the key ends in `_`, which runs into the `__` that starts
the modifiers, holds a space, a quote or another character that ends an attribute name, mixes
capitals and hyphens so that no key gives it back, or is a signal name `$` cannot reach. `signal(name)`
and its like also refuse a name that would run as code, `signal("open()")`.

Severity: Error.

Quick fix: where the name shows what you mean, as in `dataBind("\$name")`, change to it. For a class
no key can hold, such as `card__title`, write `dataClass("{'card__title': $open}")`.

```kotlin sample=none
// wrong
dataClass("isOpen_", "true")
// right
dataClass("is-open", "true")
```

More: [Read and write signals](/signals/#names) and [Datastar:
data-class](https://data-star.dev/reference/attributes#data-class).

## Content security policy

### `missing-nonce`

`data-nonce` is empty, so Datastar raises `NonceRequired` and does not start. Or a `<meta>` policy
blocks every expression: it does not allow the `data-nonce`, or allows scripts by nonce but not
`'unsafe-eval'` with no `data-nonce`.

Severity: Error.

Quick fix: in HTML, add the policy's nonce as `data-nonce`.

```kotlin sample=none
// wrong
html { dataNonce("") }
// right
html { dataNonce(request.cspNonce) }
```

More: [Security](/security/#csp) and [Datastar:
CSP](https://data-star.dev/reference/security#content-security-policy).

### `invalid-nonce`

The nonce is not a base64 value, so a browser ignores it in the policy and blocks what it would
allow, unless only white space around it is wrong.

Severity: Warning in HTML. Error in Kotlin, where `dataNonce` throws as the page renders.

```html
<!-- wrong -->
<html data-nonce="a.b"></html>
<!-- right -->
<html data-nonce="YWJjMTIz"></html>
```

More: [Security](/security/#csp) and [Datastar:
CSP](https://data-star.dev/reference/security#content-security-policy).

### `unneeded-unsafe-eval`

A `<meta>` policy allows `'unsafe-eval'`, which Datastar never needs with `data-nonce` on `<html>`:
it compiles expressions through nonce scripts.

Severity: Warning.

Drop it unless something else needs it.

```html
<!-- wrong -->
<html data-nonce="YWJj"><meta http-equiv="Content-Security-Policy" content="script-src 'nonce-YWJj' 'unsafe-eval'"></html>
<!-- right -->
<html data-nonce="YWJj"><meta http-equiv="Content-Security-Policy" content="script-src 'nonce-YWJj'"></html>
```

More: [Security](/security/#csp).

## Patching

### `mode-needs-selector`

The patch mode adds to another element, so it needs a selector, and the call throws without one.

Severity: Error.

```kotlin sample=none
// wrong
patchElements(mode = ElementPatchMode.APPEND) { li { id = "brann"; +"Brann" } }
// right
patchElements(selector = "#riders", mode = ElementPatchMode.APPEND) { li { id = "brann"; +"Brann" } }
```

More: [Patch modes and the wire](/protocol/#the-eight-patch-modes).

### `selector-without-transition`

Datastar reads `viewTransitionSelector` only in a view transition, so it does nothing without
`useViewTransition = true`.

Severity: Warning.

Quick fix: add `useViewTransition = true`.

```kotlin sample=none
// wrong
removeElements("#rider", viewTransitionSelector = "#riders")
// right
removeElements("#rider", useViewTransition = true, viewTransitionSelector = "#riders")
```

More: [Datastar events](https://data-star.dev/reference/sse_events).

### `blank-selector`

The selector is blank, and the call throws.

Severity: Error.

```kotlin sample=none
// wrong
removeElements("")
// right
removeElements("#rider")
```

More: [Patch modes and the wire](/protocol/#removing-elements).

### `selector-element`

The selector is a word alone, which matches elements of that name, and HTML has none. An id needs its
`#`, and a class its dot.

Severity: Warning.

Quick fix: write the `#`, or the dot.

```kotlin sample=none
// wrong
removeElements("rider")
// right
removeElements("#rider")
```

It is reported in the `selector` of a form request as well: `@post('/ride', {contentType: 'form', selector: 'rider'})`.

More: [Patch modes and the wire](/protocol/#removing-elements).

### `selector-newline`

The selector holds a line break or a NUL character, and the call throws.

Severity: Error.

```kotlin sample=none
// wrong
patchElements(selector = "#a\n#b") { p { +"x" } }
// right
patchElements(selector = "#a, #b") { p { +"x" } }
```

More: [No SSE injection](/security/).

### `event-refused`

The event call throws as it runs: a blank script, signals that are not one JSON object, or options
that cannot go together.

Severity: Error.

```kotlin sample=none
// wrong
patchSignals("[1, 2]")
// right
patchSignals("{\"seats\": 2}")
```

More: [Patch modes and the wire](/protocol/).

### `script-close`

A `</script` inside a script is escaped to `<\/script`, which is the same text inside a JavaScript
string or regular expression and a syntax error outside one.

Severity: Warning.

Put it in a string, or take it out. `executeScript` writes the `<script>` element itself, so given one it
sends code that does not run.

Quick fix: remove the `<script>` tags around the code.

```kotlin sample=none
// wrong
executeScript("el.textContent = </script>")
// right
executeScript("el.textContent = '</script>'")
```

More: [Security](/security/#check-where-you-redirect).

### `stray-template-end`

A file without `</html>`, `</head>` or `</body>` is a patch, which Datastar parses inside a
`<template>` of its own and patches in what that holds. A `</template>` that ends no `<template>`
the file opened ends Datastar's, and nothing after it is patched in: what follows declares no
signal and runs nothing, and a signal declared there is `unknown-signal` where it is read. The
first such `</template>` is warned of; a page has no template of Datastar's to end, and one in a
`<textarea>` or a `<script>` is text.

Severity: Warning, which the check in the build does not fail on. A partial of a template engine
may end a `<template>` that the file it is included in opens. Then write
`<!--suppress StreamlordMarkupInspection -->` right before the `</template>`, or before the first
tag to cover the whole file, in every editor and in the check.

```html
<!-- wrong -->
<div data-signals:open="false"></div>
</template>
<p data-show="$open"></p>
<!-- right -->
<div data-signals:open="false"></div>
<p data-show="$open"></p>
```

More: [Editors and CI](/editors/#what-the-plugin-does).
