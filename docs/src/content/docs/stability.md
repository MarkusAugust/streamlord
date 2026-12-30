---
title: "What 1.0 promises"
description: "What stays the same through every 1.x release, what is left out, and what to do when you upgrade."
---

> *I swear to little. What I swear to, I hold.*
>
> Gorvek of Bonereach

Until 1.0.0, any release may break your code, a release candidate such as 1.0.0-rc1 included.
The [changelog](/changelog/) says what each one asks of you.

From 1.0.0, every 1.x release keeps what this page lists. A minor release adds things, and a patch
release fixes them. Only 2.0 may change or remove what is listed here. Before 2.0 removes
something, a 1.x release marks it `@Deprecated` with a `ReplaceWith`, so IntelliJ offers the change
for you.

## What stays the same

### The Kotlin API

Code that compiles against 1.0 compiles against every 1.x, with a Kotlin that release supports. A
jar built against 1.0 runs with any 1.x on the class path, so a library built on Streamlord does not
have to be released again.

That holds for every public declaration in these modules, parameter names included, since a call
may name them:

| Module | What it is |
|---|---|
| `streamlord-core` | events, responses and the stream |
| `streamlord-ktor` | the Ktor plugin |
| `streamlord-spring` | Spring MVC and WebFlux |
| `streamlord-kotlinx-html` | the Datastar attributes in the kotlinx.html DSL |
| `streamlord-kotlinx-html-datastar-pro` | the Pro attributes and actions |
| `streamlord-json-kotlinx` | signals through kotlinx.serialization |
| `streamlord-json-jackson` | signals through Jackson 3 |
| `streamlord-json-jackson2` | signals through Jackson 2 |
| `streamlord-test` | test helpers |
| `streamlord-analysis` | `Analyzer`, `checkProject`, `analyzeProject(File)`, `failures`, `Issue`, `ProjectIssue`, `IssueCode` and `Severity` |

`streamlord-bom` holds them at one version. Name the BOM and only the BOM's version changes when
you upgrade, as [Install](/install/) shows.

A minor release may add declarations. Where a function gains a parameter, its old form stays too,
so code built against the old one still runs.

An enum may gain entries in a minor release: a new `IssueCode` with a new check, a new
`ElementPatchMode` with a newer Datastar. Give a `when` over a Streamlord enum an `else` branch.

Two interfaces are yours to implement: `DatastarStream`, for a stream of your own, such as one that
keeps what a test sends, and `SignalsCodec`, for a JSON library Streamlord has no module for. Only
`send`, `comment` and `codec` of `DatastarStream`, and `encode` and `decode` of `SignalsCodec`, are
abstract. A member either of them gains in 1.x comes with a body, so a class of yours compiles and
runs with every 1.x as it is. The other interfaces are sealed, and only Streamlord implements them.

Every build of Streamlord compares the public API with a recorded copy of it, and fails where the
two differ. A change to the API is therefore a change to that copy too, and it is reviewed with the
code. That catches what would break code already built, such as a default parameter added to a
public function. A renamed parameter is caught by review alone.

### What is sent to the browser

For each call, a 1.x release sends the events and data lines Datastar expects, with the same
meaning. The bytes may differ between releases, in the order of lines or in comments, so a test
should compare events, as the helpers in `streamlord-test` do, and not bytes.

Each release names the Datastar version it speaks; today that is 1.0.5. A newer Datastar 1.x may
come in a minor release, and a Datastar 2 that changes what is sent comes in Streamlord 2.0.
[Patch modes and the wire](/protocol/) shows what each call writes.

### The check in your build

These names keep their meaning through 1.x:

| Where | What |
|---|---|
| Gradle | the plugin id `no.sobernetics.streamlord`, the task `streamlordCheck` that `check` runs and its `--fix`, the task `streamlordExplain --code`, and `prefix`, `maxHeapSize` and `program` in `streamlord { }` |
| Maven | the plugin `streamlord-check` with the goals `check` and `explain`, `<prefix>`, `<maxHeapSize>` and `<skip>` in its `<configuration>`, and `-Dstreamlord.prefix`, `-Dstreamlord.maxHeapSize`, `-Dstreamlord.skip`, `-Dstreamlord.fix` and `-Dstreamlord.code` |
| The report | `build/reports/streamlord/main.txt` and `main.jsonl` with Gradle, `target/streamlord/main.txt` and `main.jsonl` with Maven |
| Each finding | one line, `path:line:column: severity: message [code]`, and in `main.jsonl` one JSON object to a line with the fields [Coding agents](/coding-agents/#findings-as-json) lists; a field may be added |

Every code on [Editor messages](/messages/), such as `unsafe-interpolation`, keeps its name and
what it reports. Each code stays under the same IntelliJ inspection, and `@Suppress` in Kotlin and
`<!--suppress ... -->` in markup take that inspection's name, so one you write today silences the
same findings in every 1.x:

| `@Suppress` name | Codes |
|---|---|
| `KotlinInterpolationInspection` | `kotlin-interpolation`, `unsafe-interpolation`, `value-as-expression` |
| `DatastarExpressionInspection` | `expression-syntax`, `empty-expression`, `one-value`, `unknown-action`, `action-space`, `pro-action`, `signal-kebab`, `literal-rewritten`, `signal-not-read`, `statement-split`, `scope-name`, `bare-name`, `unknown-option`, `option-value`, `action-arity`, `action-argument`, `fetch-event-type` |
| `DatastarAttributeInspection` | `unknown-attribute`, `unknown-modifier`, `modifier-args`, `missing-key`, `unexpected-key`, `wrong-element`, `signal-name-expected`, `unexpected-value`, `missing-value`, `key-and-value`, `missing-key-or-value`, `pro-attribute`, `prefix-mismatch`, `indicator-without-action`, `indicator-order`, `indicator-loop`, `indicator-shared`, `indicator-invalid-form`, `show-with-hidden`, `repeated-attribute`, `signal-name`, `computed-value`, `object-expected`, `unknown-event`, `filter-pattern`, `signal-null`, `missing-nonce`, `invalid-nonce`, `unneeded-unsafe-eval` |
| `UnknownSignalInspection` | `unknown-signal`, `signal-never-declared`, `signal-property-renamed` |
| `DatastarKeyCaseInspection` | `key-case`, `key-case-wire`, `signal-name-hyphen`, `attribute-name-case`, `key-refused` |
| `StreamlordMarkupInspection` | `mode-needs-selector`, `selector-without-transition`, `blank-selector`, `selector-newline`, `selector-element`, `script-close`, `event-refused`, `stray-template-end` |

The wording of a message may change in any release. Match on the code, never on the text.

**A minor release may add a check that fails a build that passed before,** or raise a code from
warning to error. A check is added because it finds real mistakes, and holding it back for 2.0
would leave those in your code. When you upgrade, fix what it finds, or silence one place with
`@Suppress` or `<!--suppress ... -->`. If it reports code that does the right thing in the browser,
that is a defect in Streamlord, and its fix comes in a patch release. Silence that place until then,
and [open an issue](https://github.com/MarkusAugust/streamlord/issues).

### The editors

The IntelliJ and VS Code plugins have version numbers of their own. From the editor releases that
come out with Streamlord 1.0, these keep their names and what they mean:

- the VS Code settings whose names start with `streamlord.`,
- the IntelliJ settings under **Settings | Tools | Streamlord**,
- the Stream Inspector's files in `.streamlord/`.

Commit `.streamlord/inspector.json` and share it across editor releases. Keep
`.streamlord/env.json` out of version control, as [Editors and CI](/editors/) says: its headers may
hold tokens.

### The versions you need

| | Through all of 1.x | May rise in a minor release |
|---|---|---|
| JDK | 17 | no |
| Ktor | 3 | from 3.0 |
| Spring Boot | 4 | from 4.1 |
| Kotlin | | from 2.3 |
| Gradle and Maven, for the check | | from Gradle 8.8 and Maven 3.9 |

Ktor 4 or Spring Boot 5 may be supported in a minor release, as long as Ktor 3 and Spring Boot 4
still work. The oldest Kotlin is the one the oldest supported Spring Boot manages. Each rise in the
right-hand column has a line under **Breaking changes** in the changelog.

## What is not promised

### API marked as internal

Some public declarations are there for Streamlord's own modules and not for your code: the
adapters' ports `IncomingRequest` and `SseSink`, the SSE reader and decoder, the JSON parser, and
most of `streamlord-analysis`. They carry `@InternalStreamlordApi` and may change in any release.
Your code does not compile if it uses one:

```text
e: Probe.kt:5:17 Shared between Streamlord's own modules and not meant for application code; it may change in any release.
```

Do not opt in to get past it. If you need something only an internal declaration does, open an
issue and say what you are building.

### Calls from Java

The promise covers Kotlin code. Streamlord is written for Kotlin, with suspend functions, inline
functions and default parameters, and much of it cannot be called from Java at all. What can be
called from Java may change shape in a minor release.

### `streamlord-check` started on its own

The jar the Gradle and Maven plugins start has a command line, but it is for the plugins alone. Run
the check through a plugin, and its options are the ones in the table above.

### Fixes in older releases

Fixes come in the newest 1.x release only. Since nothing on this page changes within 1.x, moving
up to it is meant to be safe.

## Upgrade within 1.x

1. Change the version of `streamlord-bom`, and of the Gradle or Maven plugin if you use it.
2. Read the release's entry in the [changelog](/changelog/).
3. Run your build. If a new check finds something, fix it, or silence that place with `@Suppress`.
