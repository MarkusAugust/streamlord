package io.github.markusaugust.streamlord.probes

import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.Fix
import io.github.markusaugust.streamlord.analysis.IssueCode
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import io.github.markusaugust.streamlord.analysis.ValueAnswer
import io.github.markusaugust.streamlord.analysis.rewriteAt
import io.github.markusaugust.streamlord.core.json.JsonParser
import java.io.File

private const val DOMAIN = "io.github.markusaugust.streamlord.core.domain"
private const val PACKAGE = "io.github.markusaugust.streamlord.probes"

/**
 * The issues whose fixes are compiled and run: those that keep what the string writes, the one that drops Trusted around a
 * value so that it is escaped, and the one that adds an id; a fix for the dollar trap changes the string on purpose.
 */
private val JUDGED =
    setOf(
        IssueCode.UNESCAPED_INTERPOLATION,
        IssueCode.UNSAFE_INTERPOLATION,
        IssueCode.INTERPOLATE_TEMPLATE,
        IssueCode.TRUSTED_OUTSIDE_TEXT,
        IssueCode.MISSING_ID,
    )

/** One function to probe: `fun f(params) = body`, with what the file imports and declares beside it. */
private class Case(
    val name: String,
    val imports: List<String>,
    val declares: String,
    val params: String,
    val body: String,
    /** The fact the editor gives of a value written as one of [written], by the name the matrix has it under. */
    val fact: String?,
    val written: Set<String>,
    val expects: String?,
    val says: List<String>,
    /** What the issues mark, each as written and in order; null for a cell of the matrix, whose table says it. */
    val marks: List<String>?,
)

private fun literal(text: String): String =
    buildString {
        append('"')
        for (c in text) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '$' -> append("\\$")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
        append('"')
    }

private fun probes(file: File): List<Case> =
    JsonParser.parseObject(file.readText()).array("cases")!!.objects().map { c ->
        Case(
            c.string("name")!!,
            listOf("$DOMAIN.Html", "$DOMAIN.Trusted", "$DOMAIN.interpolate") + c.array("imports")?.strings().orEmpty(),
            c.string("declares").orEmpty(),
            c.string("params").orEmpty(),
            c.string("body")!!,
            null,
            emptySet(),
            // A case says all it expects, so that one the analysis says nothing of fails and does not pass unseen.
            c.string("rewrite") ?: error("${c.string("name")}: no rewrite"),
            c.array("says")?.strings().orEmpty(),
            c.array("marks")?.strings() ?: error("${c.string("name")}: no marks"),
        )
    }

/** Every cell of the matrix, built as ValueMatrixTest builds it. */
private fun matrix(file: File): List<Case> {
    val m = JsonParser.parseObject(file.readText())
    val out = ArrayList<Case>()
    for (place in m.array("places")!!.objects()) {
        for (value in m.array("values")!!.objects()) {
            for (form in m.array("forms")!!.objects()) {
                val markup = place.string("markup")!!.let { if (form.boolean("escaped") == true) it.replace("\"", "\\\"") else it }
                out +=
                    Case(
                        "${place.string("name")}, ${value.string("name")}, ${form.string("name")}",
                        listOf("$DOMAIN.Trusted", "$DOMAIN.interpolate") + value.array("imports")?.strings().orEmpty(),
                        value.string("declares").orEmpty(),
                        value.string("type")?.let { "v: $it" }.orEmpty(),
                        form.string("open") + markup.replace("§", form.string("placeholder")!!) + form.string("close"),
                        value.string("kotlinFact") ?: value.string("fact"),
                        setOf("\${v}", "\$\${v}", "v"),
                        null,
                        emptyList(),
                        null,
                    )
            }
        }
    }
    return out
}

private val analyzer = Analyzer()

