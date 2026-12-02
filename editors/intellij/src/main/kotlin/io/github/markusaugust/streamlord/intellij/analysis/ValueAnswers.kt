package io.github.markusaugust.streamlord.intellij.analysis

import com.intellij.openapi.util.TextRange
import io.github.markusaugust.streamlord.analysis.ValueAnswer
import io.github.markusaugust.streamlord.analysis.ValueQuestion
import io.github.markusaugust.streamlord.semantics.valueAnswers
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtFile

/** What the Kotlin plugin answers of each value the analysis asks about, by streamlord-semantics' reading of it. */
object ValueAnswers {
    /** The answer to each value the analysis asks about in [file], by the range it asks by. */
    fun of(
        file: KtFile,
        questions: List<ValueQuestion>,
    ): Map<TextRange, ValueAnswer> {
        if (questions.isEmpty()) return emptyMap()
        return analyze(file) { valueAnswers(file, questions) }.mapKeys { (range, _) -> TextRange(range.first, range.second) }
    }
}
