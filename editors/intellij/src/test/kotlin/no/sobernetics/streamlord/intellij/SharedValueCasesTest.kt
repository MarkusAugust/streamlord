package no.sobernetics.streamlord.intellij

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import no.sobernetics.streamlord.analysis.SourceLanguage
import no.sobernetics.streamlord.analysis.ValueQuestion
import no.sobernetics.streamlord.core.json.JsonArray
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import no.sobernetics.streamlord.intellij.analysis.ValueAnswers
import no.sobernetics.streamlord.intellij.inspections.KotlinInterpolationInspection
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * The cases of `cases/value-questions.json`, which the analysis reads with the answers each case gives: here the Kotlin
 * plugin's own types answer, and the editor must answer and show the same.
 */
class SharedValueCasesTest : StreamlordTestCase() {
    private val cases = File(System.getProperty("streamlord.repo"), "editors/vscode/test/fixtures/cases/value-questions.json")

    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject(
            "stubs/Language.kt",
            "package org.intellij.lang.annotations\nannotation class Language(val value: String)",
        )
    }

    fun `test the types answer each case as it answers`() {
        val failed = ArrayList<String>()
        val analysis = StreamlordAnalysis.getInstance(project)
        for ((k, case) in JsonParser
            .parseObject(cases.readText())
            .array("cases")!!
            .objects()
            .withIndex()) {
            val file = myFixture.configureByText("Case$k.kt", case.string("kotlin")!!) as KtFile
            val shown =
                myFixture
                    .doHighlighting()
                    .filter { it.inspectionToolId == "KotlinInterpolationInspection" }
                    .sortedBy { it.startOffset }
                    .map { "${it.text} ${severity(it.severity)}" }
            val wanted = (case["issues"] as JsonArray).strings()
            if (shown != wanted) failed += "${case.string("name")}: expected $wanted but was $shown"
            // Each value by what the types answered, round by round as the analysis asks: a wrong type is told from a range that met nothing.
            val source = analysis.source(file.text, SourceLanguage.KOTLIN, file)
            val asked = ArrayList<ValueQuestion>()
            val answers =
                inBackground {
                    analysis.analyzer.answered(source) {
                        asked += it
                        ValueAnswers.of(file, it)
                    }
                }
            // The editor reads the file with its marked places known, which leaves fewer values to ask about.
            val again = inBackground { analysis.analyzer.answered(analysis.judged(file)) { ValueAnswers.of(file, it) } }
            if (again != inBackground { analysis.valueAnswers(file) }) failed += "${case.string("name")}: the editor keeps other answers"
            val given =
                asked.map {
                    val answer = answers[it.start to it.end]
                    val at = answer?.declaredAt?.let { d -> file.text.substring(d).substringBefore('\n') }
                    val text = file.text.substring(it.start, it.end)
                    listOf(text, answer?.type, answer?.constant == true, answer?.declaration, at)
                }
            val answered =
                (case["questions"] as JsonArray).objects().map {
                    listOf(
                        it.string("text"),
                        it.string("type"),
                        it.boolean("constant") == true,
                        it.string("declaration"),
                        it.string("declaredAt"),
                    )
                }
            if (given != answered) failed += "${case.string("name")}: expected the answers $answered but they were $given"
            // Each case is a file by itself: two of them declare a class of the same name.
            WriteCommandAction.runWriteCommandAction(project) { file.delete() }
        }
        assertTrue(failed.joinToString("\n"), failed.isEmpty())
    }

    private fun severity(s: HighlightSeverity): String =
        when (s) {
            HighlightSeverity.ERROR -> "error"
            HighlightSeverity.WARNING -> "warning"
            HighlightSeverity.WEAK_WARNING -> "hint"
            else -> s.name
        }
}