/** An answer of an editor that the analysis reads as [fact]: the matrix says what the editor knows by the fact itself. */
private fun answerGiving(fact: String): ValueAnswer =
    when (fact) {
        "string" -> ValueAnswer("kotlin.String")
        "nullable-string" -> ValueAnswer("kotlin.String?")
        "number" -> ValueAnswer("kotlin.Int")
        "boolean" -> ValueAnswer("kotlin.Boolean")
        "nullable" -> ValueAnswer("kotlin.Int?")
        "constant" -> ValueAnswer(null, constant = true)
        "markup" -> ValueAnswer("io.github.markusaugust.streamlord.core.domain.Html")
        "trusted" -> ValueAnswer("io.github.markusaugust.streamlord.core.domain.Trusted")
        "unsigned" -> ValueAnswer("kotlin.UInt")
        "other" -> ValueAnswer("com.acme.Html")
        "collection" -> ValueAnswer("kotlin.collections.List<kotlin.String>")
        "open-number" -> ValueAnswer("kotlin.Number")
        else -> error("the matrix names no fact $fact")
    }

/** The object of one case: the function as written, and as each fix and each context action leaves it. */
private fun render(
    n: Int,
    case: Case,
): String {
    val header = case.imports.joinToString("") { "import $it\n" } + "\n"
    val declares = if (case.declares.isEmpty()) "" else case.declares.trimEnd() + "\n"
    val source = header + declares + "fun f(${case.params}) = ${case.body}\n"
    // The matrix names the fact an editor that types the values would bring about; any other case is read by its text alone.
    val answers = { start: Int, end: Int -> case.fact?.let(::answerGiving).takeIf { source.substring(start, end).trim() in case.written } }
    val sites =
        analyzer.analyzeKotlinSites(
            Source(source, SourceLanguage.KOTLIN, valueAnswer = answers.takeIf { case.written.isNotEmpty() }),
        )
    val issues = sites.flatMap { it.issues }.sortedBy { it.start }
    val variants = ArrayList<Triple<String, Fix, Boolean>>()
    for (issue in issues.filter { it.code in JUDGED }) for (fix in issue.fixes) variants += Triple(fix.title, fix, false)
    val seen = HashSet<String>()
    for (at in header.length until source.length) {
        val fix = rewriteAt(sites, at) ?: continue
        if (seen.add(fix.apply(source))) variants += Triple(fix.title, fix, true)
    }
    val types = if (case.params.isBlank()) emptyList() else case.params.split(",").map { it.substringAfter(":").trim() }
    val call = types.indices.joinToString(", ") { "a[$it] as ${types[it]}" }
    val out = StringBuilder("/** ${case.name.replace("*/", "* /")} */\nobject P$n {\n")
    out.append("    object Before {\n${source.substring(header.length).prependIndent("        ")}\n    }\n")
    val made = ArrayList<String>()
    variants.forEachIndexed { k, (title, fix, context) ->
        val fixed = fix.apply(source)
        // A probe has its imports, so a fix that edits above the function wrote something it should not: but the import of
        // Trusted, which a fix that drops the last Trusted takes out.
        val head = listOf(header, header.replace("import $DOMAIN.Trusted\n", "")).firstOrNull { fixed.startsWith(it) }
        val body = head?.let { fixed.substring(it.length) } ?: "fun f(${case.params}): String = error(\"the fix changes the imports\")"
        out.append("    object V$k {\n${body.prependIndent("        ")}\n    }\n")
        made += "Variant(${literal(title)}, ${fix.preferred}, $context, ${literal(body)}) { a -> V$k.f($call) }"
    }
    out.append("    val probe = Probe(\n        ${literal(case.name)},\n        ${literal(source.substring(header.length))},\n")
    out.append("        listOf(${types.joinToString(", ") { literal(it) }}),\n")
    out.append("        ${case.expects?.let(::literal)},\n        listOf(${case.says.joinToString(", ") { literal(it) }}),\n")
    out.append("        ${case.marks?.let { marks -> "listOf(${marks.joinToString(", ") { literal(it) }})" }},\n")
    out.append(
        "        listOf(${issues.joinToString(
            ", ",
        ) { "Said(${literal(source.substring(it.start, it.end))}, ${literal(it.message)})" }}),\n",
    )
    out.append(
        "        { a -> Before.f($call) },\n        listOf(\n${made.joinToString("") { "            $it,\n" }}        ),\n    )\n}\n",
    )
    return out.toString()
}

/**
 * Each value of nullable-values.json as a function of the table's parameters that gives whether the compiler types it as one that
 * may be null, and the list of them with the value's text and what the table says.
 */
