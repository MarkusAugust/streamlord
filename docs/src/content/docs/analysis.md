---
title: "Check your markup in CI"
description: "Run the check your editor runs as a test, so CI fails on a swallowed expression or a signal no page declares."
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

Assert on both: `report.issues` being empty is the good answer only when `report.read` is not,
because a check that matched nothing reports the same empty map as a project in perfect order.
It reports one direction only. A signal the pages declare and nobody reads is harmless, and one a
handler reads that nothing declares is the `signal-never-declared` warning, which both editors
show as you type. [What the check reads and what it cannot see](/analysis-in-depth/#what-the-drift-check-reads)
lists the cases, and [the same check behind a route](/analysis-in-depth/#the-same-check-behind-a-route)
shows it judging a paste on this site.
