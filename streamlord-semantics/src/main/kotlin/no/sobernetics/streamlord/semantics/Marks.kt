package no.sobernetics.streamlord.semantics

import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import no.sobernetics.streamlord.analysis.ExpressionPlace
import no.sobernetics.streamlord.analysis.GIVE_ELEMENT
import no.sobernetics.streamlord.analysis.KEEP_ELEMENTS
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaBackingFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySetterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtConstructorCalleeExpression
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClass

/*
 * What `@DatastarExpression` marks, as Kotlin resolves it: in the project's sources and in a library's class files alike.
 */

private val EXPRESSION = ClassId.fromString("no/sobernetics/streamlord/html/DatastarExpression")

/**
 * Whether [symbol] is marked, or what it overrides is: the function, the property, its getter or the parameter itself, or the
 * parameter of the primary constructor that declares the property, which is where Kotlin puts an annotation on
 * `class C(@A val x: String)`. What a data class makes of such a property, `copy(x = )` and `component1()`, is as it is.
 */
internal fun KaSession.marked(symbol: KaSymbol?): Boolean {
    if (symbol is KaValueParameterSymbol) return markedParameter(symbol)
    val callable = symbol as? KaCallableSymbol ?: return false
    if (dataProperty(callable, callable.callableId?.callableName?.asString())?.let { markedParameter(it) } == true) return true
    return (sequenceOf(callable) + callable.allOverriddenSymbols).any { one ->
        EXPRESSION in one.annotations ||
            (one as? KaPropertySymbol)?.getter?.annotations?.contains(EXPRESSION) == true ||
            (one as? KaPropertySymbol)?.let { declaredBy(it) }?.annotations?.contains(EXPRESSION) == true
    }
}

/** Whether [parameter] is marked: there, in what its function overrides, or by the property it declares or is a setter's of. */
private fun KaSession.markedParameter(parameter: KaValueParameterSymbol): Boolean {
    if (EXPRESSION in parameter.annotations) return true
    val function = parameter.containingDeclaration as? KaFunctionSymbol ?: return false
    if (function is KaPropertySetterSymbol) return marked(function.containingDeclaration)
    if (function is KaConstructorSymbol && function.containingDeclaration !is KaClassSymbol) {
        // Called by a type alias: the constructor of what it names.
        val of = primaryParameters((function.returnType as? KaClassType)?.symbol)
        return of.size == function.valueParameters.size && of.any { it.name == parameter.name && markedParameter(it) }
    }
    if (function is KaConstructorSymbol) return declares(function, parameter)?.let { marked(it) } == true
    if (function.callableId?.callableName?.asString() == "copy") {
        val of = primaryParameters(function.containingDeclaration, data = true).firstOrNull { it.name == parameter.name }
        if (of != null && markedParameter(of)) return true
    }
    val at = function.valueParameters.indexOfFirst { it.name == parameter.name }
    return function.allOverriddenSymbols.any { one ->
        (one as? KaFunctionSymbol)?.valueParameters?.getOrNull(at)?.let { EXPRESSION in it.annotations } == true
    }
}

/** The property [parameter] of [constructor] declares, or in a class file one of its name that overrides another. */
private fun KaSession.declares(
    constructor: KaConstructorSymbol,
    parameter: KaValueParameterSymbol,
): KaPropertySymbol? {
    if (!constructor.isPrimary) return null
    if (constructor.origin != KaSymbolOrigin.LIBRARY && (parameter.psi as? KtParameter)?.hasValOrVar() != true) return null
    val cls = constructor.containingDeclaration as? KaClassSymbol ?: return null
    return cls.declaredMemberScope
        .callables(parameter.name)
        .filterIsInstance<KaPropertySymbol>()
        .firstOrNull { it.allOverriddenSymbols.any() }
}

/** The parameters of the primary constructor of [cls], where that is a class, and a data class where [data] asks for one. */
private fun KaSession.primaryParameters(
    cls: KaSymbol?,
    data: Boolean = false,
): List<KaValueParameterSymbol> {
    if (cls !is KaClassSymbol || (data && (cls as? KaNamedClassSymbol)?.isData != true)) return emptyList()
    return cls.declaredMemberScope.constructors
        .firstOrNull { it.isPrimary }
        ?.valueParameters
        .orEmpty()
}

/** The parameter `component2()` of a data class gives, where [callable] is one, by its [name]. */
private fun KaSession.dataProperty(
    callable: KaCallableSymbol,
    name: String?,
): KaValueParameterSymbol? {
    val n = name?.takeIf { it.startsWith("component") }?.removePrefix("component")?.toIntOrNull() ?: return null
    return primaryParameters(callable.containingDeclaration, data = true).getOrNull(n - 1)
}

