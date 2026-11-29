package io.github.markusaugust.streamlord.intellij.analysis

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.util.PsiTreeUtil
import io.github.markusaugust.streamlord.analysis.ValueAnswer
import io.github.markusaugust.streamlord.analysis.ValueQuestion
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * What the Kotlin plugin answers of each value the analysis asks about, which only resolving tells: the type the Analysis
 * API gives it, whether it is a constant, and the declaration it names. The analysis judges the value by these.
 * Plain values out, so nothing of an analysis session outlives the call.
 */
object ValueAnswers {
    /** A declaration longer than this is not sent: the analysis reads each it is given as a file. */
    private const val LONGEST_DECLARATION = 20_000

    /** The answer to each value the analysis asks about in [file], by the range it asks by. */
    fun of(
        file: KtFile,
        questions: List<ValueQuestion>,
    ): Map<TextRange, ValueAnswer> {
        val asked = questions.mapNotNull { q -> expressionAt(file, q.start, q.end)?.let { q to it } }
        if (asked.isEmpty()) return emptyMap()
        return analyze(file) {
            asked.associate { (q, e) ->
                val type = written(e.expressionType)
                val constant = e.evaluate() != null || enumEntry(e) || enumProperty(e)
                // The analysis reads a declaration only of a value its type leaves open.
                val target = if (!constant && (type == null || type == "kotlin.String" || type == "kotlin.String?")) declared(e) else null
                val here = target?.takeIf { it.containingFile.originalFile == file.originalFile }
                val name = (here as? PsiNameIdentifierOwner)?.nameIdentifier?.textRange?.startOffset
                TextRange(q.start, q.end) to ValueAnswer(type, constant, if (here == null) target?.let(::elsewhere) else null, name)
            }
        }
    }

    /**
     * The expression that stands at exactly [start] to [end]: a template's own, or what is written there, without the
     * parentheses around all of it. Null where the analysis asks by a range that is no expression's, as it does for a value
     * it could not read whole.
     */
    private fun expressionAt(
        file: KtFile,
        start: Int,
        end: Int,
    ): KtExpression? {
        var element: PsiElement? = file.findElementAt(start)
        while (element != null && element !is KtFile) {
            val range = element.textRange
            if (range.startOffset != start || range.endOffset > end) return null
            if (range.endOffset == end) {
                if (element is KtStringTemplateEntryWithExpression) return element.expression
                if (element is KtExpression && element !is KtDeclaration) return KtPsiUtil.safeDeparenthesize(element)
            }
            element = element.parent
        }
        return null
    }

    /**
     * The type as [ValueAnswer.type] has it: `kotlin.collections.List<kotlin.String>?`. A value of a type of Java's may be
     * null, and is written so; a type argument of Java's is written as the class it names. Null for a type that is no
     * class, and `*` for such a type argument, a star among them.
     */
    private fun KaSession.written(
        type: KaType?,
        argument: Boolean = false,
    ): String? {
        if (type == null) return null
        val cls = ((type as? KaFlexibleType)?.lowerBound ?: type) as? KaClassType ?: return null
        val arguments = cls.typeArguments.takeIf { it.isNotEmpty() }?.joinToString(",", "<", ">") { written(it.type, true) ?: "*" }
        val nullable = if (type is KaFlexibleType) !argument else type.isMarkedNullable
        return cls.classId.asFqNameString() + arguments.orEmpty() + if (nullable) "?" else ""
    }

    /** `Tab.HOME`, or its `name`: an entry of a Kotlin enum, which K2 folds into no constant. */
    private fun enumEntry(expr: KtExpression): Boolean {
        val e = KtPsiUtil.safeDeparenthesize(expr)
        val entry =
            if (e is KtQualifiedExpression &&
                e.selectorExpression?.text == "name"
            ) {
                KtPsiUtil.safeDeparenthesize(e.receiverExpression)
            } else {
                e
            }
        val name = (entry as? KtQualifiedExpression)?.selectorExpression ?: entry
        return (name as? KtNameReferenceExpression)?.mainReference?.resolve() is KtEnumEntry
    }

