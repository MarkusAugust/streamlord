package no.sobernetics.streamlord.semantics

import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.startOffset

private const val STREAMLORD = "no.sobernetics.streamlord."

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

/**
 * Whose the call in [file] whose name starts at [nameStart] is: true where it is of something else than Streamlord's, false for
 * Streamlord's, a function that overrides one of Streamlord's, and a call of the official SDK's that is [judgedAsOfficial], and null
 * where it does not resolve.
 */
fun KaSession.foreign(
    file: KtFile,
    nameStart: Int,
): Boolean? = whose(file, nameStart)?.let { it == Whose.OTHER }

/** Whose a call is: Streamlord's, the official SDK's judged as Streamlord's, or something else's. */
enum class Whose { STREAMLORD, OFFICIAL, OTHER }

/**
 * Whose the call in [file] whose name starts at [nameStart] is: Streamlord's where it or a function it overrides is, the official
 * SDK's where it is that and [judgedAsOfficial], something else's where every package it is declared in is known, and null where it
 * does not resolve.
 */
fun KaSession.whose(
    file: KtFile,
    nameStart: Int,
): Whose? {
    val name = PsiTreeUtil.getParentOfType(file.findElementAt(nameStart), KtNameReferenceExpression::class.java, false) ?: return null
    val call = name.parent as? KtCallExpression
    if (call?.calleeExpression != name || name.startOffset != nameStart) return null
    val called = call.resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>()?.symbol ?: return null
    val declared = original(called) as? KaCallableSymbol ?: return null
    val packages = (sequenceOf(declared) + declared.allOverriddenSymbols).map { packageOf(it)?.let { p -> "$p." } }.toList()
    return when {
        packages.any { it != null && it.startsWith(STREAMLORD) } -> Whose.STREAMLORD
        packages.any { it != null && it.startsWith(OFFICIAL_SDK) } && judgedAsOfficial(file, name.text) -> Whose.OFFICIAL
        packages.all { it != null } -> Whose.OTHER
        else -> null
    }
}

/** The package [symbol] is declared in: a class in a function has no name of its own to tell it by, but its file has. */
private fun KaSession.packageOf(symbol: KaCallableSymbol): String? {
    val id = if (symbol is KaConstructorSymbol) symbol.containingClassId?.packageFqName else symbol.callableId?.packageName
    return (id ?: (symbol.psi?.containingFile as? KtFile)?.packageFqName)?.asString()
}
