---
title: "Editors and CI"
description: "The VS Code extension and the IntelliJ plugin catch Datastar mistakes as you type, and the same check runs as a test in CI."
lengthException: "the note that the Gradle plugin waits for approval; both go when the Plugin Portal has it"
---

Datastar code lives in HTML attributes and Kotlin strings, which the compiler does not read, so a
mistake shows up only in the browser, as a page that does nothing. Streamlord's editor plugins read
them as you type:

```kotlin sample=none
// Marked: Kotlin fills in $count, so the browser never sees the signal
button { dataOnClick("$count++") }
```

The same check runs in the build, so CI catches what no editor saw.

Both work in a project with Datastar's official SDK for Kotlin too, without the rest of Streamlord.

## Install the plugin

- **VS Code** 1.105 or newer: open Extensions, search for `Streamlord`, and install the one by
  MarkusAugust.
- **IntelliJ IDEA** 2026.1 or newer, Community or Ultimate: open Settings, Plugins, Marketplace,
  search for `Streamlord`, install it, and restart.

For 1.0.0-rc1 the plugins are pre-releases. In VS Code, choose Switch to Pre-Release Version; in
IntelliJ IDEA, add
`https://plugins.jetbrains.com/plugins/list?channel=eap&pluginId=io.github.markusaugust.streamlord`
under Manage Plugin Repositories.

<!--
  The publishers' own marks, in their own colours, inline rather than a shields.io badge, which
  would be two third-party requests per view, in colours that fight the palette, at a width the
  page cannot reserve. Unmodified but for prefixed ids: two logos would otherwise both define a
  gradient "a", and the second would win. Each links to its publisher's listing and nothing else.
-->
<div class="marketplaces">
  <a
    class="marketplace"
    href="https://marketplace.visualstudio.com/items?itemName=MarkusAugust.streamlord"
  >
    <svg class="marketplace__mark" aria-hidden="true" focusable="false" viewBox="0 0 100 100" fill="none" xmlns="http://www.w3.org/2000/svg">
