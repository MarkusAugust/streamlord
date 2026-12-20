---
title: "Roadmap"
description: "What is planned but not shipped, in the order it will land, and what to do in your own code until each one does."
---

> *A promise is a debt, and I pay mine in iron.*
>
> Gorvek of Bonereach

Nothing on this page has shipped yet. An item leaves the page in the release that delivers it.
Nothing here changes an API you already call, except where an item says so. The order is the order
of the work, and nothing has a date.

| Order | Planned | What you do today |
|---|---|---|
| 1 | [Findings as JSON and the rules, for coding agents](#findings-as-json-and-the-rules-for-coding-agents) | point the agent at `llms.txt`, and run the check |
| 2 | [Values from outside, in the DSL](#values-from-outside-in-the-dsl) | keep request data out of expression attributes |
| 3 | [New names for the kotlinx.html modules](#new-names-for-the-kotlinxhtml-modules) | nothing |
| 4 | [The front page](#the-front-page) | read [Values from outside](/values/) and [Editors and CI](/editors/#check-the-same-in-ci) |
| 5 | [Values from outside, in templates](#values-from-outside-in-templates) | keep the tag out of expression attributes |
| 6 | [Replay in the Stream Inspector](#replay-in-the-stream-inspector) | watch the stream arrive live |
| 7 | [The reading of markup, before 1.0](#the-reading-of-markup-before-10) | close each `<template>` in the file that opens it |
| 8 | [Starter templates](#starter-templates) | copy the `demo` module |

## Findings as JSON and the rules, for coding agents

A coding agent makes the same mistakes as a person, faster. Telling it the rules is advice it may
not follow; a check in CI runs whatever it chooses. Planned, three things:

- **Findings as JSON.** The check in [Gradle and Maven](/editors/#check-the-same-in-ci) writes each finding
  as a line of text. It will also write JSON: code, severity, file, line, column, message, link, and fixes as
  edits.
- **Feedback as the agent writes.** The documentation will show a hook, as Claude Code calls it,
  that runs the check after each edit and once more before the agent says it is done. It is
  feedback, not a stop, since the agent can edit its own settings. Other harnesses can run the
  same check.
- **The rules in one file.** A short file beside [`llms.txt`](/llms.txt) with the rules alone:
  the `$` trap, how a value is marked, where a value must never stand, what throws, and the check
  that fails a build, with the list of codes made from the analysis.

After those, `explain <code>` will print a rule with a wrong and a right form, and `--fix` will
apply a fix only where there is one right answer. A fix that is a choice of yours, such as moving
a value into a `data-*` attribute, is printed and never applied.

**Until then:** point the agent at [`llms.txt`](/llms.txt), put the
[check](/editors/#check-the-same-in-ci) in the build, tell the agent to run it before it finishes,
and have CI run it whatever the agent does.

## Values from outside, in the DSL

The editors judge a value written into the literal of an expression, `dataText("'$userName'")`. They do
not judge an argument that is no literal: `dataText(userName)` writes whatever `userName` holds into
an expression the browser runs.

Planned: a warning with its own code, in both editors and in the check, for an expression attribute
in the DSL whose argument is not a literal, a constant or one of Streamlord's helpers. IntelliJ, which
knows types, says nothing where the type shows the expression is yours. It comes with a fix that
moves the value into a `data-*` attribute.

**Until then:** keep request data out of expression attributes. Put it in a `data-*` attribute and
read it with `el.dataset`:

```kotlin sample=none
span {
    attributes["data-name"] = userName
    dataText("el.dataset.name")
}
```

When a value has to reach an expression, send it as a signal from the server instead.

## New names for the kotlinx.html modules

Planned: the two DSL modules get names that say they are for kotlinx.html.

| Today | After |
|---|---|
| `io.github.markusaugust.streamlord:streamlord-html` | `io.github.markusaugust.streamlord:streamlord-kotlinx-html` |
| `io.github.markusaugust.streamlord:streamlord-html-pro` | `io.github.markusaugust.streamlord:streamlord-kotlinx-html-datastar-pro` |

In the release that renames them, the old names are published too, and point to the new ones.
After that release only the new names are published. Packages and imports do not change.

**Until then:** nothing. In that release, change the two names in your build.

## The front page

Planned: the front page's CI panel shows the one-line check, compiled when the page is built.

**Until then:** [Values from outside](/values/) and [Editors and CI](/editors/#check-the-same-in-ci).

## Values from outside, in templates

`data-text="'{{ name }}'"` looks safe and is code injection, and the editors say nothing about it.
Planned: the DSL's warning for a template tag inside an expression attribute, and silence for the
safe form, `data-value="{{ name }}"`. It comes after the DSL's because it is harder.

**Until then:** put the value in an attribute of its own and read it with `el.dataset`, as
[Write markup](/markup/#a-template) shows. Never put the tag inside a JavaScript string.

## Replay in the Stream Inspector

The inspector shows the signals as they are now, not as they were at an earlier event. Planned: a
control to step back through the events and see the signals at each one. It needs no new capture,
only the control, in both editors.

**Until then:** stop the stream at the event you want, and send the request again.

## The reading of markup, before 1.0

The editors read the markup of templates and HTML files as the browser builds it, held to Chromium,
WebKit and parse5. One place is known where they do not:

- A file without `</html>`, `</head>` or `</body>` is a patch, which Datastar parses inside a
  `<template>` of its own. A `</template>` in it that closes no `<template>` the file opened ends
  Datastar's instead, and the browser patches in nothing that follows it. The editors read on as
  if the patch went on.

Planned: the editors read what follows such a `</template>` as the browser does.

**Until then:** close each `<template>` in the file that opens it.

Two readings are not on this list, because they are chosen. Markup in raw text, such as
`<textarea>` or `<script>`, is read as markup. Where the browsers disagree, the editors follow the
HTML standard: Chromium closes less than the standard and WebKit do at a `</form>` inside a
`<template>`.

## Starter templates

After 1.0, not before. Planned: one template repository for both adapters, with a running page and
a search that answers over the wire. It waits because a template that falls behind teaches the
wrong API.

**Until then:** copy the `demo` module in this repository. It is a real application.

## Streamlord's own build

This is not part of the order above: it waits for another project, and it changes nothing you
write. Planned: Detekt in the build, with two rules only, one against `!!` and one against a cast
that can fail. It comes once Detekt 2.0, which runs on Kotlin 2.5, is a stable release.

## Considered, not prioritised

- **A Kotlin compiler plugin for unmarked values.** The check in the build knows the type of every value
  now, which was what the compiler would have given it, and a compiler plugin has to be built for each
  Kotlin version.
- **An MCP server for agents.** An agent chooses whether to call a tool; a test and CI do not wait
  for it to choose.
- **A limit on concurrent streams.** HTTP/2 in front of the service solves what a page needs
  without a counter that can lock a reader out.
- **Delimiters for more template engines**, such as Qute or Rocker. The safe form,
  `data-value="{$name}" data-text="el.dataset.value"`, gives no finding in any of them.
- **A mode that refuses unknown signals.** The [drift check](/editors/#signals-no-page-declares)
  catches the same thing without failing every handler. Your codec can do it if you want it.
- **Slowing a stream down in the Stream Inspector.** The browser's own throttling does that
  properly.
- **A template renderer interface.** It would move `pebble.render(...)` into configuration and
  cost a module per engine, when any engine already works because Streamlord takes a `String`.
- **A typed expression in the DSL.** It would rewrite every `dataText("$count * 2")` and do nothing
  for templates. The planned warning covers both styles without changing the SDK.

## Open question

Whether the starter template is a repository of its own, or the `demo` module with a page on how to
copy it. If you have an opinion on this or anything above, the
[issue tracker](https://github.com/MarkusAugust/streamlord/issues) is the place for it.
