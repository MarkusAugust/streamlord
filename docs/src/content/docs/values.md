---
title: "Values from outside"
description: "How to put a user's name, a search word or any other value from outside into your page, and where escaping does not save it."
---

A value that comes from a user must never go into HTML as it is.

## Why it matters

Suppose a user types this as their name:

```html
<img src=x onerror="steal()">
```

Write that name straight into your page, and the browser does not show it as text. It reads it as
HTML and runs `steal()`. That is called an injection.

## Text is escaped

In the kotlinx.html DSL, a value you write as text is escaped. The browser shows `<b>` as the
characters `<b>` and never reads it as a tag:

```kotlin sample=html
val name = "<b>Merigall</b>"

p { +"Welcome, $name" }   // <p>Welcome, &lt;b&gt;Merigall&lt;/b&gt;</p>
```

Try your own name:

```kotlin run=escape
patchElements(selector = "#greeting") {
    p("lt-text") { +"Welcome, $name" }
}
```

An ordinary attribute such as `title` is escaped the same way. In a template your engine escapes
the value, as long as you never put it inside a Datastar expression, as
[Write markup](/markup/#a-template) shows.

## Where escaping is not enough

In some places the browser does not show a value, it runs it, and it undoes the escaping before it
does. Escaping cannot help there:

- a Datastar expression, as in `dataOnClick("@get('/greet/$name')")`, where a `'` in the name
  ends the string and the rest runs, or `dataText(name)`, where all of the name runs, and in a
  template `data-text="'{{ name }}'"`, where the browser undoes the engine's escaping first;
- an event handler such as `onClick`, a `<script>` and `style`. The editors read what Datastar runs and the scripts
  you send, and say nothing of `onClick`;
- a link that starts with `javascript:`.

Put the value where escaping is enough, in an attribute of its own, and let the expression read it
from there:

```kotlin sample=html
val name = "x'); steal(); ('"

button {
    attributes["data-name"] = name
    dataOnClick($$"$hero = el.dataset.name")
    +"Choose"
}
```

The name stays text in `data-name`, and the click copies it into the signal `$hero`.

A signal name may hold a value from outside, such as the id of one of several widgets on a page:
`signal("open_$id")` and `set("open_$id", true)` throw `InvalidKeyException` for a name that is code
and no signal's. The value still chooses which signal is read or set, so check it against the ids you
know. In the same way `get(url)` writes any address as text, but an address from outside chooses which
server gets the signals and answers the page. Keep the start of it your own, as in `get("/heroes/$id")`. The text of `dataSignals("{...}")` is not checked. It goes into the page as it stands, so
never build it from a value from outside.

## Components of your own

A component that stands several times on a page needs signals of its own, so its functions build
names and expressions from an id. Mark a function, a property or a parameter whose `String` is a
Datastar expression with `@DatastarExpression`:

```kotlin sample=declarations
class HeroTable(private val id: String, private val url: String) {
    @DatastarExpression
    val busy = signal("loading_$id")

    @DatastarExpression
    fun load(page: Int): String = statements(set("page_$id", page), get(url))
}

fun FlowContent.runOnce(@DatastarExpression expression: String) {
    div { dataInit(expression) }
}

fun FlowContent.twoTables() {
    for (table in listOf(HeroTable("living", "/living"), HeroTable("fallen", "/fallen"))) {
        div { dataShow(table.busy) }
        button { dataOnClick(table.load(page = 2)) }
        runOnce(table.load(page = 1))
    }
}
```

Without the mark, the editors and the check warn of `dataOnClick(table.load(page = 2))`: nothing
there shows that the text is your own. The mark tells them it is an expression, and moves the
question to where the text is made. They judge what `load` returns and what `runOnce` is given,
so a user's name in either is still warned of, and `dataText(userName)` is as before. A marked `var`
is judged each time it is given a value.

The `id` becomes part of a signal's name, so it holds letters, digits and `_`, and no hyphen:
`signal("loading_my-table")` throws `InvalidKeyException` as the page renders.

A mark also goes where the expression is held or made in other ways:

```kotlin sample=declarations
// A list of expressions, and a lambda that gives one.
fun FlowContent.toolbar(@DatastarExpression onClick: List<String>, @DatastarExpression onClose: () -> String) {
    button { dataOnClick(statements(*onClick.toTypedArray())) }
    button { dataOnClick(onClose()) }
}

// What an extension function is called on.
@DatastarExpression
fun @receiver:DatastarExpression String.negated(): String = "!($this)"
```

A component written on `FlowContent` needs an element around it in a patch, since `patchElements`
starts outside of any:

```kotlin sample=stream
patchElements {
    div {
        id = "fallen"
        twoTables()
    }
}
```

Mark the expression, `signal("loading")`, and not the name of a signal, `"loading"`, nor a function
that writes HTML. IntelliJ and the [`check` tasks](/editors/#check-the-same-in-ci) see the mark in a
library too. VS Code and `checkProject` read the text of the project alone, and know a helper by its
name:

- A helper from a library is still warned of there.
- So is one whose name something else in the project has without the mark.
- So is what a marked operator or infix function gives, `table + 1` or `one both other`, since no name
  before brackets shows the call.
- They miss a value a marked parameter is given by an operator, `table + name` or `table(name)`, and
  by a lambda passed where a `fun interface` is wanted.

The `check` tasks see all of it, so run them in CI.

## Markup you built yourself

In the DSL you build markup by calling your own functions, so it is never a string that needs
escaping. HTML that comes from somewhere else, such as a Markdown renderer, goes in with
kotlinx.html's `unsafe`:

```kotlin sample=html
val rendered = "<b>Gorvek</b>"

p { unsafe { +rendered } }   // <p><b>Gorvek</b></p>
```

`unsafe` does not check or clean its text. It is your word that the text is safe, so never give it
text that came from a user.

## The dollar trap

Datastar writes a signal as `$count`. Kotlin also uses `$` in strings, to fill in a variable. In
a normal Kotlin string, Kotlin wins:

```kotlin sample=none
dataOnClick("$count++")   // if count is 3, the browser gets "3++"
```

It compiles, the button does nothing, and the only sign is an error in the browser console. Three
ways to write it right:

```kotlin sample=html
button { dataOnClick(increment("count")) }   // a helper writes the expression for you
button { dataOnClick($$"$count++") }         // Kotlin 2.2+: in $$"..." a single $ is a dollar
button { dataOnClick("${'$'}count++") }      // any Kotlin version
```

The trap is a `$name` outside the quotes of a string in the expression, where Datastar reads a
signal. The `${ }` of a JavaScript template literal is code, and so outside the quotes:
``dataReplaceUrl("`/heroes/\${$id}`")`` is the trap, as Datastar would read the signal `id` there
and Kotlin has written `${3}`. Outside the quotes it is an error whatever the variable holds, a
number too. With braces, `"${count}"` is plainly Kotlin's and no signal, so it is judged as any value
Kotlin writes in: a number or a boolean is safe, and text is not. Inside quotes, as in `@get('/heroes/$id')` or the text of a template literal outside
its `${ }`, Datastar reads no signal, so Kotlin's value is only text in the string: a number or a
boolean is safe there, and other text is the danger [above](#where-escaping-is-not-enough).

## How you find out

Streamlord tells you:

- **In the editor.** The VS Code and IntelliJ plugins mark the `$` trap and a value from outside in
  a Datastar expression as you type, in the literal or handed over whole, as in `dataText(name)`,
  and a template tag in one, as in `data-text="'{{ name }}'"`. The `$` trap has a fix a click
  away, and a value handed over whole or a tag in a string a fix that moves it into a `data-*`
  attribute. See [Editors and CI](/editors/).
- **In CI.** The same check runs as a test, so the `$` trap, a `String` written into a Datastar
  expression, or a template tag in one, fails the build in a file nobody opened. See
  [Editors and CI](/editors/#check-the-same-in-ci).
- **When the page is built.** The DSL throws for an expression the `$` trap has emptied.

### The guard

Markup you patch as a string, or render with a template engine, is not checked by the DSL. To check
every piece of HTML before it is sent, turn on `guardElements`:

```kotlin sample=statements
val streamlord = Streamlord(guardElements = true)
```

It throws for three mistakes: a Datastar attribute whose expression is empty or only operators, as
the `$` trap leaves it when the variable was empty; a misspelled attribute such as `data-onn:click`;
and a patch with no selector whose top-level element has no `id`. It misses the `$` trap when the
variable held a value, so keep the editor and CI checks. In a test, `ElementsGuard.check(html)` runs
its attribute checks on one piece.
