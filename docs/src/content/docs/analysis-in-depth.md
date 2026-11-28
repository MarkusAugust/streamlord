---
title: "The analysis in depth"
description: "What the signal drift check reads and cannot see, and the analysis running behind a route."
---

[Check your markup in CI](/analysis/) shows the tests you need. This page holds what sits behind
the signal check: a walk you write yourself when `analyzeProject` does not look where your files
are, what the check reads and cannot see, and the analysis running behind a route of a Ktor
service.

## A walk over your own folders

`analyzeProject` reads `src/main`. Where your pages live elsewhere, `signalDrift` compares the
signals directly. It wants the whole project, because the page that declares a signal is almost
never the file that reads it:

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

## What the drift check reads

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
as Kotlin otherwise, and the result is patched into the page with each fix as a button. The analysis is a lexer and a parser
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

