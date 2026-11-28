---
title: "The analysis"
description: "The check your editor runs, as a library: one test over src/main/kotlin, a signal no page declares, and the same verdict behind a route."
---

Datastar lives inside attribute values and inside Kotlin strings, where no compiler looks.
`streamlord-analysis` reads them. It is the check both [editors](/editors/) run as you type,
written once as a Kotlin library, so the same verdict can fail a build in CI where nobody has an
editor open.

It catches what compiles and still does nothing in the browser: a signal Kotlin interpolated, a
modifier written with a dot, an attribute one letter from a real one, a signal a handler reads
that no page declares. The [$ trap](/dollar-trap/) is the best known of them.

Take it where your tests can see it, and nowhere else:

```kotlin sample=none
dependencies {
    testImplementation(
        "io.github.markusaugust.streamlord:streamlord-analysis:0.23.0",
    )
}
```

## A test over your own sources

The editors catch an interpolated signal as you type. CI does not have your editor. The
analysis takes a string:

```kotlin sample=test
@Test
fun `an interpolated signal is an error`() {
    val source = """dataOnClick("${'$'}count++")"""

    val issue =
        Analyzer()
            .analyzeKotlin(source)
            .single { it.code == IssueCode.KOTLIN_INTERPOLATION }

    assertEquals(Severity.ERROR, issue.severity)
    assertTrue(issue.fixes.isNotEmpty(), "the analysis offers a fix")
}
```

Point it at your own sources and it becomes a test that no markup in the project ships a
swallowed expression:

```kotlin sample=test
@Test
fun `markup holds`() = Analyzer().checkProject()
```

`checkProject` reads the project under `src/main` and fails with every finding on a line of its
own, written as a compiler writes them. It reads the Kotlin files and the HTML and template files
beside them, each as the editors read that kind of file, leaving out hidden folders and those
named `build`, `node_modules`, `dist`, `out` or `target`. Hand it another folder as `root` where
the sources lie elsewhere; a folder that is not there fails too, since a check that read nothing
would pass for ever.

Each file is told what the others declare. A `const val` counts when another file can see it, so
not a private one, and when no file declares the same name as something else, a `val` with a
getter for one. The test gives the verdict VS Code gives. It is milder than IntelliJ, which knows
the type of every value and not only what the text shows, and so warns on some values this test
lets through.

For the findings themselves, `analyzeProject` returns them, the warnings and hints among them:

```kotlin sample=test
@Test
fun `no source file ships markup the analysis calls unsafe`() {
    val failures = Analyzer().analyzeProject(java.io.File("src/main")).failures()

    assertTrue(failures.isEmpty(), failures.joinToString("\n") { it.format() })
}
```

Among them are the two an editor gives from the whole project: a signal a file reads that none
defines (`unknown-signal`), and one the server reads that no page declares
(`signal-never-declared`). Both are warnings and fail no build, since a signal can be defined
where the analysis does not look.

