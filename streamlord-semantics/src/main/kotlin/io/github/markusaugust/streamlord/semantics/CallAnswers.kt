package io.github.markusaugust.streamlord.semantics

import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parents
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.startOffset

private const val STREAMLORD = "io.github.markusaugust.streamlord."

/** The official SDK, and the calls of it that send what Streamlord's do to the same client. */
private const val OFFICIAL_SDK = "dev.datastar.kotlin."
private val OFFICIAL_CALLS = setOf("patchElements", "executeScript")

/**
 * Whether a call named [name] in [file] is judged as the official SDK's where it resolves to that: not in a file that imports Streamlord
 * as well, where what Streamlord refuses and escapes would be said of it.
 */
internal fun judgedAsOfficial(
    file: KtFile,
    name: String,
): Boolean =
    name in OFFICIAL_CALLS &&
        file.importDirectives.none {
            it.importPath
                ?.pathStr
                .orEmpty()
                .startsWith(STREAMLORD)
        }

/** A mark on a literal itself, or on what it stands in: `// language=HTML` or `@Language("HTML")`. */
private val MARK = Regex("""language\s*=|@(?:\w+:)?(?:[\w.]+\.)?Language\b""")

private val TRIMS = setOf("trimIndent", "trimMargin")

/**
 * Whose the call in [file] whose name starts at [nameStart] is: true where it is of something else than Streamlord's, false for
 * Streamlord's, a function that overrides one of Streamlord's, and a call of the official SDK's that is [judgedAsOfficial], and null
 * where it does not resolve.
 */
fun KaSession.foreign(
    file: KtFile,
    nameStart: Int,
): Boolean? {
    val name = PsiTreeUtil.getParentOfType(file.findElementAt(nameStart), KtNameReferenceExpression::class.java, false) ?: return null
    val call = name.parent as? KtCallExpression
    if (call?.calleeExpression != name || name.startOffset != nameStart) return null
    val called = call.resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>()?.symbol ?: return null
    val declared = original(called) as? KaCallableSymbol ?: return null
    val packages = (sequenceOf(declared) + declared.allOverriddenSymbols).map { packageOf(it)?.let { p -> "$p." } }.toList()
    val ours =
        packages.any {
            it != null &&
                (it.startsWith(STREAMLORD) || (it.startsWith(OFFICIAL_SDK) && judgedAsOfficial(file, name.text)))
        }
    return if (ours) {
        false
    } else if (packages.all { it != null }) {
        true
    } else {
        null
    }
}

/** The package [symbol] is declared in: a class in a function has no name of its own to tell it by, but its file has. */
private fun KaSession.packageOf(symbol: KaCallableSymbol): String? {
    val id = if (symbol is KaConstructorSymbol) symbol.containingClassId?.packageFqName else symbol.callableId?.packageName
    return (id ?: (symbol.psi?.containingFile as? KtFile)?.packageFqName)?.asString()
}

/**
 * Whether the literal of [file] that starts at [literalStart], its dollars counted into it, is handed to a parameter or set to a
 * property that is marked as HTML, alone, trimmed or in a sum: false where that is not marked so. Null where it is neither, or
 * Kotlin cannot say, or a mark further out may be the literal's own, as of the function it stands in, which the text reads.
 */
fun KaSession.markedHtml(
    file: KtFile,
    literalStart: Int,
    marks: LanguageMarks = LanguageMarks(file),
): Boolean? {
    val text = file.viewProvider.contents
    val quote = (literalStart until text.length).firstOrNull { text[it] != '$' } ?: return null
    var whole: KtExpression =
        PsiTreeUtil.getParentOfType(file.findElementAt(quote), KtStringTemplateExpression::class.java, false) ?: return null
    while (true) whole = summed(whole) ?: trimmed(whole) ?: break
    val target = takes(whole) ?: return null
    if (languageOn(target).equals("HTML", ignoreCase = true)) return true
    val outermost = whole.parents(withSelf = true).first { it.parent is KtFile }
    return if (marks.between(outermost.startOffset, whole.startOffset)) null else false
}

/** Where a mark of a language is written in [file], a comment or an annotation, found once for all its literals. */
class LanguageMarks(
    file: KtFile,
) {
    private val starts by lazy { MARK.findAll(file.viewProvider.contents).map { it.range.first }.toList() }

    internal fun between(
        from: Int,
        to: Int,
    ): Boolean = starts.binarySearch(from).let { starts.getOrNull(if (it < 0) -it - 1 else it) }?.let { it < to } == true
}

/** The sum [part] is of. */
private fun summed(part: KtExpression): KtExpression? = (part.parent as? KtBinaryExpression)?.takeIf { it.operationToken == KtTokens.PLUS }

/** `"""..""".trimIndent()` of [literal], which is the markup it was. */
private fun trimmed(literal: KtExpression): KtExpression? =
    (literal.parent as? KtQualifiedExpression)?.takeIf {
        it.receiverExpression == literal && (it.selectorExpression as? KtCallExpression)?.calleeExpression?.text in TRIMS
    }

/** The parameter [value] is handed to, or the property it is set to. */
private fun KaSession.takes(value: KtExpression): KaCallableSymbol? {
    val parent = value.parent
    if (parent is KtBinaryExpression && parent.operationToken == KtTokens.EQ && parent.right == value) {
        return reference(parent.left)?.let { named(it) } as? KaCallableSymbol
    }
    if (parent !is KtValueArgument) return null
    val call = PsiTreeUtil.getParentOfType(parent, KtCallElement::class.java) ?: return null
    // Only of a call that is whole: a literal handed to the likeliest of several may be marked by the wrong one.
    val resolved = call.resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>() as? KaFunctionCall<*>
    return resolved?.valueArgumentMapping?.get(value)?.symbol
}
