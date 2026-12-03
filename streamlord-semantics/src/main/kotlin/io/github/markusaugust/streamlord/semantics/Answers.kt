package io.github.markusaugust.streamlord.semantics

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.util.PsiTreeUtil
import io.github.markusaugust.streamlord.analysis.ValueAnswer
import io.github.markusaugust.streamlord.analysis.ValueQuestion
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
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

/** A declaration longer than this is not sent: the analysis reads each it is given as a file. */
private const val LONGEST_DECLARATION = 20_000

/** The answer to each value the analysis asks about in [file], by the range it asks by. */
fun KaSession.valueAnswers(
    file: KtFile,
    questions: List<ValueQuestion>,
): Map<Pair<Int, Int>, ValueAnswer> =
    questions
        .mapNotNull { q -> expressionAt(file, q.start, q.end)?.let { q to it } }
        .associate { (q, e) ->
            val type = written(e.expressionType)
            val constant = e.evaluate() != null || enumEntry(e) || enumProperty(e)
            // The analysis reads a declaration only of a value its type leaves open.
            val target = if (!constant && (type == null || type == "kotlin.String" || type == "kotlin.String?")) declared(e) else null
            val source = target?.psi?.takeIf { (it.containingFile as? KtFile)?.isCompiled == false } as? KtDeclaration
            val here = source?.takeIf { it.containingFile.originalFile == file.originalFile }
            val declaration =
                when {
                    here != null || target == null -> null
                    source != null -> elsewhere(source)
                    else -> packageAndMark(target, held = callsHeld(e))
                }
            val name = (here as? PsiNameIdentifierOwner)?.nameIdentifier?.textRange?.startOffset
            (q.start to q.end) to ValueAnswer(type, constant, declaration, name)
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

/** The declaration [ref] names, compiled or not. */
private fun KaSession.symbol(ref: KtNameReferenceExpression): KaSymbol? =
    ref.references
        .filterIsInstance<KtReference>()
        .firstOrNull()
        ?.resolveToSymbol()

/** The declaration [ref] names, where it names one. */
private fun KaSession.named(ref: KtNameReferenceExpression): KaSymbol? = symbol(ref)?.let { original(it) }

/**
 * The declaration [symbol] is written as: a Java getter read as a property is the getter, and a member a class inherits by
 * delegation, or from a generic class, is that of the type it comes from. One two supertypes declare is that of the one that
 * overrides the other, and none where neither does: it would be whichever is written first.
 */
private fun KaSession.original(symbol: KaSymbol): KaSymbol? =
    when {
        symbol is KaSyntheticJavaPropertySymbol -> {
            original(symbol.javaGetterSymbol)
        }

        symbol !is KaCallableSymbol -> {
            symbol
        }

        symbol.origin == KaSymbolOrigin.INTERSECTION_OVERRIDE -> {
            val inherited = symbol.directlyOverriddenSymbols.toList()
            inherited.singleOrNull { one -> inherited.all { it == one || it in one.allOverriddenSymbols } }?.let { original(it) }
        }

        symbol.origin == KaSymbolOrigin.DELEGATED || symbol.origin == KaSymbolOrigin.SUBSTITUTION_OVERRIDE -> {
            symbol.fakeOverrideOriginal
        }

        else -> {
            symbol
        }
    }

/** `Tab.HOME`, or its `name`: an entry of a Kotlin enum, which K2 folds into no constant. */
private fun KaSession.enumEntry(expr: KtExpression): Boolean {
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
    // By the symbol, which an entry of a compiled enum has too, where its source is not in sight. Of Kotlin's alone: a Java
    // enum's toString is the enum's own to write.
    val named = (name as? KtNameReferenceExpression)?.let { symbol(it) } as? KaEnumEntrySymbol ?: return false
    return named.origin == KaSymbolOrigin.SOURCE || named.origin == KaSymbolOrigin.LIBRARY
}

/**
 * `c.css` of an enum entry: a `val` of the enum's primary constructor, neither open nor overriding, which every entry calls
 * with a literal without a template there. Whichever entry it is, the text is the author's. The reference resolves to the
 * enum it names, a nested one of the same name apart.
 */
private fun KaSession.enumProperty(expr: KtExpression): Boolean {
    val e = KtPsiUtil.safeDeparenthesize(expr) as? KtQualifiedExpression ?: return false
    val parameter = (e.selectorExpression as? KtNameReferenceExpression)?.let { named(it) }?.psi as? KtParameter ?: return false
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

/**
 * The property or the function that the whole of [expr] names: one of Kotlin, or a method or a field of another language.
 * A compiled one has source in an IDE, which decompiles it, and none in a standalone session, so it is told by what kind
 * it is.
 */
private fun KaSession.declared(expr: KtExpression): KaSymbol? {
    val target = reference(expr)?.let { named(it) } ?: return null
    return target.takeIf {
        when (val psi = it.psi) {
            null -> it.origin == KaSymbolOrigin.LIBRARY && (it is KaNamedFunctionSymbol || it is KaPropertySymbol)
            is KtParameter -> psi.hasValOrVar()
            else -> psi is KtProperty || psi is KtNamedFunction || psi is PsiMethod || it is KaJavaFieldSymbol
        }
    }
}

/** Whether [expr] calls what a property or a field holds, `c.render()` of a `val render: () -> String`. */
private fun KaSession.callsHeld(expr: KtExpression): Boolean {
    val name = reference(expr) ?: return false
    return (name.parent as? KtCallExpression)?.calleeExpression == name && symbol(name) !is KaNamedFunctionSymbol
}

/**
 * Of a declaration that is compiled or not Kotlin, the package, which says whose it is, and after it, where the declaration
 * is marked with a language, a function that carries the mark. What the mark means is the analysis's to say. A mark that
 * Kotlin compiled to a constructor's parameter alone is not read: nothing compiled says which property that declares. Nor is
 * that of a declaration whose value is [held] and called: it says nothing of what the call gives.
 */
private fun packageAndMark(
    target: KaSymbol,
    held: Boolean,
): String? {
    val pkg = (target as? KaCallableSymbol)?.callableId?.let { "package ${it.packageName.asString()}\n" } ?: return null
    if (held) return pkg
    // Kotlin compiles the mark of a property to its field or its getter.
    val marked = if (target is KaPropertySymbol) listOf(target.backingFieldSymbol, target.getter) else listOf(target)
    val language =
        marked.firstNotNullOfOrNull { on ->
            val value =
                on
                    ?.annotations
                    ?.get(LANGUAGE)
                    ?.firstOrNull()
                    ?.arguments
                    ?.firstOrNull { it.name.asString() == "value" }
            (value?.expression as? KaAnnotationValue.ConstantValue)?.value?.value as? String
        }
    // It is written into code, which any other text could add to.
    if (language == null || !language.all(Char::isLetterOrDigit)) return pkg
    return "$pkg@${LANGUAGE.asFqNameString()}(\"$language\")\nfun marked(): String\n"
}

private val LANGUAGE = ClassId.fromString("org/intellij/lang/annotations/Language")

/**
 * A declaration of another file as the analysis reads one: after its file's package and imports, which say what its
 * names mean, and in the head of the class that holds it, which says whether another may stand in for it. A property
 * of a constructor is written without its default, which is no value of it.
 */
private fun elsewhere(target: KtDeclaration): String? {
    val holder = target.containingKtFile
    val pkg = holder.packageDirective?.text.orEmpty()
    val owner = target.containingClassOrObject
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