`failures()` keeps the errors: an interpolated signal, an expression that does not parse, and an
`interpolate(...)` call that throws when it runs, with a `%s` too many or too few
(`interpolate-placeholders`) or a value it is known to refuse where it lands
(`unsafe-interpolation`). It keeps the `unsafe-interpolation` warnings too: a Kotlin template that
writes a value into an HTML string where escaping cannot save it, a warning only because the text
alone cannot tell a number from a string. The same code is a hint where the value is most likely
safe, `colspan=$n` with an `Int` `n`, or `<h$level>`, and a hint does not fail a build.
[Why values are refused](/why-values-are-refused/#the-editors-rule-at-run-time) has what each code means.

A value written into an HTML string where escaping would have been enough is a hint, or a warning
for a `String` and for markup outside element text, and fails nothing: it is yours to write. A project that wants none of them asks for it:

```kotlin sample=test
@Test
fun `no value reaches a page without its mark`() = Analyzer().checkProject(strict = true)
```

With `strict`, the check fails on those warnings too, as `failures(strict = true)` keeps them.
Under `interpolate-template`: a value left without its `+` in the block of `interpolate`, one
written as a template into its format, and markup held as a `String` that `interpolate` would print
as text. Under `unescaped-interpolation`: a `String`, or markup outside element text, in an HTML
string that is not `interpolate`'s. And under `kotlin-interpolation`: a value written with a bare
dollar into a `data-*` expression of an HTML string, `data-text="$name"`, which may be the server's
value or a signal Kotlin swallowed. A value that is meant to stand as it is says so by its type,
`Html`, or by `Trusted(...)`. A hint still fails nothing.

`format()` writes each finding as `src/main/kotlin/Page.kt:12:5: error: ... [kotlin-interpolation]`,
the form IDEs and CI logs turn into a link to the line; `line` and `column` give the place alone.
For a single string, `issue.format(path, source)` does the same and `position(source)` gives the
line and column.

`analyzeHtml(source)` does for template and HTML files what `analyzeKotlin` does for Kotlin,
checking attributes and expressions; the id and completeness rules belong to `validateMarkup`. Both
return a list of `Issue`, each carrying the range it covers as `start` and `end`, a `severity`, a
`code` from the enum `IssueCode`, a `message`, its quick fixes and, where the Datastar reference
has a page for it, a `link`, which is exactly what the two editors render.

## Signals the pages never declare

A handler reads signals into a type. The pages declare them in markup. Nothing holds the two
together, so a rename that reaches one and not the other compiles, deploys, and hands the handler
a default on every request without a word.

`signalDrift` compares them. It wants the whole project, because the page that declares a signal
is almost never the file that reads it:

```kotlin sample=test
@Test
fun `every signal a handler reads is declared by a page`() {
    fun files(dir: String, extension: String) =
        java.io.File(dir).walkTopDown().filter { it.extension == extension }

    val facts = buildMap {
        files("src/main/kotlin", "kt").forEach {
            val source = it.readText()
            put(it.path, collectSignalFacts(Source(source, SourceLanguage.KOTLIN)))
        }
        files("src/main/resources/templates", "html").forEach {
            val source = it.readText()
            put(it.path, collectSignalFacts(Source(source, SourceLanguage.HTML)))
        }
    }

    val report = signalDrift(facts)

    // An empty result means nothing if the check recognised no reads at all.
    assertTrue(report.read.isNotEmpty(), "no reads found; are the paths right?")
    // A page declared from a value whose names only its codec knows counts every read as declared.
    assertEquals(emptySet(), report.declaredByCodec)
    assertEquals(emptyMap(), report.issues)
}
```

Assert on both. `report.issues` being empty is the good answer only when `report.read` is not, because
a check that matched nothing reports exactly the same empty map as a project in perfect order. That
is not hypothetical: the first version of this check called a 45-file corpus clean because its
pattern for a signals class did not allow a modifier before `class`, so every `@Serializable public
data class` in it was invisible.

Give it every file that declares markup, whatever the markup is written in: Kotlin strings, the
DSL, a template, an Astro page. A file it never sees is a file whose declarations cannot count,
and a missing declaration is what the check reports.

A page declared from a class, `dataSignals(codec.toJsonValue(SearchSignals()))`, declares that
class's properties, and the check reads them; it names the class from the constructor, a type
argument, or the type of a variable the file declares. A `@Serializable` class's properties go by
their `@SerialName`. Any other class is read as Jackson writes it: a public constructor property
goes by its name or by its `@JsonProperty`, and one under `@JsonIgnore` is left out. A Jackson class
with names outside its constructor, in a body or a supertype, or under `@JsonIgnoreProperties`,
`@JsonAlias` or a property's `access`, is left to the codec.

Where the names are the codec's alone, every read counts as declared and the check reports
nothing anywhere: a class under `@JsonNaming`, a file that does not say which class it is, as with
`toJsonValue(load())` or a parameter typed `JsonObject`, and a project that sets a naming strategy.
The check finds a strategy in code, Jackson's `PropertyNamingStrategies` or kotlinx's
`namingStrategy`, and in Spring's settings, `spring.jackson.property-naming-strategy` in an
`application.yml`, `.yaml` or `.properties`. Give it those files as
`Source(text, SourceLanguage.SETTINGS)`; `checkProject` and both editors read them on their own.
A strategy set in Java code is not seen, since the check reads no Java.

A Jackson class a handler reads is not judged either where the project writes signals whose names
are known only at run time: a page whose `data-signals` a template writes, such as Thymeleaf's
`th:data-signals="${signals}"` or Pebble's `data-signals="{{ signals | raw }}"`, `dataSignals(json)`
with JSON text, or a handler that patches JSON text. A `@Serializable` class and a lookup such as
`signals.string("query")` are judged all the same.
`report.declaredByCodec` names what turned the check off, which is why the test above asserts it
is empty. A property counts as declared
even when the page writes it as `null`, which the client does not store, so give a signal the
page must hold a value.

It reports one direction only. A signal the pages declare and nobody reads is harmless by
construction, since it sits in the browser's store and comes back untouched. A signal a handler
reads that nothing declares is always a mistake, and that is the `signal-never-declared` warning,
pointing at the property or the lookup that will never see a value. Both editors show the same
warning as you type, judged against the files of the project: in VS Code with
`streamlord.diagnostics.unknownSignals`, and in IntelliJ with its counterpart, the inspection
Streamlord › Unknown signals.

Only classes something actually reads signals into are examined, so the rest of your
`@Serializable` classes are left alone. A read names a class the way Kotlin does, by an import,
the file's own package or a star import, so another `Form` elsewhere in the project is not judged
by it, and a name that could mean two classes is not judged at all. A handler that patches a
class, `sse.patchSignals(Form(...))` or `call.respondSignals(form)`, declares its properties as a
page does, and so does a map of literal keys; a read in a comment or a string is no read.

The check sees only what it is given. A signal set by a server patch whose class or keys the
file does not write down, such as `patchSignals(json)` with a string built elsewhere, or declared
by pages outside the project, such as a service opened alone whose pages live in another
repository or folder, is warned on though the browser has it. In the editors, open the folder
that holds both, or turn the check off: the setting `streamlord.diagnostics.unknownSignals` in
VS Code, or the inspection Streamlord › Unknown signals in IntelliJ, where one warning can
also be suppressed from its Alt+Enter menu.

## The same check, behind a route

The analysis takes a string, so it judges what a reader pastes as readily as what CI reads from
disk. The service behind this site does that at `/judge`, and the route below is the heart of
it: the paste arrives as the `source` signal, is read as a template when it starts with `<` and
as Kotlin otherwise, and the verdict is patched into the page with each fix as a button. The analysis is a lexer and a parser
over the paste, so it runs on `Dispatchers.Default` and leaves the server's threads to the
connections:

```kotlin sample=ktor-routing
post("/judge") {
    val source = call.readSignals().string("source") ?: ""
    if (source.encodeToByteArray().size > 1024) {
        call.respondDatastar {
            patchElements(
                "<p>The judge reads at most 1 KiB of UTF-8.</p>",
                selector = "#verdict",
                mode = ElementPatchMode.INNER,
            )
        }
        return@post
    }

    val issues =
        withContext(Dispatchers.Default) {
            val analyzer = Analyzer()
            if (source.trimStart().startsWith("<")) {
                analyzer.analyzeHtml(source)
            } else {
                analyzer.analyzeKotlin(source)
            }
        }

    call.respondDatastar {
        patchElements(selector = "#verdict", mode = ElementPatchMode.INNER) {
            if (issues.isEmpty()) p { +"Nothing to fix." }
            ul {
                // Each button carries the whole paste again, so the first
                // eight findings are the answer, with two fixes each and
                // eight buttons in all; the rest is a count.
                var buttons = 8
                issues.take(8).forEach { issue ->
                    li {
                        +"${issue.severity.name.lowercase()}: ${issue.message}"
                        issue.fixes.take(minOf(2, buttons)).forEach { fix ->
                            buttons--
                            // set() escapes the fixed text as a JS literal.
                            val fixed = set("source", fix.apply(source))
                            button { dataOnClick(fixed); +fix.title }
                        }
                    }
                }
                if (issues.size > 8) li { +"and ${issues.size - 8} more" }
            }
        }
    }
}
```

A `Fix` is a range replacement, so `fix.apply(source)` is the text the field should hold next, not
`fix.text`, which is the helper call without the line it belongs to. The limit counts bytes of
UTF-8, as the plugin's does, so the two limits are in the same unit.

The page binds the field and asks again whenever `source` changes, so the keyboard and the fix
buttons reach the judge the same way. `data-on-signal-patch` with a filter is what does that, and
the debounce is what keeps a paste from being judged one keystroke at a time:

```html
<section
  data-signals="{source: ''}"
  data-on-signal-patch__debounce.300ms="@post('/judge')"
  data-on-signal-patch-filter="{include: /^source$/}"
>
  <textarea data-bind:source></textarea>
  <div id="verdict"></div>
</section>
```

`data-signals` has to stand before `data-on-signal-patch` on the same element: in the other order
the client sees `source` arrive and posts once on load.

Hold the limit on the server, as above, and set the plugin's `maxSignalsSize` a little above it, so
a body that could never be a legitimate paste is never read into memory: a declared length above
the limit is refused on the headers, and a body that declares none is read up to the limit and no
further. The connection still drains the rest, since the engine keeps it for the next request;
what the limit bounds is the memory, not the bytes on the wire. Read the paste, judge it and
answer; do not log it and do not keep it, in an error message least of all. The `StatusPages`
handlers on [Security](/security/#bounded-input) keep Ktor's own messages out of the body as well.
