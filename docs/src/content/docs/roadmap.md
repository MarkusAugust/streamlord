---
title: "Roadmap"
description: "What is planned but not shipped, in the order it will land, and what to do in your own code until each one does."
---

> *A promise is a debt, and I pay mine in iron.*
>
> Gorvek of Bonereach

Nothing on this page has shipped yet; an item leaves it in the release that delivers it. It is
written down so you can see what is coming, decide whether to wait for it, and know what to do
today instead. Nothing here changes an API you already call. Two things reach a build that works
today, and each says so where it stands: [two artifacts get new names](#new-names-for-the-kotlinxhtml-modules),
and two new warnings appear in the editors, which a
[strict check](/analysis/#a-test-over-your-own-sources) fails on. A third, the [compiler plugin](#a-compiler-plugin-for-unmarked-values), reaches only a build
that adds it.

| Order | Planned | What it changes | What you do today |
|---|---|---|---|
| 1 | [The check for your build, in one line](#the-check-for-your-build-in-one-line) | how much you write to have CI read your markup, and that it reads your templates too | the test that calls `analyzeProject` |
| 2 | [A command and the rules, for coding agents](#a-command-and-the-rules-for-coding-agents) | what an agent is told as it writes, and what it reads first | point the agent at `llms.txt`, and have it and CI run the strict test |
| 3 | [Values from outside, in the DSL](#values-from-outside-in-the-dsl) | what the editors and the check say about `dataText(userName)` | keep request data out of expression attributes |
| 4 | [A compiler plugin for unmarked values](#a-compiler-plugin-for-unmarked-values) | whether the compiler warns of a value written without its `+`, or with `strict` refuses it | the strict test, IntelliJ, and `Html` for markup you built |
| 5 | [New names for the kotlinx.html modules](#new-names-for-the-kotlinxhtml-modules) | the coordinates of two artifacts | nothing |
| 6 | [The front page](#the-front-page) | what a first visit shows of values and of the check | read [Strings](/strings/) and [The analysis](/analysis/) |
| 7 | [Values from outside, in templates](#values-from-outside-in-templates) | what the editors and the check say about a template tag in an expression | keep the tag out of expression attributes |
| 8 | [Replay in the Stream Inspector](#replay-in-the-stream-inspector) | what you can see of a stream after it ran | watch it arrive live |
| 9 | [The reading of markup, before 1.0](#the-reading-of-markup-before-10) | the narrow places where markup is read otherwise than the browser or the compiler reads it | the notes on [Strings](/why-values-are-refused/#how-the-markup-is-read) |
| 10 | [Starter templates](#starter-templates) | how long it takes to get a first page running | copy the `demo` module |

The order is the order of the work, and nothing has a date.

## The check for your build, in one line

The editors catch a mistake as you type, and CI has no editor. The
[test over your own sources](/analysis/#a-test-over-your-own-sources) closes that, and it is five
lines you copy. It reads `.kt` files only, so a template or an HTML file is judged in the editor
and never in the build.

Planned: one function in `streamlord-analysis` that reads a module's sources, templates included,
and fails with every finding written as a compiler writes them:

```kotlin sample=none
@Test
fun `markup holds`() = Analyzer().checkProject()
```

The test, [the command for agents](#a-command-and-the-rules-for-coding-agents) and both editors
read a project through it, so they find the same files and hold them to the same rules. No Gradle
or Maven plugin is planned; [Considered, not prioritised](#considered-not-prioritised) says why.

### Until then

Write the test from [The analysis](/analysis/#a-test-over-your-own-sources): `analyzeProject` on
`src/main/kotlin`, and assert that `failures()` is empty. For template files, walk the folder and
hand each file's text to `analyzeHtml`.

## A command and the rules, for coding agents

A coding agent writes the mistakes on this site as readily as a person does: a `$count` that Kotlin
fills in, [the `$` trap](/dollar-trap/), or a value left without the `+` that
[marks it for `interpolate`](/strings/#values-from-outside). What runs whether the agent chooses it
or not is the compiler, the test and CI.

Planned, three things. A **command** in `streamlord-analysis`, with no new artifact, that reads a
project as [the one-line check](#the-check-for-your-build-in-one-line) does and writes each finding
as JSON, ending with 0 or 1; it ran in 193 ms on 1 700 lines and 548 ms on 17 000 from a bare
`java`. **Feedback**: the few lines that run it after each edit as a Claude Code hook. **The rules
in one file**, short, beside [`llms.txt`](/llms.txt). After those, `explain` for a code, and
`--fix` where there is one right answer.

### Until then

Point the agent at [`llms.txt`](/llms.txt), put the strict test from
[The analysis](/analysis/#a-test-over-your-own-sources) in the project, and have CI run the tests
whatever the agent does.

## Values from outside, in the DSL

[`interpolate`](/strings/#values-from-outside) can only ask where a value landed because each value
is marked where it stands. The DSL has no mark: `dataText(userName)` writes whatever `userName`
holds into an expression the browser runs. Markup written as a string is covered twice, and the DSL
by advice alone.

Planned: a diagnostic in `streamlord-analysis`, so it lands in both editors and in the check you
run from a test, for an expression-valued DSL attribute whose argument is not a literal, a constant
or one of Streamlord's helpers. It is a warning with a code of its own, kept only by
`failures(strict = true)`, since the text cannot tell your expression from a request's value.
Nothing in the SDK changes.

### Until then

Keep request data out of expression attributes. Put it in a `data-*` attribute of its own, where
kotlinx.html escapes it, and read it with `el.dataset`:

```kotlin sample=none
span {
    attributes["data-name"] = userName
    dataText("el.dataset.name")
}
```

## A compiler plugin for unmarked values

The analysis reads text, so it often cannot tell a number from a `String` written without its `+`.
IntelliJ knows the types, and the compiler knows them on every build.

Planned: a Kotlin compiler plugin that gives the build what IntelliJ has, for two findings: a
non-constant `String` without its `+` in `interpolate`, and a non-constant argument to an
expression attribute. Each is a warning, and an error with the plugin's `strict` option. It starts
with a trial of three unknowns: whether the analysis can run inside the compiler, whether the
compiler's switches can make the warning an error, and how it is added to Maven and Gradle. The
plugin is built per Kotlin version it supports.

### Until then

The strict test fails on every unmarked value the text shows, and IntelliJ warns by type. Declare
markup you built as `Html`. For `dataText(userName)` nothing warns yet.

## New names for the kotlinx.html modules

`streamlord-html` supports one of three ways to write markup, and its name says it is all of HTML.

Planned: the two modules get names that say what they are.

| Today | After |
|---|---|
| `io.github.markusaugust.streamlord:streamlord-html` | `io.github.markusaugust.streamlord:streamlord-kotlinx-html` |
| `io.github.markusaugust.streamlord:streamlord-html-pro` | `io.github.markusaugust.streamlord:streamlord-kotlinx-html-datastar-pro` |

The release that renames them also publishes the old coordinates as relocations. Packages and
imports do not change. It comes early because it only gets dearer.

### Until then

Nothing. In that release, change the two coordinates.

## The front page

The front page's CI panel shows a hand-written walk over the files, from before `analyzeProject`
existed, and does not show the block form of `interpolate` at all.

Planned: the CI panel shows [the one-line check](#the-check-for-your-build-in-one-line), and the
block form gets a place of its own, both as code compiled the morning the page was built.

### Until then

[Strings](/strings/#values-from-outside) has the block form, and
[The analysis](/analysis/#a-test-over-your-own-sources) has the test.

## Values from outside, in templates

`data-text="'{{ name }}'"` looks like a safe way to show a value and is code injection, as
[Templates](/templates/#do-not-render-a-value-into-an-expression) measures. The editors say
nothing, since the analysis declines to judge a value that holds template syntax.

Planned: the DSL's diagnostic for a template tag inside an attribute the catalog marks as taking
an expression, with silence where the tag is the whole value of an ordinary attribute. It comes
after the DSL's because it is the harder half.

### Until then

Keep the tag out of expression attributes, and put the value in an attribute your engine escapes:

```html
<span data-value="{{ name }}" data-text="el.dataset.value"></span>
```

## Replay in the Stream Inspector

The inspector keeps every frame it decoded and the signal store, but only as one running value. When
a handler emits fifteen frames in half a second, you cannot ask what the store was at frame nine.

Planned: a position control over the frames on screen. Step back, and the store panel shows what the
client would have held there. It needs no new capture, since `mergePatchAsClient` is a pure function
and the store at any index is a fold from the start. The work is the control, in both plugins. It
comes after the diagnostics because nothing is wrong without it.

### Until then

Watch the frames arrive. To see the store at one frame, stop the stream there and send the request
again.

## The reading of markup, before 1.0

`interpolate` reads markup as the browser's tokenizer does, and the editors read Kotlin as text.
Each has places where it may read otherwise than the browser or compiler: start tags a `<select>`
drops, the tree builder's rules past the tokenizer, which have not been measured, and a `+` of your
own in the block form.

Planned: one pass over all of them before 1.0, measuring the reading against a real HTML parser,
so that 1.0 has no known place where it is wrong.

### Until then

Leave `<title>` and `<style>` out of a `<select>`, close every element you open in markup you hand
to `interpolate`, and in a block write the receiver of a call that needs one.

## Starter templates

After 1.0, not before.

A hypermedia library is judged in the first ten minutes, and a repository with a running page and
a "Use this template" button removes the wiring. Planned: one template for both adapters. It waits
because a template one version behind teaches the wrong API with full confidence.

### Until then

`demo` in this repository is a real application that runs the real library: a search over SSE, a
stream held open, the eight patch modes, form validation, and a page under a Content Security
Policy. Copy the directory and its build file.

## Considered, not prioritised

Weighed and set aside for now, with the reason, so the same ground is not covered twice:

- **A Gradle plugin and a Maven plugin for the check.** An earlier version of this page planned a
  `streamlordCheck` task in each. Set aside: it is two more artifacts to publish and keep in step
  with every release, to save a test that [will be one line](#the-check-for-your-build-in-one-line).
  The test runs where your tests run, in either build tool, with nothing but the analysis on the
  test classpath.
- **A package of its own for the command.** A jar that holds everything, or the analysis as
  JavaScript in an npm package run with `npx`. Set aside: the command is quick enough on the
  classpath a project has. Measured on the 1 700 lines of [the command](#a-command-and-the-rules-for-coding-agents),
  the analysis as JavaScript in Node took 129 ms, against 449 through Gradle and 690 through Maven. That is too little to earn one more thing to publish. It
  is the same analysis in either case, so this can be taken up again without loss.
- **An MCP server for agents.** It would offer the check as a tool an agent may call. An agent
  chooses whether to call a tool, as it chooses whether to follow a skill. The compiler, the test
  and CI do not wait for it to choose.
- **A limit on concurrent streams.** An open stream holds a socket and a coroutine for as long as
  it lasts, and a limiter that counts arrivals misses that: five streams a minute is five
  connections held. Streamlord knows which responses are streams, so it could count them, but a
  registry of who holds what needs a counter that comes down on every way out, and one miss locks
  a reader out of their own page. What a page mostly needs is not to starve itself, and
  [terminating HTTP/2 in front of the service](/operations/#six-streams-and-the-page-stalls) does
  that without a cap.
- **Delimiters the analysis has not met.** The analysis knows a closed set of template delimiters,
  which covers most engines. One outside it, Qute with `{name}`, Closure with `{$name}`, Rocker
  with `@name`, gets `signal-name-expected` on an attribute that takes a signal name. A setting
  for your engine's delimiters would cure that one rule, in two editors, for engines nobody has
  reported using. The form that works today gives no finding for any of them:
  `<span data-value="{$name}" data-text="el.dataset.value"></span>`.
- **A runtime mode that refuses unknown signals.** It would catch the same drift that
  [`signalDrift`](/analysis/#signals-the-pages-never-declare) catches without a request in flight, and it fails every handler the
  moment any page gains a signal. If you want it anyway it is your codec's setting, not ours:
  `KotlinxSignalsCodec(json = Json { ignoreUnknownKeys = false })`.
- **Simulating latency or a dropped connection in the Stream Inspector.** The inspector is a
  client inside the editor, not the browser, so slowing it down says nothing about how the
  Datastar client copes; the browser's own throttling does that properly. Cutting a stream off to
  see whether the *server* notices is the useful half, and the Stop button already does it.
- **An `ElementsRenderer` port.** The 0.1.0 roadmap planned one for 0.3: template engines behind
  an interface, configured once, rather than called at each site. Every release since went past it
  and the argument got weaker each time. It would buy no new ability, only move `pebble.render(...)`
  from the call site into a configuration, and it would cost a module per engine to version and
  keep in step. Worse, it would make the engines we wrote adapters for first-class and everything
  else a thing you glue together yourself, when today any engine works, including one you wrote
  yesterday, because Streamlord only ever wanted a `String`.
- **A typed expression in the DSL.** An earlier version of this page planned that
  expression-valued attributes would stop taking a bare `String` and take a type only the
  expression helpers build, so that `dataText(userName)` would not compile. Set aside: it would
  have rewritten every `dataText("$count * 2")` in every project to guard against a mistake few
  make, broken the one API the documentation leads with, and done nothing for templates, where
  the compiler never sees the markup. The escape hatch for an expression written by hand would
  have had to exist, and the hazard would have lived on inside it. The
  [diagnostic above](#values-from-outside-in-the-dsl), with [its other half](#values-from-outside-in-templates), covers all three styles
  without a change to the SDK.
- **Escaping on the way out of the DSL.** kotlinx.html escapes text and attribute values already.
  What it cannot do is refuse a value in an expression position, which is
  [its own entry](#values-from-outside-in-the-dsl) rather than a second escaping layer.

## Open questions

One thing is undecided: whether the starter template is a repository of its own, or the `demo`
module with a page on how to copy it. The first has the button, and the second cannot fall behind.

If you have an opinion on any of it, or use an engine or a pattern the list sets aside, the
[issue tracker](https://github.com/MarkusAugust/streamlord/issues) is the place for it.
