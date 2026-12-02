package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.fixtures.fixtureText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Each call of `cases/call-resolution.json` asked of the analysis, which rewrite-probes holds to the function Kotlin calls: whether
 * the literal handed to it is HTML ([FileFacts.htmlArguments]), which function it means ([functionsNamed], where "cannot say" is
 * never wrong), and whether it may mean something other than the imported function, a function, parameter or value of the file
 * ([callsFileFunction], which tells a call of the DSL's helpers from one of the file's own). A row's `missed` lists what is read
 * otherwise, gaps of #394; a mark on a reading that is right fails, so that none is left behind.
 */
class CallResolutionTest {
    private val rows = JsonParser.parseObject(fixtureText("editors/vscode/test/fixtures/cases/call-resolution.json")).array("calls")!!

    @Test
    fun `each call is read as the function Kotlin calls`() {
        val wrong =
            rows.objects().flatMap { row ->
                val src = source(row)
                val at = src.indexOf("/*@*/") + "/*@*/".length
                val calls = row.string("calls")!!
                // The function a call means is named by what it returns; an empty list means one of no class or top level of the file.
                val means =
                    functionsNamed(src, "show", at)?.let { list ->
                        if (list.isEmpty()) "imported" else list.singleOrNull()?.let { returned(src, it.open) }
                    }
                val right =
                    mapOf(
                        "html" to ((src.indexOf('"', at) in fileFacts(src).htmlArguments) == row.boolean("html")),
                        "function" to (means == null || means == calls),
                        "file" to (callsFileFunction(src, "show", at) == (calls != "imported")),
                    )
                val missed = row.array("missed")?.strings().orEmpty()
                right.mapNotNull { (reading, ok) ->
                    when {
                        reading in missed && ok -> "$reading marked missed, read right: ${row.string("source")}"
                        reading !in missed && !ok -> "$reading read wrong: ${row.string("source")}"
                        else -> null
                    }
                }
            }
        assertEquals(emptyList(), wrong, "the analysis reads these calls otherwise than Kotlin, or a mark is stale")
    }

    @Test
    fun `each row marks one call and says whether the function it calls marks its parameter`() {
        val wrong =
            rows.objects().mapNotNull { row ->
                val src = source(row)
                val calls = row.string("calls")!!
                // The functions of the row that return what Kotlin's call returned: one, or none for an imported one or a lambda.
                val called =
                    SHOW
                        .findAll(src)
                        .mapNotNull { RETURNS.find(src, it.range.last) }
                        .filter { it.groupValues[1] == calls }
                        .toList()
                val marked = called.any { MARK in src.substring(src.lastIndexOf("show(", it.range.first), it.range.first) }
                val lambda = "show = " in src || "show: " in src
                listOfNotNull(
                    "not one call marked".takeIf { src.split("/*@*/").size != 2 },
                    "two functions return $calls".takeIf { called.size > 1 },
                    "nothing returns $calls".takeIf { called.isEmpty() && calls != "imported" && !lambda },
                    "html is not what $calls marks".takeIf { marked != row.boolean("html") },
                ).firstOrNull()?.let { "$it: ${row.string("source")}" }
            }
        assertEquals(emptyList(), wrong, "the table's rows are not as its comment says")
    }

    private fun source(row: JsonObject) = "import org.intellij.lang.annotations.Language\n" + row.string("source")!!

    /** The literal the function whose parameters open at [open] returns, written after them as its expression body. */
    private fun returned(
        src: String,
        open: Int,
    ): String? = RETURNS.find(src, open)?.groupValues?.get(1)

    private companion object {
        const val MARK = "@Language(\"HTML\")"
        val SHOW = Regex("""fun [^\n(=]*\bshow\(""")
        val RETURNS = Regex("""\)\s*(?::\s*String\s*)?=\s*"([^"]*)"""")
    }
}