<mask id="vsc-mask0" mask-type="alpha" maskUnits="userSpaceOnUse" x="0" y="0">
<path fill-rule="evenodd" clip-rule="evenodd" d="M70.9119 99.3171C72.4869 99.9307 74.2828 99.8914 75.8725 99.1264L96.4608 89.2197C98.6242 88.1787 100 85.9892 100 83.5872V16.4133C100 14.0113 98.6243 11.8218 96.4609 10.7808L75.8725 0.873756C73.7862 -0.130129 71.3446 0.11576 69.5135 1.44695C69.252 1.63711 69.0028 1.84943 68.769 2.08341L29.3551 38.0415L12.1872 25.0096C10.589 23.7965 8.35363 23.8959 6.86933 25.2461L1.36303 30.2549C-0.452552 31.9064 -0.454633 34.7627 1.35853 36.417L16.2471 50.0001L1.35853 63.5832C-0.454633 65.2374 -0.452552 68.0938 1.36303 69.7453L6.86933 74.7541C8.35363 76.1043 10.589 76.2037 12.1872 74.9905L29.3551 61.9587L68.769 97.9167C69.3925 98.5406 70.1246 99.0104 70.9119 99.3171ZM75.0152 27.2989L45.1091 50.0001L75.0152 72.7012V27.2989Z" fill="white"/>
</mask>
<g mask="url(#vsc-mask0)">
<path d="M96.4614 10.7962L75.8569 0.875542C73.4719 -0.272773 70.6217 0.211611 68.75 2.08333L1.29858 63.5832C-0.515693 65.2373 -0.513607 68.0937 1.30308 69.7452L6.81272 74.754C8.29793 76.1042 10.5347 76.2036 12.1338 74.9905L93.3609 13.3699C96.086 11.3026 100 13.2462 100 16.6667V16.4275C100 14.0265 98.6246 11.8378 96.4614 10.7962Z" fill="#0065A9"/>
<g filter="url(#vsc-filter0_d)">
<path d="M96.4614 89.2038L75.8569 99.1245C73.4719 100.273 70.6217 99.7884 68.75 97.9167L1.29858 36.4169C-0.515693 34.7627 -0.513607 31.9063 1.30308 30.2548L6.81272 25.246C8.29793 23.8958 10.5347 23.7964 12.1338 25.0095L93.3609 86.6301C96.086 88.6974 100 86.7538 100 83.3334V83.5726C100 85.9735 98.6246 88.1622 96.4614 89.2038Z" fill="#007ACC"/>
</g>
<g filter="url(#vsc-filter1_d)">
<path d="M75.8578 99.1263C73.4721 100.274 70.6219 99.7885 68.75 97.9166C71.0564 100.223 75 98.5895 75 95.3278V4.67213C75 1.41039 71.0564 -0.223106 68.75 2.08329C70.6219 0.211402 73.4721 -0.273666 75.8578 0.873633L96.4587 10.7807C98.6234 11.8217 100 14.0112 100 16.4132V83.5871C100 85.9891 98.6234 88.1786 96.4586 89.2196L75.8578 99.1263Z" fill="#1F9CF0"/>
</g>
<g style="mix-blend-mode:overlay" opacity="0.25">
<path fill-rule="evenodd" clip-rule="evenodd" d="M70.8511 99.3171C72.4261 99.9306 74.2221 99.8913 75.8117 99.1264L96.4 89.2197C98.5634 88.1787 99.9392 85.9892 99.9392 83.5871V16.4133C99.9392 14.0112 98.5635 11.8217 96.4001 10.7807L75.8117 0.873695C73.7255 -0.13019 71.2838 0.115699 69.4527 1.44688C69.1912 1.63705 68.942 1.84937 68.7082 2.08335L29.2943 38.0414L12.1264 25.0096C10.5283 23.7964 8.29285 23.8959 6.80855 25.246L1.30225 30.2548C-0.513334 31.9064 -0.515415 34.7627 1.29775 36.4169L16.1863 50L1.29775 63.5832C-0.515415 65.2374 -0.513334 68.0937 1.30225 69.7452L6.80855 74.754C8.29285 76.1042 10.5283 76.2036 12.1264 74.9905L29.2943 61.9586L68.7082 97.9167C69.3317 98.5405 70.0638 99.0104 70.8511 99.3171ZM74.9544 27.2989L45.0483 50L74.9544 72.7012V27.2989Z" fill="url(#vsc-paint0_linear)"/>
</g>
</g>
<defs>
<filter id="vsc-filter0_d" x="-8.39411" y="15.8291" width="116.727" height="92.2456" filterUnits="userSpaceOnUse" color-interpolation-filters="sRGB">
<feFlood flood-opacity="0" result="BackgroundImageFix"/>
<feColorMatrix in="SourceAlpha" type="matrix" values="0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 127 0"/>
<feOffset/>
<feGaussianBlur stdDeviation="4.16667"/>
<feColorMatrix type="matrix" values="0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0.25 0"/>
<feBlend mode="overlay" in2="BackgroundImageFix" result="effect1_dropShadow"/>
<feBlend mode="normal" in="SourceGraphic" in2="effect1_dropShadow" result="shape"/>
</filter>
<filter id="vsc-filter1_d" x="60.4167" y="-8.07558" width="47.9167" height="116.151" filterUnits="userSpaceOnUse" color-interpolation-filters="sRGB">
<feFlood flood-opacity="0" result="BackgroundImageFix"/>
<feColorMatrix in="SourceAlpha" type="matrix" values="0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 127 0"/>
<feOffset/>
<feGaussianBlur stdDeviation="4.16667"/>
<feColorMatrix type="matrix" values="0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0.25 0"/>
<feBlend mode="overlay" in2="BackgroundImageFix" result="effect1_dropShadow"/>
<feBlend mode="normal" in="SourceGraphic" in2="effect1_dropShadow" result="shape"/>
</filter>
<linearGradient id="vsc-paint0_linear" x1="49.9392" y1="0.257812" x2="49.9392" y2="99.7423" gradientUnits="userSpaceOnUse">
<stop stop-color="white"/>
<stop offset="1" stop-color="white" stop-opacity="0"/>
</linearGradient>
</defs>
</svg>
    <span class="marketplace__where">VS Code Marketplace</span>
    <code class="marketplace__id">MarkusAugust.<wbr>streamlord</code>
  </a>

  <a class="marketplace" href="https://plugins.jetbrains.com/plugin/34587-streamlord">
    <svg class="marketplace__mark" aria-hidden="true" focusable="false" viewBox="0 0 180 180" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><linearGradient id="jb-a" gradientUnits="userSpaceOnUse" x1="32.64" x2="82.77" y1="61.16" y2="85.54"><stop offset=".21" stop-color="#fe2857"/><stop offset="1" stop-color="#293896"/></linearGradient><linearGradient id="jb-b" gradientUnits="userSpaceOnUse" x1="17.38" x2="82.95" y1="69.86" y2="21.23"><stop offset="0" stop-color="#fe2857"/><stop offset=".01" stop-color="#fe2857"/><stop offset=".86" stop-color="#ff318c"/></linearGradient><linearGradient id="jb-c" gradientUnits="userSpaceOnUse" x1="74.17" x2="160.27" y1="21.58" y2="99.76"><stop offset=".02" stop-color="#ff318c"/><stop offset=".21" stop-color="#fe2857"/><stop offset=".86" stop-color="#fdb60d"/></linearGradient><linearGradient id="jb-d" gradientUnits="userSpaceOnUse" x1="155.46" x2="55.07" y1="89.8" y2="158.9"><stop offset=".01" stop-color="#fdb60d"/><stop offset=".86" stop-color="#fcf84a"/></linearGradient><path d="m81.56 83.71-41.35-35a15 15 0 1 0 -14.47 25.7h.15l.39.12 52.16 15.89a3.53 3.53 0 0 0 1.18.21 3.73 3.73 0 0 0 1.93-6.91z" fill="url(#jb-a)"/><path d="m89.85 25.93a10.89 10.89 0 0 0 -16.85-9.18l-50.5 30.66a15 15 0 1 0 17.9 24l45.27-36.89.36-.3a10.93 10.93 0 0 0 3.82-8.29z" fill="url(#jb-b)"/><path d="m163.29 92-76.62-73.79a10.91 10.91 0 1 0 -14.81 16l.14.12 81.4 68.58a7.36 7.36 0 0 0 12.09-5.65 7.39 7.39 0 0 0 -2.2-5.26z" fill="url(#jb-c)"/><path d="m165.5 97.29a7.35 7.35 0 0 0 -11.67-6l-92.71 45.3a15 15 0 1 0 15.48 25.59l85.73-58.84a7.35 7.35 0 0 0 3.17-6.05z" fill="url(#jb-d)"/><path d="m60 60h60v60h-60z"/><g fill="#fff"><path d="m66.53 108.75h22.5v3.75h-22.5z"/><path d="m65.59 75.47 1.67-1.58a1.88 1.88 0 0 0 1.47.87c.64 0 1.06-.45 1.06-1.32v-5.92h2.58v5.94a3.44 3.44 0 0 1 -.92 2.63 3.52 3.52 0 0 1 -2.57 1 3.84 3.84 0 0 1 -3.29-1.62z"/><path d="m73.53 67.52h7.53v2.19h-5v1.43h4.49v2h-4.45v1.49h5v2.2h-7.6z"/><path d="m84.73 69.79h-2.8v-2.27h8.21v2.27h-2.81v7.09h-2.6z"/><path d="m66.63 80.58h4.42a3.47 3.47 0 0 1 2.55.83 2.09 2.09 0 0 1 .61 1.52 2.18 2.18 0 0 1 -1.45 2.09 2.27 2.27 0 0 1 1.86 2.29c0 1.69-1.31 2.69-3.55 2.69h-4.44zm5 2.89c0-.52-.42-.8-1.18-.8h-1.29v1.64h1.25c.78 0 1.24-.27 1.24-.81zm-.9 2.66h-1.57v1.73h1.62c.8 0 1.24-.31 1.24-.86-.02-.53-.4-.87-1.27-.87z"/><path d="m75.45 80.58h4.15a4.14 4.14 0 0 1 3.05 1 2.92 2.92 0 0 1 .83 2.18 3 3 0 0 1 -1.93 2.89l2.24 3.35h-3l-1.89-2.84h-.87v2.84h-2.6zm4 4.5c.87 0 1.4-.43 1.4-1.12 0-.75-.55-1.13-1.41-1.13h-1.39v2.27z"/><path d="m87.09 80.51h2.5l4 9.44h-2.79l-.67-1.69h-3.63l-.67 1.74h-2.71zm2.28 5.73-1.05-2.65-1.06 2.65z"/><path d="m94 80.55h2.6v9.37h-2.6z"/><path d="m97.56 80.55h2.44l3.37 5v-5h2.57v9.37h-2.27l-3.53-5.14v5.14h-2.58z"/><path d="m106.37 88.53 1.44-1.73a4.86 4.86 0 0 0 3 1.13c.71 0 1.08-.25 1.08-.65 0-.41-.3-.61-1.59-.91-2-.46-3.53-1-3.53-2.93 0-1.74 1.38-3 3.63-3a5.88 5.88 0 0 1 3.85 1.25l-1.25 1.78a4.56 4.56 0 0 0 -2.62-.92c-.63 0-.94.25-.94.6 0 .43.32.62 1.63.91 2.15.47 3.48 1.17 3.48 2.92 0 1.91-1.51 3-3.78 3a6.56 6.56 0 0 1 -4.4-1.45z"/></g><path d="m0 0h180v180h-180z" fill="none"/></svg>
    <span class="marketplace__where">JetBrains Marketplace</span>
    <code class="marketplace__id">io.<wbr>github.<wbr>markusaugust.<wbr>streamlord</code>
  </a>
