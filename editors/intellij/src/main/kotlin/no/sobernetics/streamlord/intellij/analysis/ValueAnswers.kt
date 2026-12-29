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
import org.jetbrains.kotlin.idea.stubindex.KotlinSuperClassIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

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
     * The names, of the project and of its libraries, that a value reaches a `@DatastarExpression` by: the functions and classes
     * that take a marked parameter, the marked properties, and the `fun interface` of a marked function, from the Kotlin
     * plugin's indexes. Only what bears one of them is resolved.
     */
    private fun taking(project: Project): Set<String> =
        CachedValuesManager.getManager(project).getCachedValue(project) {
            val scope = GlobalSearchScope.allScope(project)
            val names = HashSet<String>()
            for (mark in KotlinAnnotationsIndex["DatastarExpression", project, scope]) {
                val on = PsiTreeUtil.getStubOrPsiParentOfType(mark, KtDeclaration::class.java)
                val declared = if (on is KtPropertyAccessor) on.property else on
                val cls = declared?.containingClassOrObject
                declared?.name?.let { names += it }
                if (declared is KtParameter) {
                    val function = declared.ownerFunction
                    (if (function is KtConstructor<*>) function.getContainingClassOrObject().name else function?.name)?.let { names += it }
                    if ((cls as? KtClass)?.isData() == true) names += "copy"
                }
                if (cls is KtClass && cls.isInterface() && cls.getFunKeyword() != null) cls.name?.let { names += it }
                if (declared is KtProperty || (declared is KtParameter && declared.hasValOrVar())) {
                    names += constructorsOverriding(declared.name ?: continue, cls?.name ?: continue, project, scope)
                }
            }
            names += names.flatMap { name -> KotlinTypeAliasByExpansionShortNameIndex[name, project, scope].mapNotNull { it.name } }
            CachedValueProvider.Result.create(names, PsiModificationTracker.getInstance(project))
        }

    /** The classes under [cls] whose constructor declares the property [name] over the one [cls] marks. */
    private fun constructorsOverriding(
        name: String,
        cls: String,
        project: Project,
        scope: GlobalSearchScope,
    ): Set<String> {
        val under = LinkedHashSet<String>()
        val left = ArrayDeque(listOf(cls))
        val out = HashSet<String>()
        while (left.isNotEmpty()) {
            for (sub in KotlinSuperClassIndex[left.removeFirst(), project, scope]) {
                val own = sub.name ?: continue
                if (under.add(own)) left += own
                if (sub.primaryConstructorParameters.any { it.name == name && it.hasModifier(KtTokens.OVERRIDE_KEYWORD) }) out += own
            }
        }
        return out
    }
}
