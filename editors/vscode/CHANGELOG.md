# Changelog

All notable changes to the Streamlord extension are recorded here.

## 0.23.0

**For Streamlord 1.0.0-rc2**

**New messages**

Warnings, for mistakes that compiled and did nothing, or the wrong thing, without a word:

- `bare-name`: a signal without its `$` or an action without its `@`, such as `count++`,
  `data-show="open"` and `get('/x')`.
- `unknown-event`: `data-on:clik`, `data-on:load` on an element that gets no load event, and
  `data-on:submit` on the button of a form.
- `selector-element`: `selector = "list"`, which lacks a `#` or a dot.
- `indicator-loop`: a request sent by `data-effect` on an element with `data-indicator`, which is
  sent again and again.
- `object-expected`: a string for `data-class`, `data-attr` or `data-style` without a key.

**New**

- `@DatastarExpression`, new in Streamlord 1.0.0-rc2, marks a function, a property or a parameter of
  your own whose `String` is a Datastar expression, so a helper of the project is no longer
  `value-as-expression`. What a marked function returns and what a marked parameter is given are
  judged like any other expression, and a quick fix adds the mark to a helper of the same file. The
  extension reads the text of the project alone, so a helper from a library is still warned of; the
  `check` tasks and IntelliJ know it.
- `value-as-expression` finds more places where a value from outside becomes code: `payloadExpr` and
  the other options that take an expression, the expressions of a `SignalFilter`, and
  `attributes["data-on:click"] = value`, `attributes.put(...)`, `attributes.putAll(...)` and `+=`.
- `expression-syntax` tells of an assignment helper after `&&`, `||` or `??`, which JavaScript
  refuses without parentheses, with a quick fix.

**Fixes**

- Expressions put together in ordinary Kotlin are read as your own: a `val` or a local `var` that
  holds one, `if`, `when`, `let`, `joinToString` and `buildString`. Several of them were errors, with
  quick fixes that broke the page.
- `kotlin-interpolation` advises what its first quick fix writes, and is silent for a constant, a
  number beside an escaped signal and a value that chooses the signal, `\$row$id`.
- `unsafe-interpolation` shows the whole string to write, with a quick fix, and is silent for what
  `js`, `set` and `get("/x/$name")` write, since they escape the text.
- Messages, hover texts and quick fixes advise what Datastar runs: durations in seconds and minutes
  are converted, `ariaLabel` is `aria-label`, `data-on:click.debounce.500ms` is told what to write,
  and your own `data-on-label` is no longer called old Datastar syntax.
- `dataOnClick("/todos")` is told that it is an address, and the fix writes `@get('/todos')`.
- A signal picked from completion after `$` in a Kotlin string is written `\$count`, so that it
  reaches the browser. Completion of modifiers says what each one does, and completion in the middle
  of a name leaves what follows it alone.
- Hovering `$count` in a plain Kotlin string no longer says that Datastar reads it as the signal.
- JSON from a template engine's own filter in `data-signals`, `{{ state|json_encode }}`, is no longer
  warned of.
- Files with thousands of elements that use `hidden`, and expressions with thousands of `let`, are
  read in a fraction of the time.
- The command palette no longer shows "Streamlord: Streamlord:".

## 0.22.0

**For Streamlord 1.0.0-rc1, under its new packages**

The extension knows Streamlord by `no.sobernetics.streamlord.*` alone, the packages of 1.0.0-rc1.
A project still on `io.github.markusaugust.streamlord` 0.26.0 or older gets no Streamlord help in
its Kotlin files from this release, for the SDK's calls and the DSL alike; its templates and HTML
files are read as before. The extension's own id stays, so it updates in place.

**New messages**

- `value-as-expression`: a value that is no literal handed to a DSL call that takes an expression,
  `dataText(userName)`, and a template tag in an attribute Datastar runs,
  `data-text="'{{ name }}'"`, in every engine Streamlord reads. A constant, a `val` of your own
  words and Streamlord's helpers given your own names are silent. A fix moves the value into a
  `data-*` attribute read with `el.dataset`; it is your choice, so it is never preferred.
- `stray-template-end`: a `</template>` in a patch that ends no `<template>` the file opened, after
  which Datastar patches in nothing. Silence it with `<!--suppress StreamlordMarkupInspection -->`
  in a partial that ends a template another file opens.
- `signal-property-renamed`: a property the DSL names, `dataBind(SearchSignals::query)`, whose
  class renames it for the codec with `@SerialName` or `@JsonProperty`.
- The element checks of markup reach the DSL: `indicator-without-action`, `indicator-shared`,
  `indicator-invalid-form`, `show-with-hidden` and `wrong-element`, for the calls in one element's
  block.
- A signal's text sent in a script, `executeScript("say('Hi $title')")` with `title` read from
  `readSignals()`, is the `unsafe-interpolation` warning. A value written as a plain name in a
  script, whose type the text cannot tell, is a hint.
- A `$name` in the `${ }` of a JavaScript template literal is the `kotlin-interpolation` error, and
  so are `dataBind("$query")` whatever `query` holds, unless it is a `const val` of text, and a Kotlin
  template in `dataIndicator`, `dataRef` and the key of `dataSignals`.
- `attributes["data-ignore"] = "true"` is `unexpected-value`.

**New**

- Replay in the Stream Inspector: **Back** and **Forward** show the signal store as it was after
  each event, **Live** the store now.
- Completion of the project's signals in a helper that takes a signal's name, `signal("|")`,
  `dataBind("|")`, `set("|", 1)` and the key of `dataSignals`; of ids and classes in a selector while
  its literal is still being typed; and in an action's `selector` option in markup.
- A signal named by a property, `dataBind(SearchSignals::query)` or
  `signal(QuestSignals::address then Address::city)`, is read as one named by a string.
- An expression joined from literals with `+` is read as the one string Kotlin makes of it, in
  `attributes["data-..."]` and an action's options too: each literal is checked where it stands,
  and gets completion, colours and go to definition. A literal on the line after the `+` is
  coloured too.
- A template is read by its file name whatever language another extension opens it in:
  `card.html.erb`, which VS Code opens as `ruby`, `card.erb`, `.blade.php`, `.html.twig`, `.cshtml`
  and every other name the check reads as a template. A template no extension gives a language,
  such as `.peb`, `.jte` or `.twig`, opens as plain text and gets diagnostics, completion and hover
  all the same. A plain `.rb` or `.php` file, and `card.js.erb`, are left to their language. Files
  ending in `.ftlx` and `.vtl` are templates too.
- `<!--suppress KotlinInterpolationInspection -->` in HTML and templates silences a finding, as in
  IntelliJ: the names of the inspections, or `ALL`, for the tag right after it, or before the first
  tag for the whole file.
- `fetch-event-type` offers each type Datastar dispatches as a fix where none is near the one
  written.

**Fixes**

- `dataBind("row$i")` in a loop is silent, as messages.md says: a loop through `0..2`, `0 until n`
  or `rows.indices` gives its variable an Int. It was a `kotlin-interpolation` error.
- A `+` chain handed to a helper with a comment after its last literal is checked; nothing in it
  was.
- The signals of a file no workspace folder holds are found wherever it lies, under a hidden or a
  `build` folder too, such as a checkout in `~/.worktrees/`: go to definition, find references and
  rename of them found nothing.
