---
title: "Editor messages"
description: "Every message the editors and checkProject give, what it means and how to fix it."
lengthException: "a catalog with one entry per code; each entry's length is held by MessagesPageJvmTest"
---

Each warning, error and hint from the editors and [the
analysis](/editors/#check-the-same-in-ci) carries a code in brackets, such as
`[unsafe-interpolation]`; in an editor, click it for its entry here.

A *mark* is a `+` in front of a value inside `interpolate { }`, as in `${+name}`. `interpolate`
escapes the value, refuses it, or writes it as markup, by its kind and where it lands. See [Values
from outside](/values/#mark-the-value-with-).

Met most often: [`unescaped-interpolation`](#unescaped-interpolation),
[`kotlin-interpolation`](#kotlin-interpolation), [`interpolate-template`](#interpolate-template),
[`unsafe-interpolation`](#unsafe-interpolation) and
[`interpolate-placeholders`](#interpolate-placeholders).


## Values from Kotlin in markup

### `unescaped-interpolation`

Kotlin puts the value into the HTML exactly as it is. If it can come from a user, a `<script>` in
it becomes real markup.

Severity: Warning. A hint where the editor cannot tell what the value holds. Safe to ignore only
for a value you wrote yourself.

Quick fix: write the string as `interpolate { }` with a `+` mark. HTML you built yourself is
declared `Html`. There is no fix where another value in the string is one `interpolate` refuses, or may be
markup it would escape; the message names that value.

```kotlin sample=none
// wrong
"<p>$name</p>"
// right
interpolate { "<p>${+name}</p>" }
```

More: [Values from outside](/values/#markup-you-built-yourself).

### `kotlin-interpolation`

Kotlin fills in `$count` itself, so the browser never gets a signal named `count`.

If you mean the server's value, only a number or a boolean is safe in an expression. Put text in an
attribute of its own, `data-label`, and read it with `el.dataset.label`.

Severity: Error. A warning in a Datastar attribute of an HTML string, where it may be meant as
the server's value, and a hint for a number or a boolean, which is safe there.

Quick fix: write `signal("count")`, make the literal `$$"..."`, or escape the dollar.

```kotlin sample=none
// wrong
dataText("$count")
// right
dataText(signal("count"))
```

More: [The dollar trap](/values/#the-dollar-trap).

### `interpolate-template`

Kotlin fills in a plain `$name` in the string before `interpolate` sees it, so it is not escaped.
In an `Html` filled in so, a `%s` counts as a placeholder and `%%` as a per cent sign, and
`interpolate` throws or changes the markup. A `String` of markup passed as a value is escaped, so
its tags print as text: pass the `Html`, `joinToHtml()` of a list, or one `Html` of the markup.

Severity: Warning. A hint where the editor cannot tell the type of the value.

Quick fix: make the value a `%s` placeholder, or mark it with `+` in `interpolate { }`.

```kotlin sample=none
// wrong
interpolate("<p>$name</p>")
// right
interpolate("<p>%s</p>", name)
```

More: [Values from outside](/values/#markup-you-built-yourself).

### `unsafe-interpolation`

The value goes where escaping cannot make it safe: a URL that loads code, as in `<script
src="https://$host/a.js">`, or starts with a scheme that runs, as in `href="javascript:$x"`; a
Datastar expression, a script or style, an end tag, a list of attributes, or a tag or attribute
name. Also an unquoted attribute value, an unsigned number, and a marked value in an `Html` outside
element text. Attributes that a function in another file or a library gives, `<button
${button.toHtml()}>`, get no message: the function answers for them.

What to write instead:

- In a script or an event handler: put the value in a `data-*` attribute and read it from there. In a
  Datastar expression that is `el.dataset.label`.
- In a script you send with `executeScript` and its like: `JsonWriter.writeString`, outside the script's own
  quotes, as in `executeScript("say('Hi ' + ${JsonWriter.writeString(name)})")`. With Datastar's own Kotlin
  library, put the value in a signal or a `data-*` attribute: it does not escape a `</script>` in the text.
- In `style`: a number, or a choice between classes. In a `<style>`: CSS you wrote into the markup. Your own
  CSS from elsewhere goes in as `Trusted` in `interpolate`.
- In a URL that loads code: the start of it written into the markup, since an `https://` URL from outside
  can load code from anywhere.
- As the name of a tag or an attribute: a literal. `<h$level>` is fine when your code chose `level`.
- A number that may be `null`: a default with `?:`. Kotlin writes a number that cannot be `null` itself.

Severity: Error where `interpolate` certainly throws. Warning otherwise, which `checkProject`
fails on too. Hint where an attribute value only lacks quotes, an unsigned number needs `toLong()`,
or the editor cannot tell the type of a value in `style` or a Datastar attribute, or of a tag name,
end tag or attribute name.

Quick fix: start a URL with `/`, `#` or `https://`, mark the value with `+`, quote it, or `Convert
... with toLong()`.

```kotlin sample=none
// wrong
"<a href=\"$link\">Merigall</a>"
// right
interpolate { "<a href=\"${+link}\">Merigall</a>" }
```

More: [Values from outside](/values/#markup-you-built-yourself).

### `interpolate-placeholders`

`interpolate` throws as it runs: the string has a different number of `%s` placeholders than
values (write `%%s` for a `%s` meant as text). It also throws for a value, or an `Html`, holding a
mark of its own block that it would escape, such as `listOf(+name)`, `"Hi ${+name}"` or `+name`
handed to the placeholder form, and for markup holding a mark an outer `interpolate { }` made.

Severity: Error where it certainly throws, warning where it may. Hint for a collection such as
`listOf(a, b)` written as one value: nothing throws, but the list is written as one text.

Quick fix: mark the name in this block, pass the elements or the value itself, or write the
elements out.

```kotlin sample=none
// wrong
interpolate("<p>%s %s</p>", name)
// right
interpolate("<p>%s %s</p>", name, name)
```

More: [Values from outside](/values/#markup-you-built-yourself).

### `trusted-outside-text`

`Trusted(x)` writes `x` as it is, unescaped and unchecked, and here `x` is a `String` that can come
from outside: a parameter, a property, an element of a list, or a change of one such as
`name.trim()`. A literal, a constant, `interpolate(...).text` and a number's text say nothing.

Severity: Warning. A hint where `x` is an element of a collection the editor cannot see. There is no
message where `x` is what a call gives, `Trusted(markdownToHtml(md))`: wrapping it is your word that
it is safe. Only `checkProject(strict = true)` fails on the warning, so markup you vouch for still
builds.

If `x` is markup you built, declare it `Html` where it is built, or leave `Trusted` as it is.

Quick fix: `Drop Trusted around x` where `interpolate` would escape `x` itself, in element text, a
quoted attribute or a URL. Elsewhere the message says what the place needs, such as a
`data-*` attribute for a script.

```kotlin sample=none
// wrong
fun page(name: String) = interpolate { "<p>${+Trusted(name)}</p>" }
// right
fun page(name: String) = interpolate { "<p>${+name}</p>" }
```

More: [Values from outside](/values/#markup-you-built-yourself).

## Expressions

### `expression-syntax`

A Datastar attribute's value is not an expression the browser can parse.

Severity: Error.

The message names what the parser met.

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
expression, inside brackets too, and returns only the last piece.

Severity: Warning.

A function without parameters, called at once, is kept whole.

```html
<!-- wrong -->
<p data-text="(x => { $a; return $b })(1)"></p>
<!-- right -->
<p data-text="(() => { $a; return $b })()"></p>
```

More: [Datastar expressions](https://data-star.dev/guide/datastar_expressions).

### `literal-rewritten`

Datastar rewrites a `$name` inside a regular expression, in the text of a template literal whose
`${...}` holds a brace, or in some strings, into `$['name']`, which breaks the quote or changes the
pattern.

Severity: Warning.

Build the pattern with `new RegExp(...)`.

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

### `signal-kebab`

Datastar reads `$total-1` as one signal named `total-1`, not as a subtraction.

Severity: Warning.

Quick fix: write the camel-case signal, or add spaces for a subtraction.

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
<button data-on:click="@get('/rides', {retry: 'always'})"></button>
```

More: [Datastar: @get](https://data-star.dev/reference/actions#get).

### `fetch-event-type`

`datastar-fetch` is never sent with that type, so the listener never runs.

Severity: Warning.

Quick fix: change to `started`, `finished`, `error`, `retrying` or `retries-failed`, whichever is
nearest.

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

Quick fix: change to the nearest real attribute.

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

The Streamlord setting `streamlord.attributePrefix` says `data-star-`, so Datastar ignores an
attribute written with plain `data-`, and the other way round.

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

The attribute takes no value.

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

### `computed-value`

Datastar does not accept this `data-computed` value. Without a key it must be an object of
functions, and it must not call actions.

Severity: Error or warning, as the message says.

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

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running) and
[Datastar: data-indicator](https://data-star.dev/reference/attributes#data-indicator).

### `indicator-order`

`data-indicator` comes after an attribute that starts its request first, so the indicator does not
exist yet and its signal stays false.

Severity: Warning.

Quick fix: move the indicator before it.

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

Severity: Warning.

Give each its own signal.

```html
<!-- wrong -->
<button data-indicator:busy data-on:click="@get('/a')"></button>
<button data-indicator:busy data-on:click="@get('/b')"></button>
<!-- right -->
<button data-indicator:loading data-on:click="@get('/a')"></button>
<button data-indicator:saving data-on:click="@get('/b')"></button>
```

More: [Datastar: data-indicator](https://data-star.dev/reference/attributes#data-indicator).

### `indicator-invalid-form`

The element sends a form, `contentType: 'form'`, from an event other than `submit`, which fires
only for a valid form. While it is invalid Datastar never ends the request, so the indicator stays
on.

Severity: Warning.

Send it from `data-on:submit` on the form.

```html
<!-- wrong -->
<form><input required><button data-indicator:busy data-on:click="@post('/ride', {contentType: 'form'})"></button></form>
<!-- right -->
<form data-indicator:busy data-on:submit="@post('/ride', {contentType: 'form'})"></form>
```

More: [Datastar: actions](https://data-star.dev/reference/actions).

### `show-with-hidden`

`data-show` sets only `style.display`, so the `hidden` attribute keeps the element hidden when it
is shown.

Severity: Warning.

Toggle `hidden` with `data-attr:hidden`.

```html
<!-- wrong -->
<p hidden data-show="$open"></p>
<!-- right -->
<p hidden data-attr:hidden="!$open"></p>
```

More: [Live views and loading indicators](/live-views/#show-that-a-request-is-running).

## Signals and keys

### `signal-name`

The signal name is one Datastar cannot hold, or that a `$` cannot reach.

Severity: Error or warning, as the message says.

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

Quick fix: change to the nearest declared signal.

```html
<!-- wrong -->
<div data-signals="{userName: ''}"><p data-text="$username"></p></div>
<!-- right -->
<div data-signals="{userName: ''}"><p data-text="$userName"></p></div>
```

More: [The analysis](/editors/#signals-no-page-declares).

### `signal-never-declared`

No page declares a signal the server reads through a class
(`call.readSignals<Ride>()`) or a lookup (`signals.string("query")`), so it holds its
default or null. A patch of a class, `patchSignals(Form(...))`, declares as a page does.

Severity: Warning. A hint, once a file, where a page declares signals by a codec whose names the check
cannot read, or, for a class without `@Serializable` alone, by a patch of a class it cannot read, or at
run time.

```kotlin sample=none
class Ride(val seats: Int = 0)
fun Route.ride() = post("/ride") { val ride = call.readSignals<Ride>() }
// wrong
fun page() = div { dataSignals("name" to "") }
// right
fun page() = div { dataSignals("seats" to 0) }
```

More: [The analysis](/editors/#signals-no-page-declares).

### `key-case`

The browser lowercases attribute names, so a camel-case key reaches Datastar lowercased.
`__case.camel` has Datastar read a hyphenated key as camelCase.

Severity: Warning. A hint where the key is a DOM event the browser fires in lowercase.

Quick fix: write the kebab-case key with its `__case`, or use the object form.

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
how the key is written and read back, and whether any spelling gives it back.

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

Quick fix: change to `stroke-width` or `strokewidth`.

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
the modifiers, holds a space, a quote or another character that ends an attribute name, or is a
signal name `$` cannot reach.

Severity: Error.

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

### `missing-id`

An element in a patch has no `id`, so without a selector Datastar finds nothing to replace and
ignores it.

Severity: Warning.

Quick fix: add the id.

```kotlin sample=none
// wrong
patchElements("<div>Gorvek rides</div>")
// right
patchElements("<div id=\"rider\">Gorvek rides</div>")
```

More: [Patch modes and the wire](/protocol/).

### `mode-needs-selector`

The patch mode adds to another element, so it needs a selector, and the call throws without one.

Severity: Error.

Quick fix: add `selector = ""` for you to fill in.

```kotlin sample=none
// wrong
patchElements("<li id=\"brann\">Brann</li>", mode = ElementPatchMode.APPEND)
// right
patchElements("<li id=\"brann\">Brann</li>", selector = "#riders", mode = ElementPatchMode.APPEND)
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

### `selector-newline`

The selector holds a line break or a NUL character, and the call throws.

Severity: Error.

```kotlin sample=none
// wrong
patchElements("<p id=\"a\">x</p>", selector = "#a\n#b")
// right
patchElements("<p id=\"a\">x</p>", selector = "#a, #b")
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

A `</script` inside a script is escaped to `<\/script`, which works only inside a JavaScript
string or regular expression. There is no clean way to write it outside one.

Severity: Warning.

Write the `<\/` yourself inside a string.

```kotlin sample=none
// wrong
executeScript("el.innerHTML = </script>")
// right
executeScript("el.innerHTML = '<\\/script>'")
```

More: [Security](/security/#check-where-you-redirect).

## Markup structure

### `unclosed`

A patch holds an element that is never closed.

Severity: Error.

```kotlin sample=none
// wrong
patchElements("<div id=\"a\"><span>x</div>")
// right
patchElements("<div id=\"a\"><span>x</span></div>")
```

More: [Patch modes and the wire](/protocol/).

### `stray-close`

A patch holds a closing tag with no opening tag.

Severity: Error.

```kotlin sample=none
// wrong
patchElements("<div id=\"a\">x</div></div>")
// right
patchElements("<div id=\"a\">x</div>")
```

More: [Patch modes and the wire](/protocol/).

### `top-level-text`

Without a `selector` Datastar patches whole elements, and this patch holds text that is not in one.

Severity: Warning.

Wrap the text in an element.

```kotlin sample=none
// wrong
patchElements("Gorvek rides")
// right
patchElements("<p id=\"rider\">Gorvek rides</p>")
```

More: [Patch modes and the wire](/protocol/).
