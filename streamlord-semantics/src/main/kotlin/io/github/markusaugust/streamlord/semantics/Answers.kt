package io.github.markusaugust.streamlord.semantics

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.util.PsiTreeUtil
import io.github.markusaugust.streamlord.analysis.ValueAnswer
import io.github.markusaugust.streamlord.analysis.ValueQuestion
import io.github.markusaugust.streamlord.analysis.scalarType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotated
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.singleCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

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
            val constant =
                e.evaluate() != null || ownEnum(e.expressionType) || enumName(e) || enumProperty(e) || fixedText(e) || ownElement(e)
            // The analysis reads a declaration only of a value its type leaves open.
            val target = if (!constant && (type == null || type == "kotlin.String" || type == "kotlin.String?")) declared(e) else null
            val source = target?.psi?.takeIf { (it.containingFile as? KtFile)?.isCompiled == false } as? KtDeclaration
            val here = source?.takeIf { it.containingFile.originalFile == file.originalFile }
            val declaration =
                when {
                    here != null || target == null -> null
                    source != null -> elsewhere(source)
                    else -> (target as? KaCallableSymbol)?.callableId?.let { "package ${it.packageName.asString()}\n" }
                }
            val name = (here as? PsiNameIdentifierOwner)?.nameIdentifier?.textRange?.startOffset
            (q.start to q.end) to ValueAnswer(type, constant, declaration, name, language(e), map = isMap(e.expressionType))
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

private val MAP = StandardClassIds.Map

/** Whether [type] is a Map, or a class that is one, and not null. */
private fun KaSession.isMap(type: KaType?): Boolean =
    type != null && type.isSubtypeOf(MAP) && (type is KaFlexibleType || !type.isMarkedNullable)

/** The declaration [ref] names, compiled or not. */
private fun KaSession.symbol(ref: KtNameReferenceExpression): KaSymbol? =
    ref.references
        .filterIsInstance<KtReference>()
        .firstOrNull()
        ?.resolveToSymbol()

/** The declaration [ref] names, where it names one. */
internal fun KaSession.named(ref: KtNameReferenceExpression): KaSymbol? = symbol(ref)?.let { original(it) }

/**
 * The declaration [symbol] is written as: a Java getter read as a property is the getter, and a member a class inherits by
 * delegation, or from a generic class, is that of the type it comes from. One two supertypes declare is that of the one that
 * overrides the other, and none where neither does: it would be whichever is written first.
 */
internal fun KaSession.original(symbol: KaSymbol): KaSymbol? =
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

/** `order.status.name` of any enum: one of the words its entries are named by, which no enum can write otherwise. */
private fun KaSession.enumName(expr: KtExpression): Boolean {
    val e = KtPsiUtil.safeDeparenthesize(expr) as? KtQualifiedExpression ?: return false
    if (e.selectorExpression?.text != "name") return false
    return (reference(e)?.let { symbol(it) } as? KaCallableSymbol)?.callableId?.asSingleFqName()?.asString() == "kotlin.Enum.name"
}

/**
 * `Conf.mode`, `TOP` or a `var` of a function: a value that is only ever a word of the author's, a literal of words and numbers, as
 * [fixedValues] and [word] read it. Not one with a tag or an entity in it, which is markup, nor a property of an instance, which a JSON library
 * fills from a request though it is a `val`.
 */
private fun KaSession.fixedText(expr: KtExpression): Boolean = fixedValues(expr) { word(it) }

/**
 * Whether each value what [expr] names can have is one [each] takes, where nothing else can give it one and nobody stands in for
 * it: what a final `val` is set to, or what `by lazy { }` gives, at top level, in an object, an enum or a function; and what a
 * `var` of a function is set to, here and in each assignment to it, where none adds to it. See [fixedText].
 */
