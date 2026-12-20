package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.fixtures.fixtureText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Each call of `cases/helper-calls.json` read by its text, as VS Code reads it, which compiled-cases holds to the function Kotlin
 * calls: the signal the call names is among the file's signals, its definitions and its reads where Kotlin calls the DSL's
 * helper, and nowhere else. A row's `missed` lists what is read as the DSL's where Kotlin calls another (#333); a call of the
 * DSL's helper is never read otherwise, and a mark on a reading that is right fails, so that none is left behind.
 */
class HelperCallsTest {
    private val analyzer = Analyzer()
    private val rows = JsonParser.parseObject(fixtureText("editors/vscode/test/fixtures/cases/helper-calls.json")).array("calls")!!

    @Test
    fun `each call names its signal where Kotlin calls the DSL's helper, and only there`() {
        val wrong =
            rows.objects().flatMap { row ->
                val src = row.string("source")!!
                val at = src.indexOf(MARK) + MARK.length
                val helper = src.substring(at).takeWhile { it.isLetter() }
                val dsl = row.string("calls") == "dsl"
                val source = Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)
                val read =
                    mapOf(
                        "signals" to (SIGNAL in collectSignals(source)),
                        "definitions" to (SIGNAL in collectSignalDefinitions(source)).takeIf { helper !in HELPER_READ_CALLS },
                        "references" to analyzer.signalReferences(source).any { it.name == SIGNAL }.takeIf { helper in HELPER_READ_CALLS },
                    )
                val missed = row.array("missed")?.strings().orEmpty()
                read.mapNotNull { (reading, named) ->
                    val ok = named == null || named == dsl
                    when {
                        reading in missed && dsl -> "$reading marked missed on a call of the DSL's helper: $src"
                        reading in missed && ok -> "$reading marked missed, read right: $src"
                        reading !in missed && !ok -> "$reading read wrong: $src"
                        else -> null
                    }
                }
            }
        assertEquals(emptyList(), wrong, "the analysis reads these calls otherwise than Kotlin, or a mark is stale")
    }

    @Test
    fun `each row marks one call of a short helper, which names the signal`() {
        val wrong =
            rows.objects().mapNotNull { row ->
                val src = row.string("source")!!
                val at = src.indexOf(MARK) + MARK.length
                val helper = src.substring(at).takeWhile { it.isLetter() }
                listOfNotNull(
                    "not one call marked".takeIf { src.split(MARK).size != 2 },
                    "no short helper marked".takeIf { helper !in Catalog.default.signalNameHelpers },
                    "the call names no $SIGNAL first".takeIf { !src.startsWith("$helper(\"$SIGNAL\"", at) },
                    "$SIGNAL named twice".takeIf { src.split("\"$SIGNAL\"").size != 2 },
                ).firstOrNull()?.let { "$it: $src" }
            }
        assertEquals(emptyList(), wrong, "the table's rows are not as its comment says")
    }

    private companion object {
        const val MARK = "/*@*/"
        const val SIGNAL = "mine"
    }
}