    /**
     * `c.css` of an enum entry: a `val` of the enum's primary constructor, neither open nor overriding, which every entry calls
     * with a literal without a template there. Whichever entry it is, the text is the author's. The reference resolves to the
     * enum it names, a nested one of the same name apart.
     */
    private fun enumProperty(expr: KtExpression): Boolean {
        val e = KtPsiUtil.safeDeparenthesize(expr) as? KtQualifiedExpression ?: return false
        val parameter = (e.selectorExpression as? KtNameReferenceExpression)?.mainReference?.resolve() as? KtParameter ?: return false
        if (!parameter.hasValOrVar() || parameter.isMutable || parameter.hasModifier(KtTokens.OPEN_KEYWORD) ||
            parameter.hasModifier(KtTokens.OVERRIDE_KEYWORD)
        ) {
            return false
        }
        val owner = PsiTreeUtil.getParentOfType(parameter, KtClass::class.java) ?: return false
        if (!owner.isEnum()) return false
        val index = owner.primaryConstructorParameters.indexOf(parameter).takeIf { it >= 0 } ?: return false
        val entries = owner.declarations.filterIsInstance<KtEnumEntry>()
        // An entry calls the primary constructor only where it gives it each parameter and no secondary one takes as many.
        val primary = owner.primaryConstructorParameters.size
        val secondary = owner.secondaryConstructors.mapTo(HashSet()) { it.valueParameters.size }
        return entries.isNotEmpty() &&
            entries.all { entry ->
                val call = entry.initializerList?.initializers?.singleOrNull() as? KtSuperTypeCallEntry ?: return@all false
                val args = call.valueArguments
                if (args.size != primary || args.size in secondary) return@all false
                val given =
                    args.firstOrNull { it.getArgumentName()?.asName?.asString() == parameter.name }
                        ?: args.getOrNull(index)?.takeIf { args.take(index + 1).none { a -> a.isNamed() } }
                val literal = given?.getArgumentExpression() as? KtStringTemplateExpression
                literal != null && !literal.hasInterpolation()
            }
    }

    /** The name an expression's value comes from: `x`, `a.x`, `f()`, `a.f()`. */
    private fun reference(expr: KtExpression?): KtNameReferenceExpression? =
        when (val e = expr?.let { KtPsiUtil.safeDeparenthesize(it) }) {
            is KtNameReferenceExpression -> e
            is KtCallExpression -> e.calleeExpression as? KtNameReferenceExpression
            is KtQualifiedExpression -> reference(e.selectorExpression)
            else -> null
        }

    /** The property or the function that the whole of [expr] names: one of Kotlin, or a method of another language. */
    private fun declared(expr: KtExpression): PsiElement? {
        val target = reference(expr)?.mainReference?.resolve() ?: return null
        val declares = target is KtProperty || target is KtNamedFunction || (target is KtParameter && target.hasValOrVar())
        return target.takeIf { (declares && it.containingFile is KtFile) || it is PsiMethod }
    }

    /**
     * A declaration of another file as the analysis reads one: after its file's package and imports, which say what its
     * names mean, and in the head of the class that holds it, which says whether another may stand in for it. A property
     * of a constructor is written without its default, which is no value of it. Of a declaration that is compiled or not
     * Kotlin the package alone, which says whose it is.
     */
    private fun elsewhere(target: PsiElement): String? {
        val holder = target.containingFile
        if (holder !is KtFile) return "package ${(holder as? PsiClassOwner)?.packageName.orEmpty()}\n"
        val pkg = holder.packageDirective?.text.orEmpty()
        if (holder.isCompiled) return "$pkg\n"
        val owner = (target as KtDeclaration).containingClassOrObject
        val head =
            owner?.let { c ->
                val open = listOf(KtTokens.OPEN_KEYWORD, KtTokens.ABSTRACT_KEYWORD, KtTokens.SEALED_KEYWORD).filter(c::hasModifier)
                val kind =
                    if (c is KtClass && c.isInterface()) {
                        "interface"
                    } else if (c is KtClass) {
                        "class"
                    } else {
                        "object"
                    }
                (open.map { it.value } + kind + c.name.orEmpty()).joinToString(" ")
            }
        val written =
            when {
                target is KtParameter -> "$head(${target.text.substring(0, target.equalsToken?.startOffsetInParent ?: target.textLength)})"
                head != null -> "$head {\n${target.text}\n}"
                else -> target.text
            }
        return "$pkg\n${holder.importList?.text.orEmpty()}\n$written".takeIf { it.length <= LONGEST_DECLARATION }
    }
}