private fun KaSession.fixedValues(
    expr: KtExpression,
    each: (KtExpression) -> Boolean,
): Boolean {
    val e = KtPsiUtil.safeDeparenthesize(expr)
    val name = (e as? KtQualifiedExpression)?.selectorExpression ?: e
    val symbol = (name as? KtNameReferenceExpression)?.let { named(it) } ?: return false
    val property = symbol.psi as? KtProperty ?: return false
    val holder = property.containingClassOrObject
    val instance = !property.isLocal && !property.isTopLevel && holder !is KtObjectDeclaration && (holder as? KtClass)?.isEnum() != true
    // Final as Kotlin reads it: an `override` of an enum is open, and an entry may give it another value. A local is no property.
    val open = (symbol as? KaPropertySymbol)?.let { it.modality != KaSymbolModality.FINAL } == true
    if (property.getter != null || instance || open) return false
    val first = property.initializer ?: lazyValue(property) ?: return false
    if (!each(first)) return false
    if (!property.isVar) return true
    if (!property.isLocal) return false
    for (change in PsiTreeUtil.findChildrenOfAnyType(property.parent, KtBinaryExpression::class.java, KtUnaryExpression::class.java)) {
        // A comparison reads it; an assignment of anything but `=` adds to it, `++` and `--` among them.
        val token = (change as? KtBinaryExpression)?.operationToken ?: (change as KtUnaryExpression).operationToken
        if (token !in KtTokens.ALL_ASSIGNMENTS && token != KtTokens.PLUSPLUS && token != KtTokens.MINUSMINUS) continue
        val target = (if (change is KtBinaryExpression) change.left else (change as KtUnaryExpression).baseExpression) ?: continue
        val written = KtPsiUtil.safeDeparenthesize(target) as? KtNameReferenceExpression ?: continue
        if (written.getReferencedName() != property.name || symbol(written)?.psi != property) continue
        val set = (change as? KtBinaryExpression)?.takeIf { token == KtTokens.EQ }?.right ?: return false
        if (!each(set)) return false
    }
    return true
}

/** What `by lazy { "a" }` gives, Kotlin's own `lazy` read by Kotlin's own `getValue`, where its lambda is that one value. */
private fun KaSession.lazyValue(property: KtProperty): KtExpression? {
    val call = property.delegateExpression as? KtCallExpression ?: return null
    if (resolvedName(call.calleeExpression ?: return null) != "kotlin.lazy") return null
    // A `getValue` of the code's own on Lazy would read it otherwise.
    val reads =
        property.delegate
            ?.references
            ?.filterIsInstance<KtReference>()
            ?.flatMap { it.resolveToSymbols() }
            .orEmpty()
    val getValue = reads.mapNotNull { (it as? KaCallableSymbol)?.callableId }.filter { it.callableName.asString() == "getValue" }
    if (getValue.isEmpty() || getValue.any { it.packageName.asString() != "kotlin" }) return null
    return call.lambdaArguments
        .singleOrNull()
        ?.getLambdaExpression()
        ?.bodyExpression
        ?.statements
        ?.singleOrNull()
}

/**
 * A literal without a tag or an entity in it, as Kotlin reads its escapes, whose templates are numbers, Booleans or values of an
 * enum of [ownEnum]: the author's words, and digits.
 */
private fun KaSession.word(expr: KtExpression): Boolean {
    val text = KtPsiUtil.safeDeparenthesize(expr) as? KtStringTemplateExpression ?: return false
    return text.entries.all { entry ->
        val value = (entry as? KtStringTemplateEntryWithExpression)?.expression
        if (value != null) {
            scalarType(written(value.expressionType) ?: return@all false) || ownEnum(value.expressionType)
        } else {
            val read = (entry as? KtEscapeStringTemplateEntry)?.unescapedValue ?: entry.text
            '<' !in read && '&' !in read
        }
    }
}

/**
 * Whether [type] is a Kotlin enum whose values each write the name of an entry the author wrote: its `toString` is Enum's own,
 * and no entry declares one of its own, nor a delegate it hands `toString` to. Of a compiled enum Kotlin keeps no entry's body,
 * so one is taken only where no entry has a class file of its own, which an entry with a body has. A library whose classes a
 * shrinker renamed may hide one.
 */
private fun KaSession.ownEnum(type: KaType?): Boolean {
    val enum = (((type as? KaFlexibleType)?.lowerBound ?: type) as? KaClassType)?.symbol as? KaNamedClassSymbol ?: return false
    if (enum.classKind != KaClassKind.ENUM_CLASS) return false
    if (enum.origin != KaSymbolOrigin.SOURCE && enum.origin != KaSymbolOrigin.LIBRARY) return false
    val toString =
        enum.memberScope
            .callables(TO_STRING)
            .filterIsInstance<KaNamedFunctionSymbol>()
            .singleOrNull { it.valueParameters.isEmpty() }
    if (toString?.fakeOverrideOriginal?.callableId != ENUM_TO_STRING) return false
    if (enum.origin == KaSymbolOrigin.LIBRARY) {
        // Kotlin keeps no entry's body in a compiled enum, but compiles each entry that has one to a class of its own beside it.
        val id = enum.classId ?: return false
        val file =
            id.packageFqName
                .asString()
                .replace('.', '/')
                .let { if (it.isEmpty()) "" else "$it/" } +
                id.relativeClassName.asString().replace('.', '$')
        val names =
            enum.staticDeclaredMemberScope.callables
                .filterIsInstance<KaEnumEntrySymbol>()
                .map { "$file$${it.name.asString()}.class" }
        return classFiles(enum)?.alone("$file.class", names.toList()) == true
    }
    val entries = (enum.psi as? KtClass)?.declarations?.filterIsInstance<KtEnumEntry>().orEmpty()
    return entries.none { entry -> entry.body?.declarations?.any { (it as? KtNamedFunction)?.name == "toString" } == true }
}

