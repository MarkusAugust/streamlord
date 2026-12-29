package no.sobernetics.streamlord.intellij.analysis

import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import no.sobernetics.streamlord.analysis.ExpressionPlace
import no.sobernetics.streamlord.analysis.ValueAnswer
import no.sobernetics.streamlord.analysis.ValueQuestion
import no.sobernetics.streamlord.semantics.expressionPlaces
import no.sobernetics.streamlord.semantics.valueAnswers
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.idea.stubindex.KotlinAnnotationsIndex
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter

/** What the Kotlin plugin answers of each value the analysis asks about, by streamlord-semantics' reading of it. */
object ValueAnswers {
    /** The answer to each value the analysis asks about in [file], by the range it asks by. */
    fun of(
        file: KtFile,
        questions: List<ValueQuestion>,
    ): Map<Pair<Int, Int>, ValueAnswer> = analyze(file) { valueAnswers(file, questions) }

    /** Each place of [file] a `@DatastarExpression` makes an expression. */
    fun expressions(file: KtFile): List<ExpressionPlace> {
        val taking = taking(file.project)
        return analyze(file) { expressionPlaces(file, taking) }
    }

    /**
     * The functions and classes, of the project and of its libraries, that take a parameter marked `@DatastarExpression`, from
     * the Kotlin plugin's index of annotations: only their calls are resolved.
     */
    private fun taking(project: Project): Set<String> =
        CachedValuesManager.getManager(project).getCachedValue(project) {
            val marks = KotlinAnnotationsIndex["DatastarExpression", project, GlobalSearchScope.allScope(project)]
            val names =
                marks.mapNotNullTo(HashSet()) { mark ->
                    val function = PsiTreeUtil.getStubOrPsiParentOfType(mark, KtParameter::class.java)?.ownerFunction
                    if (function is KtConstructor<*>) function.getContainingClassOrObject().name else function?.name
                }
            CachedValueProvider.Result.create(names, PsiModificationTracker.getInstance(project))
        }
}
