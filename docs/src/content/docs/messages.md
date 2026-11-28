---
title: "Editor messages"
description: "Every message the editors and the analysis give, what it means and how to fix it."
---

Each warning, error and hint from the editors carries a code in brackets, such as
`[unsafe-interpolation]`. Click the code, or the link on the diagnostic, and you land on its entry
here. The command-line and test forms of [the analysis](/analysis/) print the same codes.

Every entry says what the message means, how severe it is, a wrong line and a right one, the quick
fix the editors offer, and the page that explains more. Where the page shows two severities, the
lower one is given when the analysis cannot be sure what a value holds.

```kotlin sample=none
// Merigall's name goes into the page as it is: [unescaped-interpolation]
"<p>$name</p>"
// interpolate escapes it.
interpolate { "<p>${+name}</p>" }
```

## Values from Kotlin in markup

### `kotlin-interpolation`

Kotlin fills in `$count` before the browser sees it, so Datastar never gets a signal. Severity:
error. Quick fixes: write `signal("count")`, make the literal `$$"..."`, or escape the dollar.

```kotlin sample=none
dataText("$count")        // wrong: Kotlin writes the variable's value
dataText(signal("count")) // right
```

More: [The $ trap](/dollar-trap/).

### `unescaped-interpolation`

Kotlin writes a value into element text or an attribute as it is, so text from outside could
carry markup. Severity: warning, or hint when the analysis cannot see the value. Quick fixes: mark the value with `+` in
`interpolate { }`, or mark it as markup with `Trusted(...)` when you built it.

```kotlin sample=none
"<p>$name</p>"                         // wrong: Gorvek's name could hold a tag
interpolate { "<p>${+name}</p>" }      // right: escaped
```