/**
 * The class files of the library that holds [symbol]: beside the file IntelliJ decompiled it from, or in a folder or a jar of
 * the library, where a standalone session gives no file. Null where neither is known.
 */
private fun KaSession.classFiles(symbol: KaNamedClassSymbol): ClassFiles? {
    val own =
        symbol.psi
            ?.containingFile
            ?.virtualFile
            ?.takeIf { it.extension == "class" }
    if (own != null) {
        var root = own.parent
        repeat(
            symbol.classId
                ?.packageFqName
                ?.pathSegments()
                ?.size ?: return null,
        ) { root = root?.parent }
        return ClassFiles(root, emptyList())
    }
    val roots = (symbol.containingModule as? KaLibraryModule)?.binaryRoots.orEmpty()
    return if (roots.isEmpty()) null else ClassFiles(null, roots)
}

/** Class files under [folder], or in [roots], folders and jars. */
private class ClassFiles(
    private val folder: VirtualFile?,
    private val roots: Collection<Path>,
) {
    /**
     * Whether the class file [own] stands here with none of [others] beside it, by the root that holds it, read once and
     * remembered: false where a root cannot be read, and null where [own] stands nowhere here.
     */
    fun alone(
        own: String,
        others: List<String>,
    ): Boolean? {
        if (folder != null) {
            return if (folder.findFileByRelativePath(own) == null) null else others.none { folder.findFileByRelativePath(it) != null }
        }
        return ALONE.getOrPut("$own ${roots.hashCode()}") {
            roots.firstNotNullOfOrNull { root -> runCatching { alone(root, own, others) }.getOrDefault(false) } ?: return null
        }
    }

    private fun alone(
        root: Path,
        own: String,
        others: List<String>,
    ): Boolean? =
        if (Files.isDirectory(root)) {
            if (!Files.exists(root.resolve(own))) null else others.none { Files.exists(root.resolve(it)) }
        } else {
            ZipFile(root.toFile()).use { zip -> if (zip.getEntry(own) == null) null else others.none { zip.getEntry(it) != null } }
        }

    private companion object {
        /** What was found of a compiled enum in a session's class path, which the session reads whole each time. */
        val ALONE = ConcurrentHashMap<String, Boolean>()
    }
}

private val TO_STRING = Name.identifier("toString")
private val ENUM_TO_STRING = CallableId(StandardClassIds.Enum, TO_STRING)

/**
 * `it` of `listOf("a", "b").forEach { }`, `p` of `for (p in Lists.pages)`, `(k, v)` of a map's entries, and `Lists.pages[0]`:
 * an element of a list, a set or a map of the author's words, which no Kotlin code adds to but by a cast. A lookup in a map may
 * give null, which is no text from outside either.
 */
private fun KaSession.ownElement(expr: KtExpression): Boolean {
    val e = KtPsiUtil.safeDeparenthesize(expr)
    if (e is KtArrayAccessExpression) {
        // `List.get` or `Map.get`: the name leaves the class out, and both are Kotlin's.
        if (resolvedName(e) != "$KOTLIN_COLLECTIONS.get") return false
        return e.arrayExpression?.let { ownCollection(it, valuesOnly = true) } == true
    }
    val ref = e as? KtNameReferenceExpression ?: return false
    return iteratedBy(ref)?.let { ownCollection(it) } == true
}

/** What the element [ref] names is taken from: what a `for` goes through, or what a call such as `forEach` is called on. */
private fun KaSession.iteratedBy(ref: KtNameReferenceExpression): KtExpression? {
    val declared = symbol(ref)?.psi
    // `it` is declared by the lambda itself, and `(k, v)` by the parameter they are taken from.
    if (declared is KtFunctionLiteral) return calledOn(declared.parent as? KtLambdaExpression ?: return null)
    val parameter =
        declared as? KtParameter ?: (declared as? KtDestructuringDeclarationEntry)?.parent?.parent as? KtParameter ?: return null
    (parameter.parent as? KtForExpression)?.takeIf { it.loopParameter == parameter }?.let { return it.loopRange }
    return calledOn((parameter.ownerFunction as? KtFunctionLiteral)?.parent as? KtLambdaExpression ?: return null)
}