private fun nullableValues(file: File): String {
    val table = JsonParser.parseObject(file.readText())
    val params =
        table.array("params")!!.objects().joinToString(", ") { p ->
            "${p.string("name")}: ${p.string("type")} = ${p.string("default")}"
        }
    val rows = table.array("values")!!.objects()
    val suppressed = listOf("UNUSED_PARAMETER", "USELESS_ELVIS", "USELESS_ELVIS_RIGHT_IS_NULL", "UNNECESSARY_SAFE_CALL", "unused", "ktlint")
    return "@file:Suppress(${suppressed.joinToString(", ") { literal(it) }})\n\npackage $PACKAGE\n\n" +
        // The value is typed and never run: `q!!` would throw for the defaults.
        "inline fun <reified T> nullIs(value: () -> T): Boolean = null is T\n\n" +
        rows.withIndex().joinToString("") { (k, row) -> "fun nullable$k($params): Boolean = nullIs { ${row.string("value")} }\n\n" } +
        "val NULLABLE_VALUES: List<NullableValue> = listOf(\n" +
        rows.withIndex().joinToString("") { (k, row) ->
            "    NullableValue(${literal(row.string("value")!!)}, ${row.boolean("nullable")!!}, nullable$k()),\n"
        } + ")\n"
}

/**
 * Each call of call-resolution.json as a file of its own package, since each declares a top-level `show`, with the function
 * of another package that `import other.show` names, and the list of the calls with what the table says and what `run()` gives.
 */
private fun callResolution(
    file: File,
    out: File,
) {
    val rows = JsonParser.parseObject(file.readText()).array("calls")!!.objects()
    val calls = File(out, "calls").apply { mkdirs() }
    File(calls, "Other.kt").writeText("package $PACKAGE.calls.other\n\nfun show(h: String) = \"imported\"\n")
    // Shapes users write that the compiler warns of, which it must still compile.
    val suppressed = listOf("UNUSED_PARAMETER", "DEPRECATION", "FINAL_UPPER_BOUND", "unused", "ktlint")
    rows.forEachIndexed { k, row ->
        val source = row.string("source")!!.replace("import other.show", "import $PACKAGE.calls.other.show")
        File(calls, "C$k.kt").writeText(
            "@file:Suppress(${suppressed.joinToString(", ") { literal(it) }})\n\npackage $PACKAGE.calls.c$k\n\n" +
                "import org.intellij.lang.annotations.Language\n" + source,
        )
    }
    File(out, "CallResolution.kt").writeText(
        "package $PACKAGE\n\nval CALL_RESOLUTION: List<CallRow> = listOf(\n" +
            rows.withIndex().joinToString("") { (k, row) ->
                "    CallRow(${literal(row.string("source")!!)}, ${literal(row.string("calls")!!)}, $PACKAGE.calls.c$k.run()),\n"
            } + ")\n",
    )
}

fun main(args: Array<String>) {
    val cases = File(args[0])
    val out = File(args[1], PACKAGE.replace('.', '/'))
    out.deleteRecursively()
    out.mkdirs()
    val all = probes(File(cases, "rewrite-probes.json")) + matrix(File(cases, "value-matrix.json"))
    // One file for the cases that import alike, since an import is the file's.
    val files = all.withIndex().groupBy { it.value.imports }
    files.entries.forEachIndexed { k, (imports, group) ->
        val text =
            "@file:Suppress(\"UNUSED_PARAMETER\", \"UNCHECKED_CAST\", \"USELESS_CAST\", \"unused\", \"ktlint\")\n\npackage $PACKAGE\n\n" +
                imports.joinToString("") { "import $it\n" } + "\n" + group.joinToString("\n") { render(it.index, it.value) }
        File(out, "Probes$k.kt").writeText(text)
    }
    File(out, "NullableValues.kt").writeText(nullableValues(File(cases, "nullable-values.json")))
    callResolution(File(cases, "call-resolution.json"), out)
    File(out, "All.kt").writeText(
        "package $PACKAGE\n\nval PROBES: List<Probe> = listOf(\n" + all.indices.joinToString("") { "    P$it.probe,\n" } + ")\n",
    )
}
