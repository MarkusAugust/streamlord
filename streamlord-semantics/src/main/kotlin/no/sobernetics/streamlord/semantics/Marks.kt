package no.sobernetics.streamlord.semantics

import com.intellij.psi.util.PsiTreeUtil
import no.sobernetics.streamlord.analysis.ExpressionPlace
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstructorCalleeExpression
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression

/*
 * What `@DatastarExpression` marks, as Kotlin resolves it: in the project's sources and in a library's class files alike.
 */

private val EXPRESSION = ClassId.fromString("no/sobernetics/streamlord/html/DatastarExpression")

/**
 * Whether [symbol] is marked, or what it overrides is: the function or the property itself, its getter, or the parameter of the
 * primary constructor that declares it, which is where Kotlin puts an annotation on `class C(@A val x: String)`.
 */
internal fun KaSession.marked(symbol: KaSymbol?): Boolean {
    val callable = symbol as? KaCallableSymbol ?: return false
    return (sequenceOf(callable) + callable.allOverriddenSymbols).any { one ->
        EXPRESSION in one.annotations ||
            (one as? KaPropertySymbol)?.getter?.annotations?.contains(EXPRESSION) == true ||
            (one as? KaPropertySymbol)?.let { declaredBy(it) }?.annotations?.contains(EXPRESSION) == true
    }
}

/** Whether [value] is what a marked one gives: `load()`, `table.busy!!`, or in the lambda of `click?.let { }` what `click` is. */
internal fun KaSession.givesExpression(value: KtExpression?): Boolean {
    val e = value?.let { KtPsiUtil.safeDeparenthesize(it) }
    if (e is KtPostfixExpression && e.operationToken == KtTokens.EXCLEXCL) return givesExpression(e.baseExpression)
    val symbol = reference(e)?.let { named(it) } ?: return false
    if (marked(symbol)) return true
    if (symbol !is KaValueParameterSymbol) return false
    val lambda = symbol.containingDeclaration?.psi as? KtFunctionLiteral ?: return false
    val call = PsiTreeUtil.getParentOfType(lambda, KtCallExpression::class.java) ?: return false
    if (call.calleeExpression?.text.let { it != "let" && it != "also" } ||
        call.lambdaArguments.none { it.getLambdaExpression()?.functionLiteral == lambda }
    ) {
        return false
    }
    return givesExpression((call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression)
}

/** The parameter of the primary constructor that declares [property]. A class file does not say, so there it is the one of its name. */
private fun KaSession.declaredBy(property: KaPropertySymbol): KaCallableSymbol? {
    if (property.origin != KaSymbolOrigin.LIBRARY) return (property.psi as? KtParameter)?.symbol as? KaCallableSymbol
    val cls = property.containingDeclaration as? KaClassSymbol ?: return null
    return cls.declaredMemberScope.constructors
        .firstOrNull { it.isPrimary }
        ?.valueParameters
        ?.firstOrNull { it.name == property.name }
}

/** Whether [parameter] of [function] is marked, there or in what the function overrides. */
private fun KaSession.marked(
    function: KaFunctionSymbol,
    parameter: KaValueParameterSymbol,
): Boolean {
    if (EXPRESSION in parameter.annotations) return true
    val at = function.valueParameters.indexOfFirst { it.name == parameter.name }
    return function.allOverriddenSymbols.any { one ->
        (one as? KaFunctionSymbol)?.valueParameters?.getOrNull(at)?.let { EXPRESSION in it.annotations } == true
    }
}

/**
 * Each place of [file] that is an expression by a mark: what a marked function returns, what a marked property is set to or its
 * getter returns, and what a marked parameter is given, by a call or by its default. A host that knows which functions and
 * classes take a marked parameter gives their names, [taking], and no other call is resolved.
 */
fun KaSession.expressionPlaces(
    file: KtFile,
    taking: Set<String>? = null,
): List<ExpressionPlace> {
    // Without the annotation on the class path nothing can be marked.
    if (findClass(EXPRESSION) == null) return emptyList()
    val out = ArrayList<ExpressionPlace>()
    val aliases =
        if (taking ==
            null
        ) {
            emptyMap()
        } else {
            file.importDirectives.associate { it.aliasName to it.importedFqName?.shortName()?.asString() }
        }

    fun takes(call: KtCallElement): Boolean {
        if (taking == null || "invoke" in taking) return true
        // `this(...)` and `super(...)` name no function.
        val callee = call.calleeExpression.let { if (it is KtConstructorCalleeExpression) it.constructorReferenceExpression else it }
        val name = (callee as? KtSimpleNameExpression)?.getReferencedName() ?: return true
        return name in taking || aliases[name] in taking
    }

    fun place(
        value: KtExpression?,
        of: String?,
    ) {
        if (value == null || value is KtLambdaExpression) return
        out += ExpressionPlace(value.textRange.startOffset, value.textRange.endOffset, of.orEmpty())
    }
    PsiTreeUtil.processElements(file, KtElement::class.java) { element ->
        when (element) {
            is KtNamedFunction -> {
                if (mayBeMarked(element) && marked(element.symbol)) results(element).forEach { place(it, element.name) }
            }

            is KtProperty -> {
                if ((mayBeMarked(element) || element.getter?.annotationEntries?.isNotEmpty() == true) && marked(element.symbol)) {
                    place(element.initializer ?: lazyValue(element), element.name)
                    element.getter?.let { getter -> results(getter).forEach { place(it, element.name) } }
                }
            }

            is KtParameter -> {
                val default = element.defaultValue
                if (default != null && element.ownerFunction !is KtFunctionLiteral && marked(element.symbol)) place(default, element.name)
            }

            is KtCallElement -> {
                if (takes(element) && element.valueArguments.any { it.getArgumentExpression() !is KtLambdaExpression }) {
                    val call = element.resolveToCall()?.singleFunctionCallOrNull()
                    val function = call?.symbol
                    call?.valueArgumentMapping?.forEach { (argument, parameter) ->
                        if (marked(function!!, parameter.symbol)) place(argument, element.calleeExpression?.text)
                    }
                }
            }
        }
        true
    }
    return out
}

/** Whether [declaration] has an annotation, or overrides one that may: no other is asked of Kotlin. */
private fun mayBeMarked(declaration: KtModifierListOwner): Boolean =
    declaration.modifierList?.let { it.annotationEntries.isNotEmpty() || it.hasModifier(KtTokens.OVERRIDE_KEYWORD) } == true

/** What [function] gives: its expression, or what each `return` of its own gives, one in a lambda that returns from it among them. */
private fun results(function: KtDeclarationWithBody): List<KtExpression> {
    val body = function.bodyExpression ?: return emptyList()
    if (!function.hasBlockBody()) return listOf(body)
    return PsiTreeUtil.findChildrenOfType(body, KtReturnExpression::class.java).mapNotNull { r ->
        val label = r.getLabelName()
        val from =
            generateSequence(PsiTreeUtil.getParentOfType(r, KtDeclarationWithBody::class.java)) {
                PsiTreeUtil.getParentOfType(it, KtDeclarationWithBody::class.java)
            }.firstOrNull { it !is KtFunctionLiteral }
        r.returnedExpression.takeIf { from == function && (label == null || label == function.name) }
    }
}