/** Kotlin's functions that give what they are called on, or nothing, or it without the blanks around it. */
private val GIVE_RECEIVER =
    setOf("kotlin.also", "kotlin.apply", "kotlin.takeIf", "kotlin.takeUnless") +
        listOf("orEmpty", "trim", "trimIndent", "trimMargin").map { "kotlin.text.$it" }

/** Those that give an element of what they are called on, and those that give some of them, or all. */
private val GIVE_ELEMENTS =
    (GIVE_ELEMENT + KEEP_ELEMENTS).flatMapTo(HashSet()) { listOf("kotlin.collections.$it", "kotlin.sequences.$it", "kotlin.$it") }

/** Those that lend it to their lambda. */
private val LEND_RECEIVER = setOf("kotlin.let", "kotlin.also", "kotlin.takeIf", "kotlin.takeUnless")

/**
 * Whether [value] is what a marked one gives: `load()`, `table.busy!!`, `table + 1` where that calls one, an element of a marked
 * list, a `val` that holds it, in the lambda of `click?.let { }` what `click` is, or `this` where the receiver is marked.
 */
internal fun KaSession.givesExpression(
    value: KtExpression?,
    links: Int = 0,
): Boolean {
    val e = value?.let { KtPsiUtil.safeDeparenthesize(it) }
    if (links > VALUE_DEPTH) return false
    if (e is KtPostfixExpression && e.operationToken == KtTokens.EXCLEXCL) return givesExpression(e.baseExpression, links)
    if (e is KtThisExpression) return receiver(e)?.annotations?.contains(EXPRESSION) == true
    if (e is KtBinaryExpression && e.operationToken == KtTokens.ELVIS) {
        // `e ?: return` gives what is left of it.
        return givesExpression(e.left, links + 1) && (e.right?.expressionType?.isNothingType == true || givesExpression(e.right, links + 1))
    }
    val call = (e as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression
    if (call != null) {
        val name = call.calleeExpression?.let { resolvedName(it) }
        if (name in GIVE_RECEIVER || name in GIVE_ELEMENTS || name == "kotlin.invoke") {
            return givesExpression(e.receiverExpression, links + 1)
        }
    }
    if (e is KtCallExpression && e.calleeExpression?.let { resolvedName(it) } in GIVE_ARGUMENT) {
        return givesExpression(e.valueArguments.firstOrNull()?.getArgumentExpression(), links + 1)
    }
    if (e is KtArrayAccessExpression && resolvedName(e) in GIVE_ELEMENTS) return givesExpression(e.arrayExpression, links + 1)
    // `button(::load)` hands on what the function gives. What one that takes an expression is given later is not seen.
    if (e is KtCallableReferenceExpression) {
        val function = named(e.callableReference as? KtNameReferenceExpression ?: return false)
        return marked(function) && !takesExpression(function as? KaCallableSymbol) &&
            (function as? KaFunctionSymbol)?.valueParameters?.any { marked(it) } != true
    }
    val symbol = reference(e)?.let { named(it) }
    if (marked(symbol)) return e == null || !calledOnAnother(e)
    // `table()`, `table + 1`, `table[1]` and `one both other` call a function their text does not name.
    if (e is KtBinaryExpression || e is KtArrayAccessExpression || e is KtCallExpression) {
        if (marked(e.resolveToCall()?.singleFunctionCallOrNull()?.symbol)) return true
    }
    if (symbol == null) return false
    val declared = symbol.psi
    if (declared is KtDestructuringDeclarationEntry) {
        // `for ((i, e) in marked.withIndex())`.
        val through = (declared.parent.parent.parent as? KtForExpression)?.loopRange as? KtQualifiedExpression
        if (through != null && declared.parent.children.lastOrNull() == declared &&
            resolvedName(through) == "kotlin.collections.withIndex"
        ) {
            return givesExpression(through.receiverExpression, links + 1)
        }
        if (!declared.isVar && component(declared)?.let { givesExpression(it, links + 1) } == true) return true
        return !declared.isVar &&
            declared.references
                .filterIsInstance<KtReference>()
                .flatMap { it.resolveToSymbols() }
                .any { marked(it) }
    }
    // An element of a marked list, `updates.forEach { dataShow(it) }`.
    reference(e)?.let { iteratedBy(it) }?.let { from ->
        // The keys of a map are names.
        val map =
            (from.expressionType as? KaClassType)
                ?.classId
                ?.shortClassName
                ?.asString()
                ?.endsWith("Map") == true
        return !map && givesExpression(from, links + 1)
    }
    if (declared is KtProperty) return declared.isLocal && !declared.isVar && givesExpression(declared.initializer, links + 1)
    if (symbol !is KaValueParameterSymbol) return false
    val lambda = symbol.containingDeclaration?.psi as? KtFunctionLiteral ?: return false
    val lends = PsiTreeUtil.getParentOfType(lambda, KtCallExpression::class.java) ?: return false
    if (lends.lambdaArguments.none { it.getLambdaExpression()?.functionLiteral == lambda } ||
        lends.calleeExpression?.let { resolvedName(it) } !in LEND_RECEIVER
    ) {
        return false
    }
    return givesExpression(
        (lends.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == lends }?.receiverExpression,
        links + 1,
    )
}

/** What makes the parts a destructuring takes, in their order, and what gives its argument. */
private val MAKES_PARTS = setOf("kotlin.Pair", "kotlin.Triple", "kotlin.collections.listOf", "kotlin.arrayOf")
private val GIVE_ARGUMENT = setOf("kotlin.requireNotNull", "kotlin.checkNotNull")

/** What [entry] is set to where the pair is written there: `load` of `val (e, name) = load to "x"`. */
private fun KaSession.component(entry: KtDestructuringDeclarationEntry): KtExpression? {
    val all = entry.parent as? KtDestructuringDeclaration ?: return null
    val at = all.entries.indexOf(entry)
    val made = all.initializer?.let { KtPsiUtil.safeDeparenthesize(it) }
    if (made is KtBinaryExpression) {
        return if (kotlinTo(made)) listOf(made.left, made.right).getOrNull(at) else null
    }
    if (made !is KtCallExpression || made.valueArguments.any { it.isNamed() || it.isSpread }) return null
    val constructor = made.resolveToCall()?.singleFunctionCallOrNull()?.symbol as? KaConstructorSymbol
    val name = constructor?.containingClassId?.asFqNameString() ?: made.calleeExpression?.let { resolvedName(it) }
    return made.valueArguments
        .getOrNull(at)
        ?.getArgumentExpression()
        ?.takeIf { name in MAKES_PARTS }
}

/** The parameter of the primary constructor that declares [property]. A class file does not say, so there it is the one of its name. */
private fun KaSession.declaredBy(property: KaPropertySymbol): KaCallableSymbol? {
    if (property.origin != KaSymbolOrigin.LIBRARY) return (property.psi as? KtParameter)?.symbol as? KaCallableSymbol
    return primaryParameters(property.containingDeclaration).firstOrNull { it.name == property.name }
}

/** What each operator is a call of, by the function's name: `a + b` of `plus`, and `a += b` of `plusAssign` or `plus`. */
private fun operatorNames(token: IElementType): List<String> =
    when (token) {
        KtTokens.PLUSEQ -> listOf("plusAssign", "plus")
        KtTokens.MINUSEQ -> listOf("minusAssign", "minus")
        KtTokens.MULTEQ -> listOf("timesAssign", "times")
        KtTokens.DIVEQ -> listOf("divAssign", "div")
        KtTokens.PERCEQ -> listOf("remAssign", "rem")
        KtTokens.PLUS -> listOf("plus")
        KtTokens.MINUS -> listOf("minus")
        KtTokens.MUL -> listOf("times")
        KtTokens.DIV -> listOf("div")
        KtTokens.PERC -> listOf("rem")
        KtTokens.RANGE -> listOf("rangeTo")
        KtTokens.RANGE_UNTIL -> listOf("rangeUntil")
        KtTokens.IN_KEYWORD, KtTokens.NOT_IN -> listOf("contains")
        KtTokens.LT, KtTokens.GT, KtTokens.LTEQ, KtTokens.GTEQ -> listOf("compareTo")
        else -> emptyList()
    }

/**
 * Each place of [file] that is an expression by a mark: what a marked function returns, what a marked property is set to,
 * wherever that is written, or its getter or delegate gives, and what a marked parameter is given, by a call or by its default.
 * A host that knows the names of what takes one, its functions, classes and properties, gives them, [taking], and nothing else
 * is resolved.
 */
fun KaSession.expressionPlaces(
    file: KtFile,
    taking: Set<String>? = null,
): List<ExpressionPlace> {
    // Without the annotation on the class path nothing can be marked.
    if (findClass(EXPRESSION) == null) return emptyList()
    val out = LinkedHashSet<ExpressionPlace>()
    val aliases =
        if (taking == null) {
            emptyMap()
        } else {
            file.importDirectives.associate { it.aliasName to it.importedFqName?.shortName()?.asString() }
        }

    fun takes(name: String?): Boolean = taking == null || name == null || name in taking || aliases[name] in taking

    fun place(
        value: KtExpression?,
        of: String?,
        call: KtCallExpression? = null,
    ) {
        if (value == null) return
        val lambda = value as? KtLambdaExpression ?: (value as? KtLabeledExpression)?.baseExpression as? KtLambdaExpression
        if (lambda != null) {
            // A marked `() -> String` gives what its lambda does.
            if (givesText(lambda)) results(lambda.functionLiteral, call).forEach { place(it, of) }
            return
        }
        out += ExpressionPlace(value.textRange.startOffset, value.textRange.endOffset, of.orEmpty())
    }

    /** What the call [element] stands for gives a marked parameter, of the function called [name] in what is said of it. */
    fun given(
        element: KtElement,
        name: String?,
    ) {
        val call = element.resolveToCall()?.singleFunctionCallOrNull() ?: return
        call.valueArgumentMapping.forEach { (argument, parameter) ->
            if (marked(parameter.symbol)) place(argument, name, element as? KtCallExpression)
        }
        if (takesExpression(call.symbol)) place((call.extensionReceiver as? KaExplicitReceiverValue)?.expression, name)
    }
    PsiTreeUtil.processElements(file, KtElement::class.java) { element ->
        when (element) {
            is KtNamedFunction -> {
                if (mayBeMarked(element) && marked(element.symbol)) results(element).forEach { place(it, element.name) }
            }

            is KtProperty -> {
                if ((mayBeMarked(element) || element.getter?.annotationEntries?.isNotEmpty() == true) && marked(element.symbol)) {
                    place(element.initializer, element.name)
                    delegated(element).forEach { place(it, element.name) }
                    element.getter?.let { getter -> results(getter).forEach { place(it, element.name) } }
                }
            }

            is KtParameter -> {
                val default = element.defaultValue
                if (default != null && element.ownerFunction !is KtFunctionLiteral && marked(element.symbol)) place(default, element.name)
            }

            is KtCallElement -> {
                if ("invoke" in taking.orEmpty() ||
                    takes(calledName(element))
                ) {
                    given(
                        element,
                        calledName(element) ?: element.calleeExpression?.text?.ifEmpty { null } ?: enumOf(element),
                    )
                }
            }

            is KtLambdaExpression -> {
                val call = PsiTreeUtil.getParentOfType(element, KtCallExpression::class.java)
                if (call != null && takes(calledName(call))) {
                    standsFor(element, call)?.takeIf { marked(it) }?.let { f ->
                        results(element.functionLiteral, call).forEach { place(it, f.callableId?.callableName?.asString()) }
                    }
                }
            }

            is KtBinaryExpression -> {
                val token = element.operationToken
                val left = element.left?.let { KtPsiUtil.safeDeparenthesize(it) }
                if (token in KtTokens.ALL_ASSIGNMENTS && left !is KtArrayAccessExpression) {
                    val to = reference(left)
                    val name = to?.getReferencedName()
                    if (to != null && (name == "field" || takes(name)) && assigned(to)) place(element.right, name)
                }
                val names =
                    when {
                        token == KtTokens.IDENTIFIER -> listOf(element.operationReference.getReferencedName())
                        token == KtTokens.EQ && left is KtArrayAccessExpression -> listOf("set")
                        else -> operatorNames(token)
                    }
                if (names.any { takes(it) }) {
                    given(if (token == KtTokens.EQ) left!! else element, names.first())
                }
            }

            // What the function is given by whoever holds the reference is not seen here.
            is KtCallableReferenceExpression -> {
                val to = element.callableReference as? KtNameReferenceExpression
                if (to != null && takes(to.getReferencedName())) {
                    val function = named(to) as? KaFunctionSymbol
                    if (function?.valueParameters?.any { marked(it) } == true) place(element, to.getReferencedName())
                }
            }

            // `name.negated` of a property whose receiver is marked.
            is KtQualifiedExpression -> {
                val to = element.selectorExpression as? KtNameReferenceExpression
                if (to != null && takes(to.getReferencedName()) && takesExpression(named(to) as? KaCallableSymbol)) {
                    place(element.receiverExpression, to.getReferencedName())
                }
            }

            is KtArrayAccessExpression -> {
                val set = (element.parent as? KtBinaryExpression)?.let { it.left == element && it.operationToken == KtTokens.EQ } == true
                if (!set && takes("get")) given(element, "get")
            }
        }
        true
    }
    return out.toList()
}

/** Whether the receiver of [callable] is marked. */
private fun takesExpression(callable: KaCallableSymbol?): Boolean = callable?.receiverParameter?.annotations?.contains(EXPRESSION) == true

/**
 * Whether [e] calls a function or reads a property whose marked receiver is one no text shows, `negated()` in `with(name) { }`, and
 * that is no marked one itself.
 */
private fun KaSession.calledOnAnother(e: KtExpression): Boolean {
    val on =
        when (val call = e.resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>()) {
            null -> return false
            else -> call.partiallyAppliedSymbol.takeIf { takesExpression(it.symbol) }?.extensionReceiver ?: return false
        }
    val implicit = generateSequence(on) { (it as? KaSmartCastedReceiverValue)?.original }.last() as? KaImplicitReceiverValue ?: return false
    return (implicit.symbol as? KaReceiverParameterSymbol)?.annotations?.contains(EXPRESSION) != true
}

/** What the receiver [e] names is, where that is an extension function's: `this` in `fun String.negated()`. */
private fun KaSession.receiver(e: KtThisExpression): KaReceiverParameterSymbol? =
    e.instanceReference.references
        .filterIsInstance<KtReference>()
        .firstNotNullOfOrNull { it.resolveToSymbol() as? KaReceiverParameterSymbol }

/** Whether [lambda] gives a value, text or a list of it, as one a marked parameter holds does, and is no block of markup. */
private fun KaSession.givesText(lambda: KtLambdaExpression): Boolean {
    val type = (lambda.expectedType ?: lambda.expressionType) as? KaFunctionType ?: return false
    return !type.returnType.isUnitType
}

/** The enum of the entry [call] makes, `A(...)`, which names no class. */
private fun enumOf(call: KtCallElement): String? = PsiTreeUtil.getParentOfType(call, KtEnumEntry::class.java)?.containingClass()?.name

/** The name [call] is written with; null for `this(...)`, `super(...)` and what is called without one. */
private fun calledName(call: KtCallElement): String? {
    val callee = call.calleeExpression.let { if (it is KtConstructorCalleeExpression) it.constructorReferenceExpression else it }
    return (callee as? KtSimpleNameExpression)?.getReferencedName()
}

/** Whether what [to] names, on the left of an assignment, is a marked property, or the `field` of one. */
private fun KaSession.assigned(to: KtNameReferenceExpression): Boolean {
    val symbol = named(to)
    return marked(if (symbol is KaBackingFieldSymbol) symbol.owningProperty else symbol)
}

/** The function of a `fun interface` that [lambda], given to [call], stands for: `Loads { get("/x") }`. */
private fun KaSession.standsFor(
    lambda: KtLambdaExpression,
    call: KtCallExpression,
): KaFunctionSymbol? =
    sequenceOf(lambda.expectedType, call.expressionType.takeIf { call.lambdaArguments.any { it.getLambdaExpression() == lambda } })
        .mapNotNull { (it as? KaClassType)?.symbol as? KaNamedClassSymbol }
        .firstOrNull { it.isFun }
        ?.memberScope
        ?.callables
        ?.filterIsInstance<KaNamedFunctionSymbol>()
        ?.singleOrNull { it.modality == KaSymbolModality.ABSTRACT }

/** What the delegate of [property] gives: what `lazy` returns, nothing of one that is marked, and the delegate itself of any other. */
private fun KaSession.delegated(property: KtProperty): List<KtExpression> {
    val delegate = property.delegateExpression ?: return emptyList()
    val reads =
        property.delegate
            ?.references
            ?.filterIsInstance<KtReference>()
            ?.flatMap { it.resolveToSymbols() }
            .orEmpty()
    if (reads.any { (it as? KaCallableSymbol)?.callableId?.callableName?.asString() == "getValue" && marked(it) }) return emptyList()
    if (delegate is KtCallableReferenceExpression &&
        marked(named(delegate.callableReference as KtNameReferenceExpression))
    ) {
        return emptyList()
    }
    val lambda = lazyLambda(property) ?: return listOf(delegate)
    return results(lambda.functionLiteral, delegate as KtCallExpression)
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

/** What [lambda], given to [call] where it is given to one, gives: its last statement, and what each `return` to its label does. */
private fun results(
    lambda: KtFunctionLiteral,
    call: KtCallExpression?,
): List<KtExpression> {
    val body = lambda.bodyExpression ?: return emptyList()
    val label = (lambda.parent.parent as? KtLabeledExpression)?.getLabelName() ?: call?.let { calledName(it) }
    val returns = PsiTreeUtil.findChildrenOfType(body, KtReturnExpression::class.java).filter { it.getLabelName() == label }
    return listOfNotNull(body.statements.lastOrNull()?.takeIf { it !is KtReturnExpression }) + returns.mapNotNull { it.returnedExpression }
}
