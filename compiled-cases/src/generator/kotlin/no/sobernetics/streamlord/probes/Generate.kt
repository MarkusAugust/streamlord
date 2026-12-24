package no.sobernetics.streamlord.probes

import no.sobernetics.streamlord.core.json.JsonParser
import java.io.File

private const val PACKAGE = "no.sobernetics.streamlord.probes"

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
 * Each file of call-resolution.json in a package of its own, with the `show` another package declares for those that import
 * it, and the list of them with the file's text, what the table says Kotlin calls and what its `run()` gives.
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
            "@file:Suppress(${suppressed.joinToString(", ") { literal(it) }})\n\npackage $PACKAGE.calls.c$k\n\n$source",
        )
    }
    File(out, "CallResolution.kt").writeText(
        "package $PACKAGE\n\nval CALL_RESOLUTION: List<CallRow> = listOf(\n" +
            rows.withIndex().joinToString("") { (k, row) ->
                "    CallRow(${literal(row.string("source")!!)}, ${literal(row.string("calls")!!)}, $PACKAGE.calls.c$k.run()),\n"
            } + ")\n",
    )
}

/**
 * Each file of helper-calls.json in a package of its own, so that its declarations meet no other row's, and the list of them
 * with the file's text, what the table says Kotlin calls and what its `run()` gives.
 */
private fun helperCalls(
    file: File,
    out: File,
) {
    val rows = JsonParser.parseObject(file.readText()).array("calls")!!.objects()
    val calls = File(out, "helpers").apply { mkdirs() }
    // Shapes users write that the compiler warns of, which it must still compile.
    val suppressed = listOf("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "ktlint")
    rows.forEachIndexed { k, row ->
        File(calls, "H$k.kt").writeText(
            "@file:Suppress(${suppressed.joinToString(", ") { literal(it) }})\n\npackage $PACKAGE.helpers.h$k\n\n" +
                row.string("source")!!,
        )
    }
    File(out, "HelperCalls.kt").writeText(
        "package $PACKAGE\n\nval HELPER_CALLS: List<HelperCall> = listOf(\n" +
            rows.withIndex().joinToString("") { (k, row) ->
                "    HelperCall(${literal(row.string("source")!!)}, ${literal(row.string("calls")!!)}, $PACKAGE.helpers.h$k.run()),\n"
            } + ")\n",
    )
}

fun main(args: Array<String>) {
    val cases = File(args[0])
    val out = File(args[1], PACKAGE.replace('.', '/'))
    out.deleteRecursively()
    out.mkdirs()
    File(out, "NullableValues.kt").writeText(nullableValues(File(cases, "nullable-values.json")))
    callResolution(File(cases, "call-resolution.json"), out)
    helperCalls(File(cases, "helper-calls.json"), out)
}