- A template engine's comment opener that is something else to that engine, such as `"@*"` in
  Razor's C# or `#*` in Velocity's `#[[ ]]#`, no longer hides the markup after it (#517). A comment
  of Twig, Jinja, Pebble, Nunjucks or Velocity in an attribute Datastar runs is no
  `expression-syntax` error, and a block of PHP that writes nothing is no `value-as-expression`.
- `increment("count")` and `decrement("count")` declare `count`, so the quick fix that writes them no
  longer leaves an `unknown-signal` behind.
- Markup is read where the browser puts each element: a tag the browser drops declares no signal,
  a tag cut off at the end of a patch, `<select>` as customizable select reads it, the copies a
  `<selectedcontent>` holds (#563), and the corners a comparison with parse5 found (#549, #550, #554 to #560).
  Closing a formatting element past thousands of others is no longer slow (#520).
- A call of one of the DSL's short helpers that Kotlin surely resolves to the file's own function
  of that name names no signal (#333); a member of an outer class is not in sight from a nested
  class that is not `inner` (#394); and `executeScript` reads a literal trimmed before it is
  formatted (#453).
- A helper's call in a Datastar expression, `"${statements(a, b)}"`, is read the same over several
  lines with a comma after its last argument, and where Ktor's routing `get` or `post` is imported.
- A keyed DSL call's key is read as its key, `dataAttr("xlink:href", HREF)`, and the expression after
  it is checked.
- Completion after a dollar offers only names a dollar reaches.
- A misspelt attribute with a key, `data-signal:count`, no longer hides `indicator-shared` on the
  rest of the page.
- No `signal-never-declared` for a signal that holds a nested one a page declares,
  `data-bind="address.city"`.
- The Stream Inspector says what happened when a request fails, in the same words as IntelliJ,
  where it gave Node's error codes; a refused connection is named as the URL writes it,
  `localhost:8080`. A quiet stream is no longer ended after five minutes: only the server or Stop
  ends a request once it is connected. A header the HTTP client writes itself is refused with a
  message, where some were dropped without a word, and a gzip, deflate or br body is decoded.
  Redirects follow fetch's rules, https to http included, and a loop, a 21st redirect or a
  Location that is no http or https URL fails with a message instead of showing the last 302. A
  saved request is named `GET /orders/{{id}}` for a variable in the path.

## 0.21.0

**HTML in Kotlin strings is no longer read**

Streamlord now reads markup written with the kotlinx.html DSL and in HTML and template files.
HTML written by hand in a Kotlin string still compiles, but the extension does not read it: no
messages, no fixes, and no signals found in it. A signal declared there is unknown to the rest of
the project, so declare it with the DSL or in a template.

- Gone with it: the messages `unescaped-interpolation`, `interpolate-template`,
  `interpolate-placeholders`, `trusted-outside-text`, `missing-id`, `unclosed`, `stray-close` and
  `top-level-text`, and the fixes that wrote `interpolate` or `Trusted`.
  `kotlin-interpolation` and `unsafe-interpolation` stay, for an expression in the DSL and a script sent with
  `executeScript`.
- HTML in Kotlin strings is no longer coloured.
- The markup of a literal handed to `patchElements` is not judged: no `event-refused` for SVG
  outside an `<svg>` there. A blank literal, `patchElements("")`, is still an error.
- The refactoring that rewrote a string to `interpolate { }`, and the snippets `patchElementsHtml`
  and `htmlFunction`. The Spring endpoint snippet writes its patch with the DSL.

**Fixes**

- A large HTML or template file is no longer slow to read where it has many `@get(` that never
  close, many Handlebars or Mustache blocks such as `{{#if x}}`, or thousands of elements left open:
  8,000 lines with a `@get(` took 1.3 to 2.4 s, now about 0.1 s (#505).
- A large HTML or template file with thousands of `<thead>` left open, end tags that close
  nothing, or indicators beside a request that sends a form, deep in elements or naming their form
  by id, is no longer slow to read (#509).
- The attributes after PHP's `<?= ?>`, or other server code with a `>` in it, in a tag are checked:
  `<div <?= $attrs ?> data-text="$a-b">` and `<div class=${a > b ? 'x' : ''} data-text="$a-b">`
  reported nothing (#505).
- A `<textarea>` or `<!--` in a template comment, `@* <textarea> *@`, or written by template output,
  `{{ "<!--" }}`, no longer hides the checks after it, and a template comment with a `>` in it, such as
  `<div @* a > b *@ data-text="$a-b">`, no longer ends the tag (#505).
- A class read without `@Serializable` is judged against the pages, where before it got the hint that
  signals are written at run time, when the only `data-signals` a template writes stands in raw text
  such as `<textarea>`, in a comment in a tag, `<div @* data-signals="{{ x }}" *@>`, or in a
  `{{!-- --}}` after a `}}` in it; after a `{#` or `{{!--` that never closes, it gets the hint (#513).
  A long page is read for this in time that grows with the page, not with its square.
- The attributes after a FreeMarker comment with a `>` in it, `<div <#-- a > b --> data-text="$a-b">`,
  are checked (#513).
- In a Razor, Blade, Go template, ERB, EJS or Velocity file, the markup in a comment of the engine's own,
  `@* <div data-shw="$a"></div> *@` or a `{{-- --}}` over several lines, is no longer checked (#515). A
  signal it reads is not reported as unknown, found or renamed, a `data-signals` in it no longer gives the
  hint that signals are written at run time, and a `data-ignore` in it no longer leaves the signals after
  it undeclared. A comment over several lines that holds a `<!--` or a `<textarea>` no longer hides the
  checks after it. In a file of no known engine, plain HTML or PHP among them, the markup is read as
  before, since the same opener may be other code there.
- `data-ignore` hides what the browser puts in its element, read as the browser builds the page and no
  longer as the tags are written (#411). `<table data-ignore><div data-signals:count="1">` declares
  `count`, since the browser puts the `<div>` before the table, and so do a `<p data-ignore>` that a
  `<form>` or a `<div>` closes, a `<form data-ignore>` in a table, and a `<b data-signals:count="1">` the
  browser opens again after a `</p>`. What `data-ignore` no longer hides is checked, as Datastar runs it.
  A file that holds `</html>`, `</head>` or `</body>` is read as a page and any other as a patch, as
  Datastar reads them; on a page a `</form>` closes the form alone.
- Completion, hover and parameter help give nothing in a comment of a Razor, Blade, Go template, ERB, EJS or
  Velocity file's own, `@* <div data-text="$co"></div> *@`, as the checks skip it (#517). Hover gives nothing
  in any template comment the checks skip, and keeps its answer in a template's own tags. Unknown signals,
  find usages and rename name an open file's engine as its checks do, by the language set for it first.
- `Int?` written into a Datastar expression gets no message (#497).
- kotlinx.html's `attributes["data-signals"] = "{...}"` declares its keys as signals (#495).
- `attributes["data-bind"] = "query"`, `attributes.put(...)` and a helper of your own,
  `attr("data-bind", "query")`, declare the signal they name. A read of it was warned of.
- A comment in a template's code, `${a /* note */}`, no longer hides what the value is (#501).
- Markup the author wrote, `val page = "<b>x</b>"`, read in a Datastar expression is the author's own
  text, as a literal without a tag is, and gets no message. It was warned of.
- The Stream Inspector shows a message with no data and no event name, such as the id `sendLatest`
  now sends after each render, as a dim line as it was written, `id: ...`, like a keep-alive
  comment. It was a numbered frame with an empty row. A comment of several lines is shown on as
  many lines.
- `data-signals:name` with no value, an empty one, `null` or `undefined` gets the warning
  `signal-null`: the client removes the signal and declares nothing. It had no message, or only
  "Empty Datastar expression."
- A document closed right after an edit no longer gets its messages back in the Problems panel.
- Renaming a folder in the explorer no longer makes the signals its files define unknown until
  the signals are indexed again.
- A file created, changed or deleted on disk while the workspace is being read is no longer missed.
- Go to definition, find references and rename hit the right characters on the first line of a
  file that starts with a byte order mark and is not open in an editor.
- A template that is markup only by its language mode no longer keeps the edits you closed it
  without saving.
- With `streamlord.diagnostics.enabled` off, the lightbulb no longer offers fixes for problems
  that are not shown, at places the text has moved on from.
- "Apply recommended colors" and "Remove recommended colors" no longer fail on an
  `editor.tokenColorCustomizations` that is not written as rules, and leave such entries of other
  themes as they are.
- Reading the workspace twice at once, as when the attribute prefix is typed in the settings, keeps
  the last read, whichever ends last. Renaming a folder onto another forgets what lay there.
- The Stream Inspector keeps the newest 500 lines of a stream, as the IntelliJ panel does, so a
  stream left open no longer fills the page without end.
- The Stream Inspector shows the signal store it holds when its panel is opened again.

## 0.20.0

- Streamlord 0.25.0's analysis: far fewer messages on code that is right, and new ones on scripts
  you send.

**Quieter**

- A value is what the file shows: `t.id` of `class T(val id: Long)`, the size of a list, your own
  words and numbers, `val id = "row-${row.id}"`, and `kind.name` of an enum the file declares.
- A value of a type the file does not show, `ticket.id`, is a hint, not a warning.
- A call of the file's own function declared to give Html is Html, a cast gives its type to an
  argument of `interpolate`, and a number marked `@Language("HTML")` is no markup.
- A component library's attributes, `<button ${button.toHtml()}>`, get no message.
- `@Suppress("KotlinInterpolationInspection")` silences a message where the text shows what it
  stands on: a declaration, a parameter, a statement on the lines below it, or `@file:Suppress`.

**New messages**

- Text from outside in a script you send, `executeScript("say('$name')")`, or formatted into one
  with `%s`, is an `unsafe-interpolation` warning.
- A Kotlin file in a package named `out`, `build`, `dist` or `target` is checked.

**Messages and completion**

- Messages say first what to do, then why, and are a third shorter.
- Completing an attribute in HTML in a Kotlin string writes its quotes as the string needs them.

## 0.19.0

- Streamlord 0.24.0's analysis: seven new warnings, two with a fix, the new refusals of
  `interpolate` shown before the code runs, signal checks that read Jackson classes, and every
  message linked to its own entry on the Editor messages page.

**Messages and fixes**

- Every message's link opens its entry on the Editor messages page of the documentation,
  `https://streamlord.sobernetics.no/messages/#unsafe-interpolation` for `unsafe-interpolation`,
  where it opened a page of Datastar's reference, Streamlord's strings page, or nothing.
  The code beside a message in the Problems panel is the link.
- `trusted-outside-text`, new: `Trusted(x)` around a `String` from outside, such as
  `name.uppercase()`, is a warning, or a hint where the call's body cannot be seen, with the fix
  "Drop Trusted around x".
- `repeated-attribute`, new: a Datastar attribute the element already has, with another value,
  which the browser drops.
- New from Datastar 1.0.5: `indicator-shared`, `indicator-invalid-form`, `show-with-hidden`,
  `unneeded-unsafe-eval` and `selector-without-transition`. `missing-nonce` also flags a `<meta>`
  policy that blocks every expression, and `missing-id` a `REPLACE` patch without a selector.
- A mark `interpolate` would lose is an error before the code runs: one handed to the placeholder
  form or held in a string, with the `+` taken away as its fix, and one of an outer block in an
  inner block, with the value marked in the inner block as its fix.
- `unknown-signal` and `signal-never-declared` say a signal may come from pages outside the project,
  and name the setting `streamlord.diagnostics.unknownSignals`. `signal-never-declared` is a hint,
  once a file, where the check cannot read every name a page may declare.
- No fix wraps a value in `Trusted(...)` any more: "Mark … as markup" is gone. A fix of markup in a
  Kotlin literal escapes the quotes it writes, and the fix that marks a value joined with `+` or in
  a list writes `+name`.

**Kotlin values in HTML**

- A mark is followed wherever Kotlin keeps it, through a `val`, `?:`, `let`, a list or
  `joinToString()`, and judged where it lands. `interpolate` and `Trusted` are read under an
  alias, and `${+row(name)}` of a function that gives markup as a `String` is a warning.
- Fewer wrong hints and warnings: none for the `.text` of a block that gives literals, an `Html`
  beside `?:` or a collection of `Html` such as a `HashSet<Html>`; a `?.` in a comment no longer
  keeps the rewrite fix from coming first.
- The extension says nothing where it gave a hint for a function of the file whose every result
  is markup or that is marked `@Language("HTML")`, a `val` set to an HTML literal, `setOf`,
  `sequenceOf` and `listOfNotNull`, and `"by " + author` where `author` is an `Html`.
- Kotlin is read as its parser reads it in many more shapes: annotations, type brackets,
  parameters, comments and line ends no longer hide what follows, and `@Language("HTML")` reaches
  as far as the Kotlin plugin injects it. Long or unfinished files no longer stop the analysis or
  slow it down.

**Signals**

- A class without `@Serializable` is read as Jackson writes it, where it turned the signal checks
  off for the whole project. An expression with template syntax in it, `$cuont + {{ x }}`, is read
  around that syntax.

**Highlighting**

- HTML in a Kotlin string is coloured where the analysis reads HTML: a literal of `interpolate { }`
  that writes a tag or marks a value, and the argument of `Trusted(...)` that writes a tag, also
  with its package written. Further into a block, a literal is coloured when it opens with a tag.
- A Kotlin literal's colours no longer run on into the code after it, such as after `"<svg "`. A
  template is read past a char, a comment and braces four deep, and one that never closes no
  longer slows the editor.

**Stream Inspector and files**

- The Stream Inspector fits a narrow panel and keeps the signal store in sight: the events and the
  store each scroll. It shows a data line's name as text, the code lens that first opens it fills
  in its own route, and "Open in Stream Inspector" is offered under a comment that ends in a full
  stop.
- A file on disk over 1 MB is left out of the workspace, as in IntelliJ, and a `.ftl` or `.jte`
  file's template engine is named by its name.

## 0.18.0

- A Kotlin value is written into an HTML string where it stands and marked with `+` in the block of
  `interpolate`, new in Streamlord 0.23.0: the extension reads the block, and its fix for a value in a
  string now marks the values, where it moved them out into arguments.

**Kotlin values in HTML**

- The extension reads the block of `interpolate`, written after the call or in its parentheses: a
  marked value is an error where `interpolate` will throw, and a value left unmarked gets "Mark …
  with +" as its fix.
- The rewrite of a string is now "Mark the values with + in interpolate { }", where it was "Build
  this string with interpolate(...)": the string stays as written, in the block, with each value
  marked where it stands. A margin or a constant with a per cent sign no longer stands in its way.
- The rewrite is not offered for a string that writes `this` or calls `toString()`, `let { }` and
  their like without a receiver, which in the block are the block's.
- The fix that marks values with `+` is the first one offered on a value, in a string and in a
  block.
- A value looked up in a name declared a map, `${m["key"]}`, may be null: the rewrite is offered
  and not preferred there, and the message says that `interpolate` writes nothing for null.
- The messages speak of marking: "mark it with + in interpolate { }" where they said "build the
  string with interpolate(...)", and "Marking the values is not offered here" where no rewrite is.

**Actions and options**

- The extension no longer calls a function called at once a function: `@get(function(){ return '/x' }())`
  and `{retry: function(){ return 'never' }()}` give what the function returns, and are not judged.
  Nor is what is read or called of a function, `function(){}.name` and `function(){}.bind(null)`.
- The extension judges a value in parentheses or after a spaced sign as the value it is, and warns of
  `@get((1))`, `@get(- 1)` and `{retry: ('nope')}` as of the same without them. The warning marks the
  value inside the parentheses.

**Expressions**

- The extension judges a value of `data-computed`, and the value of a signal filter attribute, in
  parentheses as what it holds, and warns of `(1)` and `{total: (1)}`.
- A value of `data-computed` that does not parse yet, `1 +` or an open string, gets its syntax error
  alone. That it is no function, that it changes a signal or calls an action, and that a
  `data-init` sends before its `data-indicator`, is said once the value parses.
- A value of `data-computed` that is complete where the rest is not, `{total: 1 // c, ...}` and
  `1 // c`, is now also said to be no function, beside the syntax error.
- The extension compares `evt.detail.type` with a string however the two are written: in parentheses,
  after a comment or read with `?.`, `case /* never */ ('nope')`, `switch ((evt.detail.type))` and
  `evt?.detail?.type === 'nope'`, the type is judged, where it was passed over. A string joined to
  something or chosen by a condition, `case 'a' + 'b'`, is no longer judged by its first part.
- `await /* why */ @post(...)` is an error on `await`, with why, as `await @post(...)` is. After a
  line break `await` is a name that ends its statement, and the error is the one of the next line.
- A filter pattern written as a string with flags is warned of after a comment or in parentheses too,
  `include /* all */ : '/a/i'`. In a filter attribute only the filter's own `include` and `exclude`
  are judged, not those of an object deeper in the value.
- While an expression is typed, these three checks now speak of what is written to its end and
  before the first syntax error, and no longer of what stands after it: a case is judged at its
  colon and the `filterSignals` of an action once its braces are closed, where both were judged a
  little earlier, and a syntax error early in a handler silences the type and pattern warnings after
  it until the handler parses again.

## 0.17.0

- The extension runs the same analysis as the IntelliJ plugin, compiled from Kotlin to JavaScript,
  in place of its TypeScript copy.
- It speaks Datastar 1.0.5 and judges an expression as the 1.0.5 client compiles it.
- It works in a `.kt` file with Streamlord alone, as it declares the Kotlin language itself. A file
  the analysis fails on gets a line in the Streamlord output channel and no longer stops the others.

**Attributes**

- A bare `data-*` name one edit from a Datastar attribute, `data-persits`, gets a hint and a fix
  where its value or form says Datastar was meant, as does `data-text-foo`. `data-no:click` warns.
- With the aliased prefix set, a plain `data-*` Datastar attribute with a key, a modifier or a
  Datastar value is a warning with a fix that writes the alias. `data-bind="text: $data.name"` is fine.
- A page is read with the prefix you set throughout, and a blank prefix is `data-`, as in IntelliJ.
  Under the default prefix `data-star-rating` is fine.
- Markup under `data-ignore`, or on an element with `data-ignore__self`, is not checked and its
  signals count as none; so does `dataIgnore()` in the DSL.
- `data-on:keyDown` gets a hint to write the event in lower case, where the fix wrote
  `key-down__case.camel`. `data-on:webkitAnimationEnd` gets `webkit-animation-end__case.camel`.
- New warnings: `data-indicator` after a `data-init` that sends a request (with a fix that moves it
  first), `data-computed` that changes a signal, and `data-attr:view-box` on an SVG element.
- `data-json-signals` and `data-on-signal-patch-filter` are held to `include` and `exclude`, and the
  filter without `data-on-signal-patch` on the element is a warning.
- `data-match-media`'s value is a media query, and a value of only spaces is an empty expression.

**Modifiers and actions**

- Modifier arguments are judged as the client reads them, `__threshold.0.5` reads 0 with a fix, and
  the modifier lambda of a DSL call is checked for what the DSL refuses as it renders.
- Every action is checked for its arguments, the Pro actions `@clipboard`, `@fit` and `@intl` by the
  kinds the reference declares, and a backend action's options as the client reads them.
- An option of the wrong kind says what Datastar does with it, `@intl` and the `datastar-fetch`
  types are offered and checked, and `@gett` is offered `@get`.
- A Kotlin template or a `%s` in an action call no longer turns off the checks of the rest.
- The expressions of the DSL's `...Expr` helpers and options are checked, completed, hovered and
  coloured as `dataText`'s is. `responseOverrides` is no longer offered.

**Expressions, signals and SSE**

- An expression that stops short, `$count +` or `@post('/x'`, holds an `Unexpected end of input`,
  as in IntelliJ. `evt.type` outside `data-on`, `$$count` and `await @post(...)` are reported.
- A signal the server reads that no page declares is a warning, `signal-never-declared`, which
  `streamlord.diagnostics.unknownSignals` turns on and off with the unknown-signal warning.
- The keys of an object a signal is given are signals, `$tick++` defines its signal, and
  `"<p $name=\"x\">"` defines none. Completion after `$` offers only defined signals.
- The signals of `.tmpl`, `.gotmpl` and `.gohtml` files are found, and so are those of a file
  outside the workspace folders when it is opened, so navigation and rename work from it.
- The extension flags a literal argument of an SSE call or an answer that core refuses, in core's
  words, and no longer flags `doc.removeElements("")` on a `doc: Document`.
- A line of many Datastar attributes is read in time that grows with its length, where it grew
  with its square.

**Kotlin values in HTML**

- The rewrite to `interpolate(...)` is titled "Build this string with interpolate(...)" and is a
  refactoring anywhere in a string with a value to escape.
- It is offered for `.trimIndent()`, `.trimMargin()`, `$$"..."` and `+` chains, not first for a
  value that may be null, and not where it would change the page.
- A value that blocks the rewrite is named in the other values' messages; a constant of yours stays
  a template and blocks nothing. A number or a boolean, nullable or not, in a script is no warning.
- A comparison, arithmetic of declared numbers and an enum's `name` are read as IntelliJ reads them.
- A list handed to `interpolate` is one value, with a hint and a fix for `listOf(...)`. A value in
  `data-match-media` is a warning. The warnings link to [Strings](https://streamlord.sobernetics.no/strings/).

**Completion and hover**

- `data-on` is written `data-on:key=""` with `key` selected. A completion replaces the rest of the
  word as the insert mode setting says. An option shows its default after its name.
- Option values, modifier values and the defined signals of `data-bind` are completed, and hover
  documents each action parameter, modifier, `el`, `evt`, signal and the DSL's `...Expr` helpers.
- The key of `attributes["data-..."]` is completed and hovered, and `data-text` no longer shows two
  hovers.

**Colours**

- Datastar is coloured in Handlebars, jte, Mustache, FreeMarker, Velocity, Twig, PHP and Razor, on
  SVG and MathML elements, and in an unquoted value. The `streamlord.languages` default names
  FreeMarker `freemarker`, where it said `ftl`, so `.ftl` files get diagnostics, completion and hover.
- `{{ user.name }}`, `{% if %}` and `${...}` in a value in an HTML file, and Thymeleaf's `th:attr`,
  are the engine's and get no Datastar colour. FreeMarker's `<#if>` and PHP's `<?= ?>` are no error,
  and in Razor `@@post(...)` reads as `@post(...)`.
- In Kotlin, DSL expressions passed by name, on the next line or after a receiver, HTML under
  `@Language("HTML")`, in `interpolate(...)` and in a `trimMargin` string, and `ScriptResponse`'s
  JavaScript are coloured. `$name` in an ordinary Kotlin string is Kotlin's template.
- An unclosed quote or `/*` colours its value alone, and `"<div class=\"btn\">"` is a string.
- Every part of an expression and attribute name is coloured with keys your theme colours, and the
  recommended colours, still opt in, follow the theme's kind.

**Inspector**

- The signals of a request are judged with the SDK's reader, so ones nested deeper than 64 or with
  a number of more than 1000 digits are refused, as in IntelliJ, in the same words.
- A signal patch nested more than 1000 levels deep, or with a number of more than 1000 digits,
  leaves the store as it was and says why, where nothing was said.
- The Open in Stream Inspector lens no longer stands on a DSL action handed to an attribute, and a
  Ktor `sse("/feed") { }` route gets one.

## 0.16.0

- An attribute on a line of its own, in a tag opened on a line above, gets its completions: the
  events after `data-on:`, the modifiers after `__` and their values, and in a Kotlin string the
  attribute names as well. Completion read only the caret's line, so it found no tag there and
  offered nothing. The tag is now read as the browser reads the markup, so the text of a
  `<script>`, `<style>`, `<textarea>` or `<title>`, a comment and a quoted value hold no tag.
- A `<` in the Kotlin code before an HTML string no longer makes the string read as inside a tag.
- The Stream Inspector reads `.streamlord/inspector.json` as an open editor has it, saved or not,
  as it reads `env.json`, and the Request list follows it as you type. **Save** and **Delete**
  change the open editor's text as one edit that can be undone, where they wrote the file
  underneath it and what was typed and not saved was lost. A requests file at a path the settings
  name outside `.streamlord/` is followed as well, however the path is written.
- **Save** and **Delete** change only the one entry and leave the rest of the requests file byte
  for byte, where they wrote it anew and dropped an entry without a `url`, members of your own
  such as a `"note"`, and the object form of `signals` and `headers`. Nothing is written when a
  request is saved as it was read.
- A requests file whose root is a list, whose `requests` is no list or whose `version` is not 1 is
  said to be no requests file and left alone, where the next save wrote over it. An empty file is
  a file without requests.
- The inspector says under the Request list what it does not read: an entry without a `name` or a
  `url`, and a second entry of a name, which a save of that name used to delete. It says there as
  well when the setting for the requests file names a path it refuses. The setting no longer takes
  `.streamlord/env.json`, a path with a backslash or one that ends in `/`.
- A header value in `inspector.json` that is an object or a list is read as it is written, less
  its white space, so both editors send the same header.
- The status says "error" only for an error that keeps the request from being sent or ends it,
  and its tooltip names that request's URL. A failed Save, Delete, Edit variables, Use baseUrl,
  Copy as curl or signal patch while a stream was open set it to "error" though the stream went
  on. A request that was stopped, or followed by another, no longer sets the status or shows an
  error when its close or its error comes late.
- The URL shown under the URL field is the one that is sent, with its params encoded.
- **Save** and **Delete** stay where they are when "modified" appears beside them. They moved to
  the left, so a click where Save stood hit Delete.
- An editor that does not take a change from Save, Delete, Edit variables or Use baseUrl says so,
  where the change was reported done.
- A `method` in `inspector.json` that is not text is GET, as in IntelliJ, where `["post"]` was
  POST. A header value that is a number is read as written, `1.0` and `1e2`, where it was `1` and
  `100` and a number past 2^53 was rounded. A header named like a number, such as `10`, stays
  where it is written, where it came first.
- A Stop or a second Connect while a request is still being prepared keeps it from being sent,
  where it was sent anyway.
- A requests file that could not be read is no longer taken for a missing one, which a save
  wrote a new file over, and two saves at once no longer write over what the other read.

## 0.15.0

- The messages and fixes for `interpolate` call a `%s` a placeholder. The error for a `%s` count
  that does not match the values is `interpolate-placeholders`, where it was `interpolate-holes`,
  so anything that names the old code needs the new one.
- A type of your own, or of another library, named `Html` or `Trusted` is no longer taken for
  Streamlord's markup. Where a value of it is joined into HTML, handed to `interpolate(...)` or
  joined with `joinToString`, you get the warnings a value of any type the extension does not know
  gets, where before it got none, and a `Trusted(...)` of another package is not let into a
  `<script>`. That holds for `com.acme.Html` written out, and where the file takes the bare name
  from elsewhere: `import com.acme.Html`, `import com.acme.Markup as Html`, or an `Html` it declares
  itself. A star import of another package leaves the name Streamlord's, since the extension cannot
  tell whether the package has one.
- Streamlord's own `Html` and `Trusted` imported under another name,
  `import io.github.markusaugust.streamlord.core.domain.Html as Page`, are markup: a value declared
  `Page` or `List<Page>`, a call to `T(x)` for a `Trusted` imported as `T`, and a `val` set to one
  are no longer asked for `interpolate(...)`. A name in backticks is the same name, in the import,
  the type or the call.
- A value declared `List<Html?>` or `List<out Html>` is markup when joined with `joinToString`, as
  an `Html?` on its own is.
- A comment after a value handed to `interpolate(...)`, `Trusted(x) /* id */`, is no longer read
  as part of the value, so a `Trusted` there is let into a `<script>`.
- An `interpolate` imported from another package, or declared in the file, is no longer checked as
  Streamlord's, so its format no longer gets errors about placeholders it may not have.
- A string literal that opens with a tag a template names, `"<$tag>x</$tag>"`, is markup, as it is
  in IntelliJ, and is no longer asked for `interpolate(...)`. The template in the tag name is still
  judged on its own.
- Literals joined with `+` whose text opens with a doctype, `"\n" + "<!doctype html>..."`, are
  checked as HTML. A vertical tab or a no-break space before the first `<` no longer makes a
  literal markup.
- Inside a `<textarea>` or a `<title>`, where the browser reads `<i data-text="1 +">` as text,
  completion, hover and signature help no longer treat it as a Datastar expression. Inside an
  `<svg>` the expression is still read.
- In an HTML string in Kotlin, a template comment such as `{# #}`, `<#-- -->`, `<%-- --%>` or
  `{{! }}` no longer hides the `data-*` attributes in it from the checks, since the browser reads
  the tags in it as tags. In template and HTML files the checks still skip them, as the template
  engine removes them, and completion, hover and signature help skip them now too.
- Completion, hover and signature help read markup as the checks do, the browser's way, where they
  read some nestings otherwise: an `<svg>` right inside a MathML `annotation-xml` is an svg, and an
  end tag such as `</foreignObject>` closes nothing when a `<div>` stands between it and its
  element.
- In an HTML string in Kotlin, completion, hover and signature help find the expression in a tag
  whose name is a template, `"<$tag data-text=\"...\">"`, as the checks did.

## 0.14.0

- A helper called on a receiver, `headers.set("Cache-Control", "no-cache")` or
  `map.set("count", 1)`, defines no signal any more.
- kotlinx.html's own form, `attributes["data-on:click__debounce.500ms"] = "@post('/save')"`, is
  coloured in every file: the name, its key and modifiers in the key, and the expression in the
  value of an attribute that takes one, where the literal is the whole statement, as the checks
  read it. Only the catalog's attributes: the page's own `data-color`, or a typo such as
  `data-onn`, is left as it is.
- In an HTML file and in an HTML string in Kotlin, only the catalog's attributes are coloured as
  Datastar, in any case, as the browser reads a name. The page's own `data-color` or
  `data-variant`, or a typo such as `data-onn`, keeps the colour HTML gives an attribute, and its
  value is not coloured as an expression. Of the catalog's attributes, only one that takes an
  expression has its value coloured as one: `data-bind="user.name"` keeps a plain string.
- A Datastar attribute's value in single quotes, `data-signals='{"open": false}'`, and one in
  escaped quotes in a plain Kotlin string, `"<div data-show=\"\$open\">"`, are coloured as the
  double-quoted value is. Neither the name nor the value was coloured as Datastar.
- A raw string handed to a DSL call, such as `dataText("""$x""")`, is left to Kotlin's grammar.
  Its quotes were paired wrongly, and with fwcd's Kotlin grammar the lines after it were coloured
  as a string.
- The extension reads from a Kotlin file's imports whether it can call streamlord-html. The DSL's
  functions are top-level functions of that module, which a file can call only through an import,
  so in a file without one a call named as the DSL's, `dataOnClick` or `signal`, is somebody
  else's: its string gets no Datastar diagnostics, completion, hover or signature help, reads no
  signal, and hover leaves the Kotlin helpers out. A signal it declares, as in
  `dataSignals("count" to 0)`, still counts: a helper of your own by that name writes the same
  attribute. The short helpers (`set`, `setExpr`, `toggle`, `signal`, `increment`, `decrement`
  and `not`) are somebody else's there, since other APIs use those names: they define no signal,
  and completion offers no name from them. Until you write the import, a DSL
  call's string is not checked either, so the `$count` trap shows once the import is there. A
  file that imports the official Datastar SDK and nothing of Streamlord has no Streamlord call:
  its HTML is checked as any HTML string, and no fix or message sends you to `interpolate` or
  `Trusted`. An HTML string and kotlinx.html's `attributes["data-..."] =` are Datastar in every
  file. Whether a project has streamlord-core at all a file's text cannot tell, since a parent
  pom or a published catalog names it out of sight, so elsewhere the extension takes core for
  there, as before. The colours follow the same import: a DSL-named call's string is coloured as
  Datastar from the DSL's import, or its own package line, to the end of the file, and nowhere
  else. An import in a comment or a raw string counts for neither. With the Kotlin grammars of
  JetBrains' extension and of fwcd's, Kotlin's own colours are as before. Where the Kotlin
  language server's semantic highlighting paints a string, it is painted over either way.
- A fix that writes a DSL helper, such as `increment("count")`, adds its import when the file does
  not have it. In the kotlinx.html form, `attributes["data-on:click"] = "$count++"`, a helper is
  offered only in a file that imports from streamlord-html. In that form and at a DSL call alike,
  none is offered when an import from elsewhere, such as Hamcrest's `not`, takes its name.
- `attributes["data-bind"] = "$count"`, and `data-indicator` and `data-ref`, get one fix,
  `count`: these attributes take a signal's name. A constant there is the name, and no issue.
- An import a fix adds goes after a `#!` line, `@file:` annotations and a licence comment, in the
  file's own line break, and an `import` line in a raw string is not taken for one.
- Completion, signature help and hover on the keys of an action's options work in the value of
  kotlinx.html's own form, `attributes["data-on:click"] = "@post('/save')"`, as in the string of a
  DSL call.
- HTML handed to a Streamlord call that does not read it, as in `patchElements(header,
  "<p>$name</p>")`, is checked as any HTML string.

## 0.13.0

- Go to a signal, find where it is used, rename it. Go to Definition (F12, or ⌘+click on macOS and
  Ctrl+click elsewhere) on `$count` goes to every place the workspace defines it: a `data-signals`
  on the page, a `patchSignals` in a handler, a property of a signals class. In `$user.name.length`
  each part is its own signal, `user` and then `user.name` where the workspace defines it. Find All
  References (⇧F12) lists those places and every expression that reads the signal, in markup and
  Kotlin strings. Rename Symbol (F2) rewrites them all, each as its place needs: renaming
  `itemCount` to `basketCount` writes the key `data-signals:basket-count`. A place that cannot hold
  the new name stops the rename with a message before anything is written: a key whose `__case`
  gives no spelling of it back, a key of an object asked to move under another object, a property
  of a signals class, which Kotlin's rename renames, or a name with `$`, `-` or a letter beyond
  ASCII. A signal whose name holds a hyphen is not renamed, since its reads are not found.
- The places are kept from the first search on, so a search reads no file again until it changes.

## 0.12.0

- Help inside a Datastar expression. In the options object of a backend action,
  `@get('/x', {|})`, completion offers the options not yet written, and hover says what each does in
  Datastar 1.0.4. `retry` is the one worth reading: a request that fails on the network is retried
  whatever it says. Signature help (⇧⌘Space on macOS, Ctrl+Shift+Space elsewhere) shows an action's
  parameters with the one the caret is on, and opens on typing `(` or `,`.
- After `data-on:` come Datastar's own events, `datastar-fetch` and `datastar-signal-patch`, then
  the DOM's, with their pages on MDN, in any file.
- Completion works in a value over several lines, such as a `data-signals` object, and in single
  quotes, where it offered nothing. In a Kotlin string a signal written `\$` completes too and
  keeps its backslash.
- An empty `data-nonce` on `<html>` is an error, `missing-nonce`: Datastar throws `NonceRequired`
  and does not start. One that is no base64 value is a warning, `invalid-nonce`, since a browser
  ignores it in the policy. A value a template fills in says nothing. `dataNonce` of such a literal
  is an error either way, since it throws as the page renders.
- The `data-nonce` and `data-preserve-attr` snippets ask for a value, not an expression.

## 0.11.0

- Every Kotlin value written into an HTML string is judged by where it lands, as `interpolate`
  judges it at run time and with core's own reading of the markup: `$name`, `${...}`, a value
  joined with `+`, a literal inside a template and the values in a `$$` literal, where only `$name`
  was looked at before, and that with the same hint, "make sure it is escaped", wherever it stood.
  `unescaped-interpolation` is a value where escaping saves it, in element text, a quoted attribute
  or a URL whose literal start settles the scheme: a hint, a warning for a `String` and for markup
  outside element text, with a fix that rewrites the literal as `interpolate(...)` and adds its
  import (as `interpolate(...).text` where the literal was a `String`). `unsafe-interpolation` is
  a value where escaping cannot help: the start of a URL, `style`, a `data-*` expression, signal
  path or filter, a script, an event handler or `srcdoc`, a warning, at the start of a URL with
  the fix to build it with `interpolate(...)`, which refuses a URL that runs; a value without
  quotes, a warning (a hint for a number or a boolean) with a fix that quotes it; a tag or
  attribute name, a hint, a warning for a `String` or markup; an end tag, which takes no
  attributes, the same. A `+` chain handed straight to a DSL expression call is judged as one in
  an HTML string is. A constant, a qualified one such as `Routes.SAVE` among them, a literal,
  `${"$"}`, an enum entry, an `if` or a `when` between literals, and markup built in the template
  in element text say nothing.
- A value in a URL the browser loads code from, `src` of a script, an iframe or an embed, `href`
  of a base or a link, `data` of an object, is a warning unless the literal before it already fixes the
  host (`/js/`, or a whole origin such as `https://cdn.example.com/`), and an error in a call to
  `interpolate` where the value is known, since `interpolate` refuses it. A `Trusted("...")` before
  the value counts with its text, as `interpolate` reads it: `Trusted("https://cdn.example.com/")`
  fixes the host for the value after it, and `Trusted("")` fixes nothing, so the value after it is
  named, an error where it is known.
- A name declared `Trusted` or set to `Trusted(...)` is a `Trusted`: `interpolate` lets it in
  anywhere, and a Kotlin template writes it as markup. `u.toLong()`, and `toInt()`, `toDouble()`,
  `toFloat()`, `toShort()` or `toByte()` on a whole value, is a number, so the `toLong()` fix no
  longer leaves a warning behind. A change to a declared `String`, `query.trim()`, `take`,
  `replace`, `lowercase`, `ifBlank { "none" }` and the like, is a `String`, a warning where
  `query` is one rather than a hint.
- A literal `Trusted("...")`, or a `val` set to one, is read as the markup it writes, in a call to
  `interpolate` and in an HTML string alike, and the values after it are judged where they really
  land: `interpolate("<button %s=\"%s\">", Trusted("data-on:click"), q)` is an error for a `String`
  `q`, in a Datastar expression, and `<%s>%s</%s>` with `Trusted("script")` one in code. A
  `Trusted` whose text is not known, `Trusted(tag)`, leaves the values after it at most a warning.
- A call to one of Streamlord's expression helpers is your own only when every argument is: a
  literal, a constant, a declared number or boolean, or another such helper call.
  `${signal("count")}` says nothing; `${signal(query)}` writes the request's text into a Datastar
  expression, where it runs, and is judged as the `String` it returns.
- A `String` in element text, which may be text from outside or markup you built, gets two fixes
  and neither first: the `interpolate(...)` rewrite, which escapes it, and "Mark … as markup",
  which wraps it in `Trusted(...)` and adds the import. The message says to declare markup `Html`
  or wrap it.
- A call to `interpolate` is judged as it will run. A `%s` count that does not match the values is
  the error `interpolate-holes`, since the call throws. A `%s` whose value `interpolate` will refuse
  where it lands is `unsafe-interpolation`, an error where the value is known to be refused (a
  `String` in a `data-*` expression, a `Boolean` in `style`) and a warning where it is not. A Kotlin
  template written into the format is `interpolate-template`, a warning, since Kotlin fills it in
  before `interpolate` sees it, with a fix that makes it a `%s` placeholder and passes its value in
  its place. That goes for an `Html` or a `Trusted` in element text too: Kotlin writes its text into
  the format, where a `%s` in it is a placeholder and a `%%` a per cent sign, and the fix makes it a
  `%s` placeholder, where `interpolate` writes it as it is. A `%s` in element text given markup held
  as a `String`, `h.text`, `elements { }`, a `joinToString` over markup or over a collection
  declared one of `Html` or `Trusted`, or a `val` set to any of these, is `interpolate-template`
  too, a warning, since `interpolate` escapes it and its tags are printed as text; a literal is text
  you chose to have escaped and says nothing. The format is read as HTML, so a `%s` in it is a
  placeholder and not text. An unsigned number, a `UInt` or a `3u`, is no `kotlin.Number`, which
  `interpolate` refuses where only a number is let in: in a `%s` placeholder in a `data-*`
  expression or `style` it is an error, with a `toLong()` fix, and where a Kotlin template writes
  one there, a hint.
- The `interpolate(...)` rewrite is offered only where it keeps the page as it was: not for a value
  that may be null, which a template writes as `null` and `interpolate` as nothing, nor for a
  `Trusted` outside element text, nor for a value in element text that may be markup, which
  `interpolate` would escape, nor for a value that is a `List`, which a template writes as
  `[a, b]`. The rewrite doubles each per cent sign the literal writes.
- A workspace index of `const val`s: a constant declared in another file is your own, where the file
  does not declare something else of its name. A private constant is left out, since no other file
  can see it, and so is a name that some file declares as a `val` or `var` other files can see, a
  getter for one: `$title` is no longer silent everywhere because one file has a
  `private const val title` and another a `val title get() = ...` that reads the request. Names are
  resolved by their scope (lambda and loop parameters, local functions, destructuring and
  constructor properties), and a value is markup only when the whole of it is: an HTML literal or a
  `+` chain that opens with one, `interpolate(...)`, `Trusted(...)`, a value declared `Html` or
  `@Language("HTML")`, kotlinx.html output, a `joinToString` over markup, or an `if`, a `when` or an
  `?:` whose every result is markup or a literal.
- The workspace index reads the files `analyzeProject` reads: it leaves out every hidden folder, such as `.idea` or a worktree under `.claude`, as well as `build`, `node_modules`, `dist`, `out` and `target`, also for a file changed on disk or opened from one.
- In a `data-*` expression of an HTML string, `$count` where `count` is a number or a boolean is a
  hint that asks only whether the signal was meant, since the value is safe written in; it was a
  warning. `kotlin-interpolation` no longer calls a `String` fine there as a server value: only a
  number or a boolean is.
- A template inside a JavaScript string of a Datastar expression, `@post('/x/$id')`, is the warning
  `unsafe-interpolation`: Datastar runs that string as code. It was a hint that called it safe text.
- No more `<p> has no id` inside `<$tag ...>`, whose template is a tag name, and no text fragments
  in the margin of a `trimMargin` literal. A literal that opens with a template tag, `"<$tag>…"`,
  is read as HTML. `<$name` is a tag start only when a space, `>` or `/` follows the template, so
  `Regex("<$tag\\b")` and `indexOf("<$tag")` are not read as HTML.
- A duration modifier the client reads by its number is a warning that says what it reads, with
  the fix to write it out: `__debounce.5x` waits 5 ms, since `tagToMs` falls back to `parseFloat`,
  and `__delay.0x1fms` 31 ms. It was an error that said a duration was missing. A tag that is no
  number at all, such as `__debounce.soon`, is still that error.
- The markup checks read HTML as the browser does: the content of `xmp`, `iframe`, `noembed`,
  `noframes` and `plaintext` is text, a `noscript` holds elements, as the client parses a patch
  with scripting off, a raw-text element written `<iframe/>` is still
  open, and only its whole end tag closes it, outside svg and math but again inside their HTML
  integration points, such as a `foreignObject`; only HTML's own white space ends an attribute
  name, so a no-break space is part of one; a numeric reference is read whatever its number of
  digits, one to NUL or past U+10FFFF is U+FFFD, and one from 128 to 159 is the windows-1252
  character the browser reads. Where an svg or a math begins and ends follows the browser's tree
  builder for the open elements: an `svg` inside a `math` is a MathML element, so its `desc` holds
  no HTML, unless it opens right in an `annotation-xml`; `mglyph` and `malignmark` right inside a
  MathML text element stay MathML; `<p>`, `<b>`, `<div>` and the other breakout tags, a `<font>`
  with a color, face or size, `</p>` and `</br>`, and the end tag of an HTML element open around
  them close the svg or math, so a `style` after them is HTML's raw text; an end tag inside an
  integration point does not reach past a `div` open in it; and inside an svg or a math a
  `<![CDATA[` section ends only at `]]>`. A tag name runs on past `_` and `.`, so `<style_x>` is no
  style.
- A comment ends where the browser ends it: `<!-->` and `<!--->` are whole comments, and `--!>`
  closes one as `-->` does. The checks used to go quiet until the next `-->`.
- An empty modifier argument is read as the client reads it. After the value it is nothing:
  `__threshold.50.` and `__once.` are fine, and `__case.` has no value. As the first argument it
  is the value: `__debounce.` needs a duration, and the fix takes the place of the dot, while
  `__debounce..500ms` and `__threshold..50` are errors with the fix that drops the empty one,
  offered only when what is left holds up: `__debounce..leading` still lacks a duration.
  `__threshold` is read as the client's `Number` reads it, so `1e1` is 10, no value is 0 with a
  warning, and a value outside 0 to 100 is a warning that the client clamps it. With `__half` or
  `__full` it is a warning that the client never reads it.
- The request inspector puts the `datastar` parameter where the first one stands, also one written
  without a value or percent-encoded, as the client's `URLSearchParams.set` does, and sends and copies as curl a method
  written in lower case as the client does.
- A key the DSL refuses at runtime, one holding `__` or one ending in `_` before any modifier the call
  adds (its `__case`, `ifMissing`, `session` or the modifiers of its lambda), is the error
  `key-refused`, where the hint used to say what it writes on the wire: `dataClass("isOpen_", …)`,
  `dataSignals("foo_", "1", ifMissing = true)` and `dataSignals("fooBar__x", …)` throw. So does a
  `__` in the name of `dataBind`, `dataRef` or `dataIndicator`, and any key with whitespace, a quote
  or a character that ends an attribute. A signal name no `$` reaches, such as `a:b`, `über` or
  `constructor`, is `key-refused` too, in a key, a pair or the name of those three.
- `patch` in an expression of an attribute that does not hand it over is the warning `scope-name`:
  only `data-on-signal-patch` declares `patch`, so `data-text="patch.a"` throws a ReferenceError.
- A pair written `"selected" to null` in `dataSignals` is the warning `signal-null`: Datastar's
  client holds no null, so the pair declares nothing, and an expression that reads the signal
  gets `""`.
- A capital in the key of `dataAttr` or `dataAnimate` is the error `attribute-name-case`, with the
  kebab-case fix, since Streamlord 0.16 refuses it at runtime: the browser lowercases an
  attribute name, so `dataAttr("viewBox", …)` could only set `view-box`. The message names the
  object form, `dataAttr("{viewBox: …}")`, for an attribute that really has capitals.

## 0.10.0

- A hyphen in a signal name written in a DSL call is the error `signal-name-hyphen`, with the
  camelCase fix, since Streamlord 0.15 refuses such a name at runtime: `dataSignals("foo-bar", …)`,
  `dataBind("form.first-name")`, a pair's key, `removeSignals("a-b")`. In `signal`, `set` and the
  other expression helpers a name is read as Datastar's client reads it: a quoted key is text,
  `signal("form['first-name']")`, while `signal("items[\$i-1]")` reads the signal `i-1` and gets
  the advice to write the subtraction in the expression, without a fix. The second argument of
  `dataSignals` is read as the compiler reads it, so the object form, `dataSignals("{...}", true)`,
  is left alone.
- A misspelt name in `signal`, `increment`, `decrement` or `not` gets the same warning and fix as
  `$cuont` in an expression. These calls used to count as declarations.
- `dataSignals(codec.toJsonValue(Form()))` declares the properties of a `@Serializable` class named
  there, for the unknown-signal check. For a class the analysis cannot read, every name
  counts as declared.
- The keys inside a pair's value, `"user" to mapOf("name" to "")`, are no longer counted as
  top-level signals.
- The fix for a hyphenated reference follows the client: for `$a-b-1` the key `a-b-1` declares
  `aB-1`, not `aB1`. The key-case hint for an event or class such as `dataOn("fooBar-baz", …)` says
  that no key gives the name back, where it offered one that did not.
- A signal object under `constructor` or another name every object has is flagged: the client holds
  it, and the next request writes it into the built-in one.
- The grammar marks `$123` and `$foo-bar` as one signal each, as the client reads them.
- Completion, hover and the checks know the object form of Pro's `data-animate`,
  `data-animate="{width: $w + 'px'}"`, and its modifiers `duration`, `delay`, `ease`, `loop` and
  `pingpong`, and the `delay`, `debounce` and `viewtransition` modifiers of `data-on-raf` and
  `data-on-resize`. A `data-animate` without a key is no longer flagged, and its snippet inserts
  the object form; type `data-animate:` for the keyed one.

## 0.9.1

- Security: the extension no longer hangs on a line such as `<a != != … '`. Finding the attribute
  name being typed took time exponential in the line's length (CodeQL `js/redos`), so 400
  characters before the cursor could keep the extension host busy for minutes. The tag is now
  read in one pass; completion offers the same names it did.

## 0.9.0

- Expressions are judged as Datastar's client compiles them. Every `$name.path` is rewritten
  first, so a signal used as a parameter, `$items.map($i => $i.name)`, is the syntax error it is
  in the browser; a `;` inside a block or a `//` comment at the end of `data-text`, `data-show`
  and the other attributes whose value is returned is an error; so is `await` at the top level.
  `&dollar;` and the other references for ASCII punctuation are read as the browser reads them.
- Six new checks, each tested against the 1.0.4 client: `literal-rewritten`, a `$name` in a
  regular expression or in a template literal that also holds a `${...}`, which the client
  rewrites; `signal-not-read`, a `'` in a comment, a regular expression or a template that makes
  the client leave a later `$b` alone, and `$år`, since only ASCII follows a `$`; `signal-name`,
  a name the client cannot hold or no `$name` reaches, such as `__proto__`, `constructor.x` or
  `data-bind="$user"`, with the bracket form `$['my key']` named where one reaches it;
  `filter-pattern`, a filter written as a string with flags, `'/^user/i'`, with the literal
  `/^user/i` as the fix; `computed-value`, a value of `data-computed` that cannot be a function;
  and `statement-split`, a `;` inside brackets in a value that is read.
- The pre-1.0 syntax, `data-on-click`, `data-on-load` and `data-bind-value`, which 1.0 ignores,
  is flagged with the 1.0 form as the fix. `data-on:click.prevent` is an error: the client
  listens for an event named `click.prevent`, and the expression never runs on a click.
- Modifiers are judged by what the client does with them. An unknown modifier, an argument on a
  modifier that takes none (`__prevent.foo`) and an unknown flag (`__debounce.150ms.foo`) are
  warnings that Datastar ignores them, and on `data-on` the warning names the event the
  expression really listens for. `__debounce.1.5s`, which the client reads as 1 ms, is an error
  with `__debounce.1500ms` as the fix, and a duration after a flag gets one message with the
  reordered modifier as the fix.
- An attribute with an empty key, such as `data-indicator:`, gets one warning that it does
  nothing, with a fix that drops the colon where the attribute then runs.
- A `data-indicator` with both a key and a value, or with neither, gets only the error Datastar
  raises, and no longer the warning that the indicator tracks no request as well.
- Fewer false findings: `$id` inside a JavaScript string, `@post('/x/$id')`, is a hint about the
  server value it is; a `$my-value` the page declares with `__case.kebab`, or as `{'my-key': 1}`,
  is no longer called unknown, and its fix no longer breaks the page; a key with template syntax
  in it, `data-on:${evt}` or `attributes["data-on:$evt"]`, waits for the rendered page;
  `data-on-signal-patch:filter` is accepted; and `dataSignals("foo-bar", "1")` declares
  `$fooBar`, as the DSL writes it. A signal inside a regular expression is no longer read.
- Stream Inspector: it asks and reads as Datastar's client does. It sends the client's `Accept`,
  in the request and in the curl line; reads a 200 that is not HTML, JSON or JavaScript as a
  stream; shows any other response, any status but 200 among them, read up to 1 MiB; and shows
  a closing comment, a message with only a `retry`, and an explicit `event: message`. A `retry`
  too large for a 32-bit int shows as none, where the previous one was kept.
- Stream Inspector: the signal store is kept as the client keeps it, by the same rules as the
  server SDK's, so a `length` key turns into a number as in the browser and a string patch is
  split by UTF-16 unit. A patch the client fails on partway shows the keys it kept before the
  failing one, with the reason beside it, and says that the bindings on the page then stop
  redrawing until it is reloaded. A `__proto__` in a patch is refused, and the inspector says why.
- Stream Inspector: your headers replace the client's own, `Content-Type` included, where yours
  was overridden. Copy as curl writes the body with `--data-raw`, so signals that start with `@`
  are no longer read from a file. Signals written as an object in `inspector.json` are sent as
  written, where a number past 2^53 was rounded. A requests file that is not JSON is not saved
  over; a byte order mark no longer hides what `inspector.json` or `env.json` holds; and a
  requests-file path that leaves the workspace falls back to the default.
- "Open Stream Inspector with route" is gone from the command palette, where it failed without a
  route. "Apply recommended colors" reads your user settings alone, so a workspace's token rules
  are no longer copied into them.
- The package carries acorn's licence in `ThirdPartyNotices.txt`.

## 0.8.0

- A `data-indicator` on an element that sends no request is a warning: the indicator only turns on
  for requests its own element sends, so one on a wrapper or a sibling never does.
- Quick fixes: `__debounce_150ms` offers `__debounce.150ms`, since a modifier's arguments follow a dot, and
  `__prevent.stop` offers `__prevent__stop`, since each modifier starts with two underscores.

## 0.7.0

- A signal no file in the workspace defines is a warning: `data-on:click="$telefon++"` on a page
  whose `data-signals:teller` declares `$teller` is underlined. A defined name that is close, such
  as `$count` for `$coutn`, is the quick fix. Definitions are read from every Kotlin and HTML
  file, as completion reads its names, and the check waits until the workspace has been read
  once. A signal set only from a script is reported too; `streamlord.diagnostics.unknownSignals`
  turns the check off.
- Signal completion honours `__case` (`data-signals:my-value__case.snake` offers `$my_value`), and
  reads template files (`.jte`, `.peb`, `.hbs`, `.njk` and the rest) across the workspace, not
  only the ones that are open. Files renamed, deleted or changed outside the editor are read
  again; a git diff or an untitled buffer is not read at all.

## 0.6.0

- Stream Inspector: `{{baseUrl}}` follows the server you started from a debug session. The
  inspector reads the line the server logs as it starts, Spring Boot's
  `Tomcat started on port 9090 (http) with context path '/'` or Ktor's `Responding at …`, so
  the port and context path are right wherever they were set. `.streamlord/env.json` still comes
  first, and the default only when nothing runs; the Variables box says which it is.
- Stream Inspector: when the env file's `baseUrl` is refused and a running server said it
  started elsewhere, the error says where and offers **Use … in .streamlord/env.json**, which
  changes that value and nothing else in the file.
- Stream Inspector: an error response shows the warnings and errors the server logged while
  answering it, such as Spring's `Required request parameter 'orderNumber' … is not present`,
  in place of the note that the reason is in the log.
- Open in Stream Inspector writes the whole URL the handler needs. Each path parameter and each
  required `@RequestParam` becomes a `{{name}}`, and each required `@RequestHeader("X-Id")` a
  line in the headers, so `@GetMapping("/view")` with a required `orderNumber` opens as
  `{{baseUrl}}/api/orders/view?orderNumber={{orderNumber}}`. The lens names the optional
  ones it leaves out. The dialog that asked for `{id}` is gone.
- Stream Inspector: `.streamlord/env.json` holds the values in `params`, so they are kept between
  runs and stay out of the shared `inspector.json`. A param that is not there yet is reported
  with a link that adds it, empty, for you to fill in; one left empty is reported until it is
  filled. In the URL its value is encoded, in the headers it is sent as written. `{{` offers
  them in the URL and the headers, and the JSON schema knows the key.
- Stream Inspector: an env file that is not valid JSON says where, such as `at line 3, column 1`
  for a comma after the last value.
- Open in Stream Inspector: a Spring or Ktor mapping without its leading slash, such as
  `@RequestMapping("api/orders")`, opened as `{{baseUrl}}api/orders/view`. The path now always
  starts with `/`.
- Stream Inspector: a URL whose host or port the IntelliJ inspector cannot read is refused here
  too, with what is wrong: `The port in localhost:8080api is not a number. Is a / missing between
  the port and the path?`, or a host name such as `my_service`.
- Stream Inspector: an error response without a body, such as the bare `400` Spring Boot sends
  when a request parameter is missing, carries a note that the reason is in the server's log.

## 0.5.0

- Stream Inspector: variables live in `.streamlord/env.json` alone, and there are three:
  `baseUrl` (text, for the URL), `signals` (an object, for the signals field) and `headers`
  (an object of texts, one `Name: value` line in the headers field). Any other key, or a value of
  the wrong kind, is reported by name instead of silently dropped, and the file has a JSON
  schema. Typing `{{` in the URL, signals or headers offers the variables that are set. The
  Variables box shows each value, marking a default `baseUrl`, and **Edit variables** opens the
  file, creating it with `baseUrl` filled in. A refused connection says which `{{baseUrl}}` it went to
  and where that value came from. The variables in the settings are gone; only the default base
  URL setting remains.
- Stream Inspector: the "edit file" button is gone. Saved requests are picked from the Request
  list, whose first entry now says how many saved and recent requests it holds.
- Stream Inspector: the request goes out as the curl line shows it. The query string and the
  signals are no longer written anew (`?flag` was sent as `?flag=`, `a%20b` as `a+b` and `1.0` as
  `1`), and headers are read as for the curl line. A URL that cannot be sent as written, such as a
  relative one, one that still holds `{id}` or one with a space, is refused with the reason and
  the way to write it, in the same words in both editors.
- `patchElements("#rows") { li { } }`, the kotlinx.html form, had its selector read as markup
  and flagged as text outside an element, and a mode without a selector went unreported. With a
  trailing lambda the first string is the selector and the second argument the mode.
- Spring routes: a method took the `@RequestMapping` prefix of the class before it in the
  file. A class without `@RequestMapping` now has no prefix, a nested class keeps its mapping to
  itself, and a class mapping is no longer reported as a route when another annotation with
  parentheses in a string, such as `@PreAuthorize("hasRole('ADMIN')")`, stands before the class.

## 0.4.0

- Ordinary attributes such as `data-id`, `data-test` and `data-href` are no longer flagged as
  misspelt Datastar attributes. A bare name is judged only when it is a long Datastar name with a
  letter swapped, such as `data-indicater`.
- Valid markup that was refused is accepted: optional end tags (`<li>a<li>b`), `__debounce.500`,
  `$foo.0.name`, HTML entities in an attribute value, and an `@` inside a string or a comment.
- A string followed by `.trimIndent()` or `.trimMargin()` is checked like any other argument, and
  a positional selector in `patchElements` is seen.
- New errors for what the Datastar client refuses at run time: `@get ('/x')` with a space, an
  attribute that needs a value and has none, and `data-bind` with both a key and a value.
- The quick fix for a hyphenated signal keeps an escaped dollar escaped.
- Both editors now run one shared corpus of cases, and agree on every one.
- A quick fix for an expression inside an HTML attribute edited the start of the tag instead of
  the expression.

## 0.3.3

- The icon fills its tile. The mark was drawn at half the width of the square and sat low in it,
  which on a marketplace listing reads as a small badge in a large dark square. Same drawing,
  scaled about its own centre and centred in the tile.

## 0.3.2

- A hyphen after a signal is read by Datastar 1.0.4 as part of the name: `$foo-bar` is
  `$['foo-bar']`, `$count-1` is `$['count-1']` and `$total-el.offsetWidth` is
  `$['total-el']['offsetWidth']`; only `$a-$b` is a subtraction. The warning now says so, covers
  `$count-1` and the scope-variable cases it excused before, and offers the spaced subtraction
  (`$count - 1`) beside the camelCase signal. The old wording, "reads as `$foo` minus `bar`",
  described a JavaScript that never ran.

## 0.3.1

- An expression that opens with `{` is read as the object literal Datastar makes of it, which
  wraps the last statement in `return (...)`: `data-signals="{count: 0, name: ''}"` no longer
  draws a syntax error. To a script parser it was a block.

## 0.3.0

- The wire hint also covers `dataBind`, `dataRef` and `dataIndicator` once a `case` is given
  (named, positional or in the trailing lambda), since the SDK then moves the name into the
  key: `dataRef("myRef", Case.CAMEL)` says `data-ref:my-ref__case.camel`.
- HTML strings that are not handed to a Streamlord call get the HTML side too: a function
  that returns markup, a `val` with a fragment. A string counts as HTML when it opens with a
  tag, a comment or a doctype, or when `@Language("HTML")` or `// language=HTML` sits just
  before it. Diagnostics for the `data-*` attributes and their expressions, completion of
  attributes, modifiers, signals and actions, hover documentation and syntax highlighting.
- Kotlin interpolation inside a `data-*` expression in an HTML string (`data-text="$count"`,
  `data-signals="{count: $initial}"`) is a warning with the `$$` and escape fixes: a server
  value there works (`data-show="true"`) as often as it is the trap; in element text it stays
  a hint. In the DSL's own expression arguments (`dataText("$count")`) it remains an error.
- The `$$` fix uses one more dollar than the longest run already in the literal, so a `$$name`
  template in a plain string becomes text under a `$$$` literal, as the fix promises.
- New quick fix on every `$` interpolation trap: "Make it a `$$` literal", which rewrites the
  whole literal so the flagged `$name` stays a signal, every other template becomes `$$name`
  and stays Kotlin, and `${'$'}` becomes a plain dollar. Offered right after the DSL helper.
- Multi-dollar literals (`$$"..."`, `$$"""..."""`, Kotlin 2.2+) are read as Kotlin reads them:
  a single `$` is text, only `$$name` is a template. No interpolation diagnostics there, since
  there is no trap; the expression, markup and attribute checks, completion and highlighting
  apply as in any other string, including as an argument of the DSL calls.
- Signal names declared in HTML strings in Kotlin (`data-signals:draft`, `data-bind="search"`)
  feed signal completion.
- Template languages of the JVM: JTE and kte, FreeMarker, Velocity and Mustache are on the
  default language list, and their syntax is understood: `!{...}`, `@if`/`@for`, `#if`/
  `#foreach`, `<#if>`, `</#list>`, `<@macro>`, `<#-- -->`, `<%-- --%>`, `[#if]`, `[=x]`, and
  Thymeleaf's `*{...}`, `#{...}` and `@{...}`.
- Snippet `htmlFunction`: a function returning HTML as a `$$"""..."""` string under
  `@Language("HTML")`.
- Casing. A capital letter in an attribute key (`data-signals:fooBar`, `data-on:widgetLoaded`,
  `data-class:isOpen`, `data-attr:ariaLabel`) is a warning, since the browser lowercases it
  and Datastar would name the signal `$foobar`; the quick fix writes the kebab-case key that
  comes back as the intended name, with `__case.camel` or `__case.pascal` where needed. A
  `$foo-bar` in an expression, which reads as `$foo` minus `bar`, is a warning with `$fooBar`
  as the fix. An explicit `__case` does not excuse a capital in the key, since the browser
  lowercases it first; the fix keeps the modifier and kebab-cases the key. Hover documentation
  of every keyed attribute states its casing rule, read from `keyCase` in the catalog. In the DSL
  the SDK writes a camelCase key correctly by itself; a hint on the call says what goes on the
  wire (`dataSignals("fooBar", ...)` is `data-signals:foo-bar`), so nothing is hidden and the
  rule is learned where it applies.

## 0.2.0

- Quick fixes for the diagnostics that have one right answer: Kotlin `$` interpolation (DSL
  helper or escape), unknown modifiers, actions and attributes, missing duration, missing `id`,
  missing `selector`.
- Every diagnostic links to the Datastar reference.
- Snippets for Kotlin (routes and DSL calls) and HTML (every `data-*` attribute), the HTML
  ones generated from the catalog.
- HTML custom data: Datastar attributes complete and hover through VS Code's own HTML service.
- The HTML side runs in template languages too, configurable with `streamlord.languages`.

## 0.1.0

The first forging.

- Diagnostics for Datastar expressions and markup in Kotlin DSL strings and `.html` templates:
  Kotlin `$` interpolation traps, expression syntax, unknown actions and modifiers, missing ids,
  modes that need a selector.
- Completions for signals, actions, attributes, modifiers, ids and classes; hover documentation.
- Syntax highlighting of Datastar expressions and HTML inside DSL strings and of `data-*`
  attributes in HTML, with recommended dark and light palettes for Datastar tokens only.
- Stream Inspector: live decoded SSE events with the signal store, saved requests in
  `.streamlord/inspector.json`, recent requests, `{{variables}}`, route code lenses for Ktor
  and Spring, and curl export.