</div>

## What the plugin does

- **Marks mistakes**, most with a fix a click away: the `$` trap, an expression that does not parse,
  a misspelled attribute or modifier, a value from outside written into a Datastar expression or
  handed to one whole, `dataText(userName)`, a template tag in one, `data-text="'{{ name }}'"`,
  a signal no page defines.
  An expression joined from literals with `+` over several lines is read as the one string it makes,
  and a signal named by a property, `dataBind(SearchSignals::query)`, as one named by a string.
- **Completes** signals, actions, attributes, modifiers and ids. Signals come from the whole
  project. Ids and classes are offered in a selector: `selector = "#"` and `removeElements("#")`
  in Kotlin, `{selector: '#'}` in an action's options.
- **Goes to a signal** with Ctrl+click (⌘+click on macOS), finds its uses, and renames it
  everywhere.
- **Explains** each attribute and action on hover.
- **Shows a live stream** decoded, in the Stream Inspector, opened from the code lens or gutter icon
  beside each route. **Back** and **Forward** by the signal store show the signals as they were
  after each event, and **Live** shows them as they are now. Keep its variables,
  `.streamlord/env.json`, out of version control.

It works in Kotlin, HTML and the template files below, with the engine's tags left unchecked; in
Razor, write Datastar's actions as `@@post(...)`. In Velocity, a `$name` in a Datastar attribute is
read as a signal, which is what the browser gets where Velocity has no value of that name. HTML written by hand in a Kotlin string gets no
marks, completion or go to, and its signals are unknown to the rest of the project, as
[Write markup](/markup/) says; only hovering an action, such as `@get`, shows its documentation there.
Each message links to its entry in [Editor messages](/messages/).

