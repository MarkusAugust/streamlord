package no.sobernetics.streamlord.intellij.analysis

import no.sobernetics.streamlord.analysis.ValueAnswer
import no.sobernetics.streamlord.analysis.ValueQuestion
import no.sobernetics.streamlord.semantics.valueAnswers
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtFile

/** What the Kotlin plugin answers of each value the analysis asks about, by streamlord-semantics' reading of it. */
object ValueAnswers {
    /** The answer to each value the analysis asks about in [file], by the range it asks by. */
    fun of(
        file: KtFile,
        questions: List<ValueQuestion>,
    ): Map<Pair<Int, Int>, ValueAnswer> = analyze(file) { valueAnswers(file, questions) }
}