/** What the call [lambda] is handed to is called on, where the call resolves to one of Kotlin's that hands it each element. */
private fun KaSession.calledOn(lambda: KtLambdaExpression): KtExpression? {
    val call = PsiTreeUtil.getParentOfType(lambda, KtCallExpression::class.java) ?: return null
    if (call.lambdaArguments.none { it.getLambdaExpression() == lambda }) return null
    val name = call.calleeExpression as? KtNameReferenceExpression ?: return null
    if (resolvedName(name)?.removePrefix("$KOTLIN_COLLECTIONS.") !in ELEMENT_CALLS) return null
    return (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression
}

/** Kotlin's calls that hand a lambda each element of what they are called on, or its index. */
private val ELEMENT_CALLS =
    setOf(
        "forEach",
        "forEachIndexed",
        "onEach",
        "map",
        "mapIndexed",
        "mapNotNull",
        "filter",
        "filterNot",
        "any",
        "all",
        "none",
        "find",
        "first",
        "joinToString",
    )

private const val KOTLIN_COLLECTIONS = "kotlin.collections"

/**
 * The function [call] resolves to, by its package and its name as declared: `kotlin.collections.forEach`. What an import alias or a
 * function of the code's own of the same name stands for is told apart, as the name written is not.
 */
private fun KaSession.resolvedName(call: KtElement): String? {
    val resolved =
        (call as? KtNameReferenceExpression)?.let { symbol(it) as? KaCallableSymbol }
            ?: call.resolveToCall()?.singleCallOrNull<KaCallableMemberCall<*, *>>()?.symbol
    val id = resolved?.callableId ?: return null
    return "${id.packageName.asString()}.${id.callableName.asString()}"
}

/**
 * A `listOf`, `setOf` or `mapOf` of the author's words, written in place or held in a `val` nothing can change, followed as far as the
 * analysis follows a value. Of a map read by a key only the values count, [valuesOnly].
 */
private fun KaSession.ownCollection(
    expr: KtExpression,
    valuesOnly: Boolean = false,
    links: Int = 0,
): Boolean {
    val e = KtPsiUtil.safeDeparenthesize(expr)
    val call = e as? KtCallExpression
    val name = call?.calleeExpression as? KtNameReferenceExpression
    // `pages.filter { }` and `pages.sorted()` hold only what `pages` holds.
    val part =
        (e as? KtQualifiedExpression)?.takeIf { q ->
            q.selectorExpression.let { it is KtCallExpression && resolvedName(it) in PARTS }
        }
    // A pair of a map is whole there, its key with it, `m.toList()[0]`.
    if (part != null) return links < VALUE_DEPTH && ownCollection(part.receiverExpression, false, links + 1)
    if (call == null || name == null) {
        return links < VALUE_DEPTH && fixedValues(e) { ownCollection(it, valuesOnly, links + 1) }
    }
    val made = resolvedName(name)?.removePrefix("$KOTLIN_COLLECTIONS.")
    if (made !in FIXED_COLLECTIONS) return false
    return call.valueArguments.all { argument ->
        val value = argument.getArgumentExpression() ?: return@all false
        val pair = (value as? KtBinaryExpression)?.takeIf { kotlinTo(it) } ?: return@all made != "mapOf" && word(value)
        listOfNotNull(pair.right, pair.left.takeUnless { valuesOnly && made == "mapOf" }).all(::word) && pair.left != null
    }
}

/** Whether [pair] is `a to b` with Kotlin's own `to`. */
private fun KaSession.kotlinTo(pair: KtBinaryExpression): Boolean = resolvedName(pair) == "kotlin.to"

/** Kotlin's calls that give some of the elements of what they are called on, in some order, and nothing else. */
private val PARTS =
    listOf(
        "filter",
        "filterNot",
        "filterKeys",
        "filterValues",
        "sorted",
        "sortedDescending",
        "sortedBy",
        "sortedByDescending",
        "reversed",
        "asReversed",
        "distinct",
        "distinctBy",
        "take",
        "takeLast",
        "drop",
        "dropLast",
        "takeWhile",
        "dropWhile",
        "toList",
        "toSet",
    ).map { "$KOTLIN_COLLECTIONS.$it" }.toSet()

/** Kotlin's collections that no Kotlin code adds to but by a cast. */
private val FIXED_COLLECTIONS = setOf("listOf", "setOf", "mapOf")

/** How many `val`s the analysis follows a value through, as its own reading does. */
private const val VALUE_DEPTH = 4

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
internal fun reference(expr: KtExpression?): KtNameReferenceExpression? =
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

/**
 * The language of what gives [expr], the function it calls or what it reads, as Kotlin resolves both the call and the mark:
 * of `giver()`, which calls what a property holds, not the property [declared] finds. A call with an argument too few, as
 * while it is typed, is the one it would be. Kotlin compiles the mark of a property to its field or its getter, and one of a
 * constructor's to the parameter: of a compiled class nothing says which property that declares.
 */
private fun KaSession.language(expr: KtExpression): String? {
    var e = KtPsiUtil.safeDeparenthesize(expr)
    while (true) {
        val inner = if (e is KtPostfixExpression && e.operationToken == KtTokens.EXCLEXCL) e.baseExpression else givenBy(e)
        e = KtPsiUtil.safeDeparenthesize(inner ?: break)
    }
    // A name a destructuring declaration declares is what the component it calls gives.
    val entry = (e as? KtNameReferenceExpression)?.let { symbol(it)?.psi as? KtDestructuringDeclarationEntry }
    val called = (entry ?: e).resolveToCall()?.singleCallOrNull<KaCallableMemberCall<*, *>>()?.symbol ?: return null
    return (original(called) as? KaCallableSymbol)?.let { languageOn(it) }
}

/**
 * What gives the value of [e] whole, by what Kotlin resolves it to: what a cast is of, the receiver of a function of Kotlin's that
 * gives its receiver, and the last value of the lambda of one that gives its lambda's, unless a labelled `return` in the lambda
 * gives another (#438).
 */
private fun KaSession.givenBy(e: KtExpression): KtExpression? {
    if (e is KtBinaryExpressionWithTypeRHS && e.operationReference.getReferencedNameElementType() in CASTS) return e.left
    val call = (e as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression ?: e as? KtCallExpression ?: return null
    val name = call.calleeExpression as? KtNameReferenceExpression ?: return null
    return when (resolvedName(name)) {
        in RECEIVER_GIVEN -> {
            (e as? KtQualifiedExpression)?.receiverExpression
        }

        in LAMBDA_GIVEN -> {
            val body =
                call.lambdaArguments
                    .singleOrNull()
                    ?.getLambdaExpression()
                    ?.bodyExpression ?: return null
            if (PsiTreeUtil.findChildrenOfType(body, KtReturnExpression::class.java).any { it.getLabelName() != null }) return null
            body.statements.lastOrNull()
        }

        else -> {
            null
        }
    }
}

private val CASTS = setOf(KtTokens.AS_KEYWORD, KtTokens.AS_SAFE)
private val RECEIVER_GIVEN = setOf("kotlin.also", "kotlin.apply", "kotlin.takeIf", "kotlin.takeUnless")
private val LAMBDA_GIVEN = setOf("kotlin.run", "kotlin.let", "kotlin.with")

/** The language [target] is marked with, a function, a parameter, a variable or a property. */
internal fun KaSession.languageOn(target: KaCallableSymbol): String? {
    // A property of a constructor and the `component1()` a data class has of it are both the parameter.
    val marked: List<KaAnnotated?> =
        listOf(target, (target.psi as? KtParameter)?.symbol) +
            if (target is KaPropertySymbol) listOf(target.backingFieldSymbol, target.getter) else emptyList()
    return marked.firstNotNullOfOrNull { on -> on?.annotations?.firstNotNullOfOrNull(::languageOf) }
}

/**
 * The language [mark] names, unless it is the receiver's, which Kotlin has on the function. One that resolves to no class,
 * as before the project's libraries are in place, is read as it is written.
 */
private fun languageOf(mark: KaAnnotation): String? {
    val written = mark.psi as? KtAnnotationEntry
    if (written?.useSiteTarget?.getAnnotationUseSiteTarget() == AnnotationUseSiteTarget.RECEIVER) return null
    if (mark.classId == LANGUAGE) {
        val value = mark.arguments.firstOrNull { it.name.asString() == "value" }?.expression
        return (value as? KaAnnotationValue.ConstantValue)?.value?.value as? String
    }
    // What does not resolve has a class of a special name, `<error>`.
    if (mark.classId?.shortClassName?.isSpecial == false || written?.shortName != LANGUAGE.shortClassName) return null
    val arguments = written.valueArguments
    val value = arguments.firstOrNull { it.getArgumentName()?.asName?.asString() == "value" } ?: arguments.firstOrNull { !it.isNamed() }
    return (value?.getArgumentExpression() as? KtStringTemplateExpression)?.entries?.singleOrNull()?.text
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