| Engine | Files |
|---|---|
| HTML, Thymeleaf | `.html`, `.htm`, `.xhtml` |
| JTE | `.jte`, `.kte` |
| FreeMarker | `.ftl`, `.ftlh`, `.ftlx` |
| Velocity | `.vm`, `.vtl` |
| Pebble | `.peb`, `.pebble` |
| Twig | `.twig` |
| Jinja | `.jinja`, `.jinja2`, `.j2` |
| Nunjucks | `.njk` |
| Liquid | `.liquid` |
| Mustache, Handlebars | `.mustache`, `.hbs`, `.handlebars` |
| Go templates | `.gohtml`, `.gotmpl`, `.tmpl` |
| Razor | `.cshtml`, `.razor` |
| PHP, Blade | `.php`, `.blade.php` |
| ERB, EJS | `.erb`, `.ejs` |
| Edge, Astro, Svelte, Vue | `.edge`, `.astro`, `.svelte`, `.vue` |

The markup of templates and HTML files is read as the browser builds it, held to Chromium, WebKit
and parse5. A file without `</html>`, `</head>` or `</body>` is a patch, which Datastar parses
inside a `<template>` of its own; a `</template>` in it that ends no `<template>` the file opened
ends Datastar's, and nothing after it is patched in, so nothing after it declares a signal or is
checked, and the `</template>` is warned of as
[`stray-template-end`](/messages/#stray-template-end). Two readings are chosen instead. Markup in
raw text, such as a `<textarea>` or a `<script>`, is text, as the browser reads it, and nothing in it
is checked, but the signals it declares count, since a script may write it into the page. Where the
browsers disagree, the editors follow the HTML standard: Chromium closes less than the standard and
WebKit do at a `</form>` inside a `<template>`.

## Check the same in CI

### With Gradle

The plugin is waiting for approval on the Gradle Plugin Portal, and a build that applies it fails until
it is there. Until then, run the check [as a test](#as-a-test).

Apply the plugin to a Kotlin/JVM project. It needs Gradle 8.8 or newer, run by Java 17 or newer:

```kotlin sample=none
plugins {
    id("no.sobernetics.streamlord") version "1.0.0-rc1"
}
```

`./gradlew check` now checks the Kotlin code, pages and templates of the main source set, every folder in
`src/main` among them. It fails on errors, such as the `$` trap, and on two warnings, `unsafe-interpolation` and
`value-as-expression`, which are values written where escaping cannot make them safe, with one line for each:

```text
2 findings
src/main/kotlin/Page.kt:9:33: error: Datastar expression: Unexpected end of input [expression-syntax]
src/main/kotlin/Page.kt:12:40: warning: Put the value in a data-* attribute and read it from there. ...
```

Each line starts with the file, the line and the column, and says `error` or `warning` as the editors do. Only
what fails the build is listed here. Every other finding is in the report, whose path is below.

Code generated into the build folder is known and not judged. Among pages and templates, folders named `build`, `dist`, `out` or
`target` are left out.

It knows the type of every value, as IntelliJ does: a `String` from another file or a library is told
of, and a number is not. The check runs in a process of its own, and nothing of it reaches your
application's class paths, so a native image is built as before.

Where a message is wrong for your Kotlin code, silence it as in IntelliJ, with `@Suppress` and the
name of the inspection IntelliJ shows it under:

```kotlin sample=none
@Suppress("KotlinInterpolationInspection")
fun FlowContent.openCase(slug: String) = a { dataOnClick("@get('/cases/$slug')") }
```

The build places every `@Suppress` where Kotlin's parser hangs it. VS Code and the check as a test
read the text alone, and place it the same way, which a test holds to Kotlin's parser:

- `@file:Suppress` before the package, for the whole file,
- an annotation that starts a declaration, a parameter or an enum entry,
- one on its own line above a statement,
- one before a single postfix expression, such as
  `@Suppress("KotlinInterpolationInspection") send(html)`, also after `=`, in a `when` branch, and as
  the body of a loop or a one-line `if`: `val page = @Suppress(...) render(q)` and
  `for (q in qs) @Suppress(...) send(q)` silence `render(q)` and `send(q)`.

The expression ends where Kotlin ends it, so `@Suppress(...) div { ... } == span { ... }` silences
the `div` alone.

In HTML and templates, write IntelliJ's comment, with the inspection's name, or several with commas,
or `ALL`. VS Code and the check read it as IntelliJ does: it silences the tag right after it, not
the elements inside that tag, and before the first tag of the file, a doctype not counted, it silences the whole file.

```html
<!--suppress KotlinInterpolationInspection -->
<button data-on:click="@delete('/rows/{{ row.id }}')">Remove</button>
```

Every finding, those that fail nothing among them, is in `build/reports/streamlord/main.txt`, and as
JSON in `build/reports/streamlord/main.jsonl`. If the check
runs out of memory in a large project, raise `maxHeapSize` in `streamlord { }`, which is `512m`. The program
comes from your project's repositories, so one that lets only some groups through must let through
`no.sobernetics.streamlord` and what it needs from Maven Central.

`./gradlew streamlordCheck --fix` makes each fix that is the one right answer and prints the others, and
`./gradlew -q streamlordExplain --code <code>` prints what a code means, with a wrong and a right form.
[Coding agents](/coding-agents/) has both, the JSON, and a hook that runs the check as an agent writes.

### With Maven

Add the check to the build of a Kotlin project. It needs Maven 3.9 or newer, run by Java 17 or newer:

```xml
<plugin>
  <groupId>no.sobernetics.streamlord</groupId>
  <artifactId>streamlord-check</artifactId>
  <version>1.0.0-rc1</version>
  <executions>
    <execution>
      <goals><goal>check</goal></goals>
    </execution>
  </executions>
</plugin>
```

`mvn verify` now runs the same check as [the Gradle plugin](#with-gradle), by type and in a process of its
own, after the code is compiled. `<maxHeapSize>` in the plugin's `<configuration>` sets the memory. `-Dstreamlord.skip` leaves it out of one run, and `<skip>true</skip>` there leaves it out of every run. Every finding is in
`target/streamlord/main.txt`, and as JSON in `target/streamlord/main.jsonl`. `-Dstreamlord.fix` fixes as
`--fix` does, and `mvn -q streamlord:explain -Dstreamlord.code=<code>` explains a code. The pages and templates of a resource folder
are checked whole, whatever its `<excludes>` leave out. A Kotlin file among the resources is not compiled,
so it is not read, with Maven or with Gradle.

### As a test

Without a plugin, the check runs as a test. It reads the text alone, so it knows no
types from other files. Add the analysis to your test dependencies, at the release the BOM from
[Install](/install/) names:

```kotlin sample=none
dependencies {
    testImplementation("no.sobernetics.streamlord:streamlord-analysis")
}
```

Then write one test:

```kotlin sample=test
@Test
fun `markup holds`() = Analyzer().checkProject()
```

`checkProject` reads every Kotlin, HTML and template file under `src/main`, and fails with one line
per mistake. It fails on errors, such as the `$` trap, and on values written where escaping cannot
make them safe. Advice-only warnings and hints do not fail it. It leaves out hidden folders,
`node_modules`, and folders named `build`, `dist`, `out` or `target`, which are read only where they
are packages, below `src/main/kotlin` or `src/main/java`.

### Signals no page declares

A handler can read a signal no page declares: it compiles, and the read gives null, or the
property's default in a signals class. The editors and this test warn:

```kotlin sample=test
@Test
fun `every signal a handler reads is declared by a page`() {
    val never =
        Analyzer()
            .analyzeProject(java.io.File("src/main"))
            .filter { it.issue.code == IssueCode.SIGNAL_NEVER_DECLARED && it.issue.severity == Severity.WARNING }

    assertTrue(never.isEmpty(), never.joinToString("\n") { it.format() })
}
```

`analyzeProject` returns every finding, warnings and hints included. `format()` writes each as
`src/main/kotlin/Page.kt:12:5: error: ...`, which IDEs and CI logs link to the line.

### Check one string

A test can check one source directly:

```kotlin sample=test
@Test
fun `an interpolated signal is an error`() {
    val source = """dataOnClick("${'$'}count++")"""

    val issue =
        Analyzer()
            .analyzeKotlin(source)
            .single { it.code == IssueCode.KOTLIN_INTERPOLATION }

    assertEquals(Severity.ERROR, issue.severity)
}
```

`analyzeHtml` checks the attributes and expressions of an HTML or template string.
