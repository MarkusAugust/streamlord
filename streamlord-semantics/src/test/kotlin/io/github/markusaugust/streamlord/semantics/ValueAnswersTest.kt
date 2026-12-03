package io.github.markusaugust.streamlord.semantics

import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.Modules
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import io.github.markusaugust.streamlord.core.json.JsonParser
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** The values a standalone session answers, held to the answers IntelliJ gives and to what the analysis then shows. */
class ValueAnswersTest {
    private val cases = File("../editors/vscode/test/fixtures/cases")

    /**
     * The answer as IntelliJ 2026.1 gives it, where the compiler of Analysis API 2.5 knows more: it folds `trimMargin()`
     * on a literal into a constant, as the value is. What the analysis shows of it is the same.
     */
    private fun asIntelliJ(answer: List<Any?>): List<Any?> =
        if ((answer[0] as String).endsWith(".trimMargin()}")) {
            listOf(answer[0], answer[1], false, "package kotlin.text\n", null, null)
        } else {
            answer
        }

    @Test
    fun `each value is answered as IntelliJ answers it`() {
        val table = JsonParser.parseObject(File(cases, "value-questions.json").readText()).array("cases")!!.objects()
        val dir = createTempDirectory("values").toFile()
        // Each case in a package of its own, below the one it names, as each is a file by itself in IntelliJ: their
        // declarations share names. The answers are read without that package.
        table.forEachIndexed { k, case ->
            val kotlin = case.string("kotlin")!!
            val named = Regex("""^\s*package ([\w.]+)\s*\n""").find(kotlin)
            val pkg = named?.groupValues?.get(1)?.let { "$it.case$k" } ?: "case$k"
            File(dir, "Case$k.kt").writeText("package $pkg\n" + kotlin.removeRange(named?.range ?: IntRange.EMPTY))
        }
        val analyzer = Analyzer()
        val wrong =
            inSession(
                dir,
                classPath("kotlin-stdlib", "org.jetbrains/annotations", "streamlord-core", "streamlord-html", "kotlinx-html"),
            ) { _, files ->
                files.mapNotNull { file ->
                    val k =
                        file.name
                            .removePrefix("Case")
                            .removeSuffix(".kt")
                            .toInt()
                    val case = table[k]
                    val source = Source(file.text, SourceLanguage.KOTLIN, modules = Modules.known(core = true, htmlDsl = true))
                    val asked = analyzer.valueQuestions(source)
                    // In the analysis's rounds, as every host is asked: what the answers lead on to among them.
                    val answers =
                        analyzer.answered(
                            source,
                            asked = asked,
                        ) { analyze(file) { contextOf<KaSession>().valueAnswers(file, it) } }
                    val given =
                        asked.map {
                            val answer = answers[it.start to it.end]
                            listOf(
                                file.text.substring(it.start, it.end),
                                answer?.type?.replace("case$k.", ""),
                                answer?.constant == true,
                                answer?.declaration,
                                answer?.declaredAt?.let { at -> file.text.substring(at).substringBefore('\n') },
                                answer?.language,
                            )
                        }
                    val answered =
                        case.array("questions")!!.objects().map {
                            listOf(
                                it.string("text"),
                                it.string("type"),
                                it.boolean("constant") == true,
                                it.string("declaration"),
                                it.string("declaredAt"),
                                it.string("language"),
                            )
                        }
                    // What the analysis then shows, which is what the answers are for: the same as in IntelliJ.
                    val shown =
                        analyzer
                            .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
                            .sortedBy { it.start }
                            .map { "${file.text.substring(it.start, it.end)} ${it.severity.name.lowercase()}" }
                    val issues = case.array("issues")!!.strings()
                    listOfNotNull(
                        "${case.string("name")}: expected $answered but was $given".takeIf { given.map(::asIntelliJ) != answered },
                        "${case.string("name")}: shows $shown, IntelliJ $issues".takeIf { shown != issues },
                    ).joinToString("\n").ifEmpty { null }
                }
            }
        assertEquals(emptyList(), wrong, "the session answers these values otherwise than IntelliJ")
    }
}