More: [Strings](/strings/#values-from-outside).

### `unsafe-interpolation`

A value lands where escaping is not enough: the start of a URL, a tag or attribute name, a script or
a style. Severity: warning or error, hint when unsure. Quick fixes: quote the value, or mark it with `+` so `interpolate` refuses what runs.

```kotlin sample=none
"<a href=\"$link\">Merigall</a>"                // wrong: the value may be javascript:
interpolate { "<a href=\"${+link}\">Merigall</a>" } // right: a scheme that runs is refused
```

More: [Strings](/strings/#values-from-outside).

### `interpolate-template`

The literal handed to `interpolate` already holds a Kotlin `$` value, which is filled in before
`interpolate` can escape or refuse it. Severity: warning. Quick fix: make it a `%s` placeholder, or
mark the value with `+`.

```kotlin sample=none
interpolate("<p>$name</p>")        // wrong: Kotlin fills it in first
interpolate("<p>%s</p>", name)     // right: interpolate escapes it
```

More: [Strings](/strings/#values-from-outside).

### `interpolate-placeholders`

`interpolate` throws here: the number of `%s` placeholders and values differ, a `%` is not doubled,
or a mark from an outer `interpolate { }` is used in an inner one. Severity: error, warning when unsure. Quick fixes: mark the name in its own block, or pass the value itself.

```kotlin sample=none
interpolate("<p>%s %s</p>", name)         // wrong: two placeholders, one value
interpolate("<p>%s %s</p>", name, house)  // right
```

More: [Strings](/strings/#values-from-outside).

## Expressions

### `expression-syntax`

The value of a Datastar attribute is not a JavaScript expression the browser can parse. Severity: error. No quick fix; the message
carries what the parser met.

```html
<button data-on:click="@get('/rides'">Ride</button>  <!-- wrong: no closing parenthesis -->
<button data-on:click="@get('/rides')">Ride</button>
```

More: [The analysis](/analysis/).

### `empty-expression`

An attribute that needs an expression has none. In Kotlin the DSL helper throws as the page renders. Severity: warning in HTML, error in Kotlin. No quick fix.

```kotlin sample=none
dataShow("")            // wrong: throws as the page renders
dataShow("\$open")      // right
```

More: [The $ trap](/dollar-trap/#the-guard-in-the-dsl).

### `one-value`

A `...Expr` helper writes its expression in parentheses as one value, so a comma in it is
JavaScript's comma operator and everything before it is lost. Severity: warning. No quick fix.

```kotlin sample=none
postExpr("'/ride', {retry: 'never'}")   // wrong: only the options survive
postExpr("'/ride'") { /* options */ }  // right: options go in the lambda
```

More: [The kotlinx.html DSL](/html-dsl/#actions-render-their-options-only-when-set).

### `statement-split`

Datastar splits an expression at each `;` and returns only the last piece, so a value used from an
earlier statement is lost. Severity: warning. No quick fix.

```html
<p data-text="$first; $last"></p>   <!-- wrong: only $last is returned -->
<p data-text="$first + ' ' + $last"></p>
```

More: [The analysis](/analysis/).

### `literal-rewritten`

Datastar rewrites a `$name` inside a regular expression, a template literal or some strings into
`$['name']`, which breaks the quote or changes the pattern. Severity: warning. No quick fix.

```html
<p data-show="/^$prefix/.test($name)"></p>                  <!-- wrong: changes the pattern -->
<p data-show="new RegExp('^' + $prefix).test($name)"></p>
```

More: [The $ trap](/dollar-trap/).

### `signal-not-read`

Datastar reads only ASCII letters, digits and `_` after a `$`, or its pattern is thrown off by a
quote before it. The `$` is then left as a JavaScript variable name. Severity: warning. Quick fix: remove the extra `$`.

```html
<p data-text="$år"></p>     <!-- wrong: not a signal -->
<p data-text="$year"></p>
```

More: [Casing](/casing/#keys-that-are-not-signal-names).

### `signal-kebab`

`$foo-bar` is one signal named `foo-bar`, not a subtraction. Severity: warning. Quick fixes: change
to the camel-case signal, or add spaces for a subtraction.

```html
<p data-text="$total-1"></p>      <!-- wrong: the signal total-1 -->
<p data-text="$total - 1"></p>
```

More: [Casing](/casing/#the-hyphen-after-a-signal).

### `scope-name`

The expression uses a name Datastar only hands to another attribute: `evt` exists only in `data-on`,
`patch` only in `data-on-signal-patch`. Severity: warning. No quick fix.

```html
<p data-text="evt.type"></p>                    <!-- wrong: evt is undefined here -->
<button data-on:click="$kind = evt.type"></button>
```

More: [The analysis](/analysis/).

## Actions

### `unknown-action`

The action after `@` is not one Datastar has. Severity: warning. Quick fix: change to the nearest
real action.

```html
<button data-on:click="@Post('/ride')"></button>   <!-- wrong -->
<button data-on:click="@post('/ride')"></button>
```

More: [The protocol](/protocol/).

### `action-space`

Datastar reads an action only as `@get(` with nothing before the parenthesis. Severity: error.
Quick fix: remove the space.

```html
<button data-on:click="@get ('/rides')"></button>   <!-- wrong -->
<button data-on:click="@get('/rides')"></button>
```

More: [The protocol](/protocol/).

### `pro-action`

The action belongs to Datastar Pro, which is a separate bundle. Severity: hint. No quick fix.

```html
<button data-on:click="@clipboard('Gorvek')"></button>  <!-- needs the Pro bundle -->
```

More: [Datastar Pro](/datastar-pro/).

### `action-arity`

The action is given too few or too many arguments, and Datastar ignores the extra ones. Severity:
warning. No quick fix.

```html
<button data-on:click="@get()"></button>               <!-- wrong: needs a uri -->
<button data-on:click="@get('/rides')"></button>
```

More: [The protocol](/protocol/).

### `action-argument`

An argument has the wrong type, such as a number where the action wants a string. Severity: warning.
Quick fix, where the value is a known choice: change to the allowed one.

```html
<button data-on:click="@get(42)"></button>         <!-- wrong: throws FetchNoUrlProvided -->
<button data-on:click="@get('/rides')"></button>
```

More: [The protocol](/protocol/).

### `unknown-option`

The options object of an action, or a signal filter, has a key Datastar does not read. Severity:
warning. Quick fix: change to the nearest real option.

```html
<button data-on:click="@get('/rides', {retyr: 'never'})"></button>   <!-- wrong -->
<button data-on:click="@get('/rides', {retry: 'never'})"></button>
```

More: [The protocol](/protocol/).

### `option-value`

An option has a value of the wrong kind, so Datastar throws or falls back to its default. Severity:
warning. No quick fix.

```html
<button data-on:click="@get('/rides', {retry: 3})"></button>         <!-- wrong -->
<button data-on:click="@get('/rides', {retry: 'always'})"></button>
```

More: [The protocol](/protocol/).

### `fetch-event-type`

`datastar-fetch` is never dispatched with that type, so the listener never runs. Severity: warning.
Quick fix: change to `started`, `finished`, `error`, `retrying` or `retries-failed`, whichever is nearest.

```html
<div data-on:datastar-fetch="evt.detail.type == 'done' && ($busy = false)"></div>   <!-- wrong -->
<div data-on:datastar-fetch="evt.detail.type == 'finished' && ($busy = false)"></div>
```

More: [Loading indicators](/loading-indicators/).

### `filter-pattern`

Datastar cuts one `/` from each end of a string filter and matches the rest as text, so flags such as
`/i` are not read. Severity: warning. Quick fix: write the regular expression literal.

```html
<div data-on-signal-patch-filter="{include: '/^user/i'}"></div>   <!-- wrong: /i is matched as text -->
<div data-on-signal-patch-filter="{include: /^user/i}"></div>
```

More: [Signals and codecs](/signals/).

## Attributes

### `unknown-attribute`

The name looks like a Datastar attribute but is not one. Severity: warning, hint when the name could
be someone else's. Quick fix: change to the nearest real attribute.

```html
<div data-shwo="$open"></div>   <!-- wrong -->
<div data-show="$open"></div>
```

More: [The editors](/editors/).

### `pro-attribute`

The attribute belongs to Datastar Pro, which is a separate bundle. Severity: hint. No quick fix.

```html
<div data-persist></div>   <!-- needs the Pro bundle -->
```

More: [Datastar Pro](/datastar-pro/).

### `prefix-mismatch`

The attribute prefix in the Streamlord settings and the one written do not match, so Datastar
ignores the attribute. Severity: warning. Quick fix: change to the prefixed name.

```html
<button data-on:click="@get('/rides')"></button>        <!-- wrong when the prefix is data-star- -->
<button data-star-on:click="@get('/rides')"></button>
```

More: [The kotlinx.html DSL](/html-dsl/#the-aliased-bundle).

### `unknown-modifier`

The modifier after `__` is not one this attribute has, so Datastar ignores it. Severity: warning.
Quick fix: change to the nearest real modifier.

```html
<input data-on:input__debunce.300ms="@get('/search')">   <!-- wrong -->
<input data-on:input__debounce.300ms="@get('/search')">
```

More: [The kotlinx.html DSL](/html-dsl/#modifiers-are-a-block-not-a-string).

### `modifier-args`

A modifier has no argument, or one Datastar clamps or misreads. Severity: warning, error where it
cannot work. Quick fix: add or change the argument.

```html
<input data-on:input__debounce="@get('/search')">         <!-- wrong: waits a default time -->
<input data-on:input__debounce.500ms="@get('/search')">
```

More: [The kotlinx.html DSL](/html-dsl/#modifiers-are-a-block-not-a-string).

### `missing-key`

The attribute needs a key after the colon. Severity: error. No quick fix.

```html
<button data-on="@get('/rides')"></button>          <!-- wrong: which event? -->
<button data-on:click="@get('/rides')"></button>
```

More: [The editors](/editors/).

### `unexpected-key`

The attribute takes no key. Severity: error. No quick fix.

```html
<p data-text:name="$name"></p>    <!-- wrong -->
<p data-text="$name"></p>
```

More: [The editors](/editors/).

### `wrong-element`

The attribute works only on another element, or only beside another attribute. Severity: warning.
No quick fix.

```html
<body data-nonce="abc123"></body>    <!-- wrong: only on html -->
<html data-nonce="abc123"></html>
```

More: [Security](/security/#csp).

### `signal-name-expected`

The attribute takes a signal name, and the value is an expression. Severity: warning. No quick fix.

```html
<input data-bind="$user.name">    <!-- wrong -->
<input data-bind="user.name">
```

More: [Signals and codecs](/signals/).

### `unexpected-value`

The attribute takes no value. Severity: warning. No quick fix.

```html
<div data-ignore="true"></div>   <!-- wrong -->
<div data-ignore></div>
```

More: [The editors](/editors/).

### `missing-value`

The attribute needs a value, and Datastar raises `ValueRequired` without one. Severity: error. No
quick fix.

```html
<p data-text></p>             <!-- wrong -->
<p data-text="$name"></p>
```

More: [The editors](/editors/).

### `key-and-value`

The signal is given both as a key and as a value, and Datastar raises `KeyAndValueProvided`.
Severity: error. No quick fix.

```html
<input data-bind:name="name">   <!-- wrong: both -->
<input data-bind:name>
```

More: [Signals and codecs](/signals/).

### `missing-key-or-value`

The attribute needs a signal as a key or as a value, and Datastar raises `KeyOrValueRequired`
without one. Severity: error. No quick fix.

```html
<input data-bind>          <!-- wrong -->
<input data-bind:name>
```

More: [Signals and codecs](/signals/).

### `repeated-attribute`

The browser keeps the first attribute of a name and drops the next, so Datastar never reads it.
Severity: warning. No quick fix.

```html
<p data-show="$open" data-show="$ready"></p>    <!-- wrong: the second is dropped -->
<p data-show="$open && $ready"></p>
```

More: [The editors](/editors/).

### `computed-value`

A `data-computed` value is not what Datastar accepts: without a key it must be an object of functions,
and it must not call actions. Severity: error or warning. No quick fix.

```html
<p data-computed="{total: $a + $b}"></p>          <!-- wrong: not a function -->
<p data-computed="{total: () => $a + $b}"></p>
```

More: [Signals and codecs](/signals/).

### `indicator-without-action`

`data-indicator` tracks the requests its own element sends, and nothing on this element sends one.
Severity: warning. No quick fix.

```html
<div data-indicator:busy><button data-on:click="@get('/rides')"></button></div>   <!-- wrong -->
<button data-indicator:busy data-on:click="@get('/rides')"></button>
```

More: [Loading indicators](/loading-indicators/#what-data-indicator-follows).

### `indicator-order`

`data-indicator` comes after an attribute that starts its request first, so the indicator does not
exist yet and its signal stays false. Severity: warning. Quick fix: move the indicator before it.

```html
<div data-init="@get('/rides')" data-indicator:busy></div>   <!-- wrong -->
<div data-indicator:busy data-init="@get('/rides')"></div>
```

More: [Loading indicators](/loading-indicators/#the-indicator-before-data-init).

## Signals and keys

### `signal-name`

The signal name is one Datastar cannot hold or reach with a `$`. Severity: error or warning. Quick
fix: change to a name it can reach.

```html
<input data-bind="$user">    <!-- wrong: the $ is part of the name -->
<input data-bind="user">
```

More: [Casing](/casing/#why-a-signal-name-has-no-hyphen).

### `signal-null`

Datastar's client holds no `null`: a null among the signals removes the key, and the expression
reads an empty string. Severity: warning. No quick fix.

```html
<div data-signals="{selected: null}"></div>   <!-- wrong: selected is not declared -->
<div data-signals="{selected: ''}"></div>
```

More: [Signals and codecs](/signals/#signals-that-stay-in-the-browser).

### `unknown-signal`

No markup or code in the project declares the signal an expression reads. Severity: warning. Quick
fix: change to the nearest declared signal.

```html
<div data-signals="{userName: ''}"><p data-text="$username"></p></div>   <!-- wrong -->
<div data-signals="{userName: ''}"><p data-text="$userName"></p></div>
```

More: [The analysis](/analysis/#signals-the-pages-never-declare).

### `signal-never-declared`

A Kotlin signal class property, or a lookup in server code, names a signal no markup declares, so it
always holds its default. Severity: warning. No quick fix.

```kotlin sample=none
class Ride(val seats: Int = 0)    // wrong when no page declares seats
// declare it in the page: dataSignals("seats" to 0)
```

More: [The analysis](/analysis/#signals-the-pages-never-declare).

### `key-case`

The browser lowercases attribute names, so a camel-case key arrives in the wrong case. Severity:
warning, hint where the browser's own event has that spelling. Quick fix: write the kebab-case key,
or use the object form.

```html
<div data-on:widgetLoaded="..."></div>              <!-- wrong: arrives as widgetloaded -->
<div data-on:widget-loaded__case.camel="..."></div>
```

More: [Casing](/casing/).

### `key-case-wire`

A Kotlin helper writes a key that comes back in another case on the wire. Severity: warning, hint
where no spelling gives the name back. Quick fix: change to the spelling the browser fires.

```kotlin sample=none
dataOn("keyDown", "x()")   // wrong: no browser fires keyDown
dataOn("keydown", "x()")
```

More: [Casing](/casing/#the-dsl-applies-the-rule-for-you).

### `signal-name-hyphen`

A signal name holds a hyphen, which Datastar reads as a capital in a key and as a hyphen in an
expression. The DSL throws as the page renders. Severity: error. Quick fix: change to camel case.

```kotlin sample=none
dataSignals("first-name" to "")   // wrong
dataSignals("firstName" to "")
```

More: [Casing](/casing/#why-a-signal-name-has-no-hyphen).

### `attribute-name-case`

A capital in an attribute name is lowercased by the browser, so the DSL refuses it as the page
renders. Severity: error. Quick fix: write the name as HTML has it.

```kotlin sample=none
attributes["strokeWidth"] = "2"    // wrong
attributes["stroke-width"] = "2"
```

More: [Casing](/casing/#keys-that-are-not-signal-names).

### `key-refused`

A key is one the DSL refuses as the page renders: it ends in `_`, which runs into the `__` of the
modifiers, or `$` cannot reach it. Severity: error. No quick fix.

```kotlin sample=none
dataSignals("isOpen_" to false)   // wrong: read as is-open
dataSignals("isOpen" to false)
```

More: [Casing](/casing/#keys-that-are-not-signal-names).

## Content security policy

### `missing-nonce`

`data-nonce` is empty, so Datastar raises `NonceRequired` and does not start. Severity: error. No quick
fix.

```kotlin sample=none
html { dataNonce("") }       // wrong: throws as the page renders
html { dataNonce(request.cspNonce) }
```

More: [Security](/security/#csp).

### `invalid-nonce`

The nonce is not a base64 value, so a browser ignores it in the policy and blocks what it would
allow. Severity: warning, error in the DSL. No quick fix.

```html
<html data-nonce="a.b"></html>          <!-- wrong: a dot is not base64 -->
<html data-nonce="YWJjMTIz"></html>
```

More: [Security](/security/#csp).

## Patching

### `missing-id`

An element in a patch has no `id`, so without a selector Datastar finds nothing to replace and
ignores it. Severity: warning. Quick fix: add an id.

```kotlin sample=none
patchElements("<div>Gorvek rides</div>")             // wrong
patchElements("<div id=\"rider\">Gorvek rides</div>")
```

More: [The protocol](/protocol/).

### `mode-needs-selector`

The patch mode appends or inserts inside another element, so it needs a selector, and the call
throws without one. Severity: error. Quick fix: add `selector = ""` for you to fill in.

```kotlin sample=none
patchElements("<li>Brann</li>", mode = ElementPatchMode.APPEND)                     // wrong
patchElements("<li>Brann</li>", selector = "#riders", mode = ElementPatchMode.APPEND)
```

More: [The protocol](/protocol/#the-eight-patch-modes).

### `blank-selector`

The selector is blank, and the call throws. Severity: error. No quick fix.

```kotlin sample=none
removeElements("")           // wrong
removeElements("#rider")
```

More: [The protocol](/protocol/#removing-elements).

### `selector-newline`

The selector holds a line break or NUL character, and the call throws. Severity: error. No quick fix.

```kotlin sample=none
patchElements(html, selector = "#a\n#b")   // wrong
patchElements(html, selector = "#a, #b")
```

More: [Security](/security/#no-sse-injection).

### `event-refused`

The event builder throws as it runs: a blank script, signals that are not one JSON object, or
options that cannot go together. Severity: error. No quick fix.

```kotlin sample=none
patchSignals("[1, 2]")                 // wrong: an array, not an object
patchSignals("{\"seats\": 2}")
```

More: [The protocol](/protocol/).

### `script-close`

A `</script` inside a script body is escaped to `<\/script`, which works only inside a JavaScript
string or regular expression. Severity: warning. No quick fix.

```kotlin sample=none
executeScript("el.innerHTML = </script>")   // wrong: outside a string
executeScript("el.innerHTML = '</script>'")
```

More: [Security](/security/#no-script-breakout).

## Markup structure

### `unclosed`

An element in the markup is never closed. Severity: error. No quick fix.

```html
<div><span>Merigall</div>    <!-- wrong: span is never closed -->
<div><span>Merigall</span></div>
```

More: [Strings](/strings/).

### `stray-close`

A closing tag has no opening tag. Severity: error. No quick fix.

```html
<div>Merigall</div></div>    <!-- wrong -->
<div>Merigall</div>
```

More: [Strings](/strings/).

### `top-level-text`

Datastar patches whole elements, so text at the top of a patch is not one. Severity: warning. No quick fix.

```kotlin sample=none
patchElements("Gorvek rides")                    // wrong
patchElements("<p id=\"rider\">Gorvek rides</p>")
```

More: [The protocol](/protocol/).
