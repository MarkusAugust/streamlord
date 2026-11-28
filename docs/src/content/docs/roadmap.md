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
| 1 | [The check for your build, in one line](#the-check-for-your-build-in-one-line) | the test that calls `analyzeProject` |
| 2 | [A command and the rules, for coding agents](#a-command-and-the-rules-for-coding-agents) | point the agent at `llms.txt`, and run the strict test |
| 3 | [Values from outside, in the DSL](#values-from-outside-in-the-dsl) | keep request data out of expression attributes |
| 4 | [A compiler plugin for unmarked values](#a-compiler-plugin-for-unmarked-values) | the strict test, IntelliJ, and `Html` for markup you built |
| 5 | [New names for the kotlinx.html modules](#new-names-for-the-kotlinxhtml-modules) | nothing |
| 6 | [The front page](#the-front-page) | read [Values from outside](/values/) and [Editors and CI](/editors/#check-the-same-in-ci) |
| 7 | [Values from outside, in templates](#values-from-outside-in-templates) | keep the tag out of expression attributes |
| 8 | [Replay in the Stream Inspector](#replay-in-the-stream-inspector) | watch the stream arrive live |
| 9 | [The reading of markup, before 1.0](#the-reading-of-markup-before-10) | the three habits in that section |
| 10 | [Starter templates](#starter-templates) | copy the `demo` module |

## The check for your build, in one line

Built, and shipping in the next release: `Analyzer().checkProject()`, one call that reads every
Kotlin, HTML and template file under `src/main` and fails with each finding written as a compiler
writes it. `checkProject(strict = true)` fails on what `failures(strict = true)` keeps.
`analyzeProject` reads HTML and template files too from then on, so a folder with HTML in it can
fail where it did not before. `failures()` stays as it is. No Gradle or Maven plugin is planned.

**Until then**, on 0.23.0: write the test with `analyzeProject` on `src/main/kotlin` and assert
that `failures()` is empty. For templates, walk the folder yourself and hand each file to
`analyzeHtml`:

```kotlin sample=none
@Test
fun `no template ships markup the analysis calls an error`() {
    val analyzer = Analyzer()
    val errors =
        java.io.File("src/main/resources/templates")
            .walkTopDown()
            .filter { it.extension in setOf("html", "mustache", "peb") }
            .flatMap { file ->
                val source = file.readText()
                analyzer
                    .analyzeHtml(source)
                    .filter { it.severity == Severity.ERROR }
                    .map { it.format(file.path, source) }
            }.toList()

    assertTrue(errors.isEmpty(), errors.joinToString("\n"))
}
```

For a JTE, FreeMarker, Velocity or Razor file, pass
`Source(text, SourceLanguage.HTML, engine = TemplateEngine.JTE)` so the analysis knows the syntax.

## A command and the rules, for coding agents

A coding agent makes the same mistakes as a person, faster. Telling it the rules is advice it may
not follow; a test and CI run whatever it chooses. Planned, three things:

- **A command.** An entry point in `streamlord-analysis` that checks a project as
  `checkProject` does and writes each finding as JSON: code, severity, file, line, column,
  message, link, and fixes as edits. It exits with 1 when something fails, and `--strict` fails on
  what the strict check keeps. It is no new artifact: you run it with your own build tool. Measured
  with a prototype, it took 0.2 to 1 second on 1 700 to 17 000 lines.

```sh
mvn -q exec:java -Dexec.classpathScope=test \
  -Dexec.mainClass=io.github.markusaugust.streamlord.analysis.Check \
  -Dexec.args=--strict
```

```kotlin sample=none
// build.gradle.kts: the classpath of the tests' dependencies, so the project's own code need not compile
tasks.register<JavaExec>("checkMarkup") {
    classpath = configurations.testRuntimeClasspath.get()
    mainClass.set("io.github.markusaugust.streamlord.analysis.Check")
}
```

```sh
./gradlew -q checkMarkup --args=--strict
```

- **Feedback as the agent writes.** The documentation will show a hook, as Claude Code calls it,
  that runs the command after each edit and once more before the agent says it is done. It is
  feedback, not a stop, since the agent can edit its own settings. Other harnesses can run the
  same command.
- **The rules in one file.** A short file beside [`llms.txt`](/llms.txt) with the rules alone:
  the `$` trap, how a value is marked, where a value must never stand, what throws, and the test
  that fails a build, with the list of codes made from the analysis.

After those, `explain <code>` will print a rule with a wrong and a right form, and `--fix` will
apply a fix only where there is one right answer. A fix that is a choice of yours, such as wrapping
a value in `Trusted`, is printed and never applied.

**Until then:** point the agent at [`llms.txt`](/llms.txt), put the
[strict test](/editors/#a-stricter-check) in the project, tell the agent to run the tests before it
finishes, and have CI run them whatever the agent does.

## Values from outside, in the DSL

`interpolate` checks a value where it lands. The DSL has no such check: `dataText(userName)` writes
whatever `userName` holds into an expression the browser runs.

Planned: a warning with its own code, in both editors and in the check, for an expression attribute
in the DSL whose argument is not a literal, a constant or one of Streamlord's helpers. Only the
strict check fails on it, since the text cannot tell an expression you built from a request's
value. IntelliJ, which knows types, says nothing where the type shows the expression is yours. It
comes with a fix that moves the value into a `data-*` attribute.

**Until then:** keep request data out of expression attributes. Put it in a `data-*` attribute and
read it with `el.dataset`:

```kotlin sample=none
span {
    attributes["data-name"] = userName
    dataText("el.dataset.name")
}
```

When a value has to reach an expression, send it as a signal from the server instead.

## A compiler plugin for unmarked values

The analysis reads text and often cannot tell what a value is. IntelliJ knows the type of every
value; the build does not. Planned: a Kotlin compiler plugin that gives the build the same
knowledge for two findings, a `String` without its `+` in `interpolate { }` and a non-constant
argument to a DSL expression attribute. Each finding is a warning that fails nothing, or an error
with the plugin's `strict` option. You add it to your build yourself, and nothing changes for a
build that does not.

It starts with a trial, to learn whether the analysis can run inside the compiler, whether the
compiler can turn a plugin's warning into an error, and how Maven and Gradle builds add it. What
the trial finds goes on this page. One cost is known: the compiler gives plugins no stable API, so
the plugin has to be built for each Kotlin version.

**Until then:** the strict test, IntelliJ's warnings as you type, and `Html` for markup you built.
For `dataText(userName)`, see [the item above](#values-from-outside-in-the-dsl).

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

Planned: the front page's CI panel shows the one-line check, and the block form of `interpolate`
gets a place of its own, both compiled when the page is built.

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

`interpolate` and the editors read markup as the browser does, but not in every case:

- Inside a `<select>`, the browser drops tags such as `<title>` or `<style>` that the reading
  takes as the start of text. Only markup you write can do this, never a value.
- Some of the browser's rules for elements that close others are not followed. Which ones has not
  been measured.
- In `interpolate { }`, a `+` on a value whose type has no `+` of its own is always the block's,
  and a call written without a receiver is made on the block. The editors cannot see either.

Planned: one pass before 1.0 that measures the reading against a real HTML parser, so 1.0 has no
known place where it is wrong.

**Until then:** leave `<title>` and `<style>` out of a `<select>`, close every element you open in
markup you hand to `interpolate`, and in a block write the receiver of a call that needs one.

## Starter templates

After 1.0, not before. Planned: one template repository for both adapters, with a running page and
a search that answers over the wire. It waits because a template that falls behind teaches the
wrong API.

**Until then:** copy the `demo` module in this repository. It is a real application.

## Considered, not prioritised

- **A Gradle or Maven plugin for the check.** Two more artifacts to keep in step, to save a test
  that will be one line.
- **A package of its own for the command**, a jar or an npm package. The command is quick enough on
  the classpath you have.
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
  for templates. The planned warning covers all three styles without changing the SDK.

## Open question

Whether the starter template is a repository of its own, or the `demo` module with a page on how to
copy it. If you have an opinion on this or anything above, the
[issue tracker](https://github.com/MarkusAugust/streamlord/issues) is the place for it.
