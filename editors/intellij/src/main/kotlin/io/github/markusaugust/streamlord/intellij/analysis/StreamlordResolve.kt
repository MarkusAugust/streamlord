package io.github.markusaugust.streamlord.intellij.analysis

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.markusaugust.streamlord.semantics.judgedAsOfficial
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * Names first, resolve as confirmation. The scanner finds a call by its name, which works before
 * the indexes are ready and in a file that does not compile. When the Kotlin plugin can resolve
 * the call and it is not Streamlord's, the analysis is told so through
 * [Source.foreign][io.github.markusaugust.streamlord.analysis.Source.foreign]:
 * the strings of a `patchElements` of the user's own are then judged as any string handed to an
 * unknown function. The official SDK's is not one of those: the same client takes its markup.
 */
object StreamlordResolve {
    private const val PACKAGE = "io.github.markusaugust.streamlord"

    /**
     * Whose the call whose name starts at [nameStart] is: true where it resolves to something else than Streamlord's, false where
     * it is Streamlord's or the official SDK's judged as Streamlord's, and null where it does not resolve.
     */
    fun foreign(
        file: KtFile,
        nameStart: Int,
    ): Boolean? {
        val callee = calleeAt(file, nameStart) ?: return null
        val target = callee.mainReference.resolve() ?: return null
        // A declaration whose package cannot be told is nobody's this can name.
        val streamlord = inPackage(target, PACKAGE) ?: return null
        return !(streamlord || (isOfficialSdk(target) && judgedAsOfficial(file, callee.text)))
    }

    /** The reference expression of the call whose name starts at [nameStart], if the PSI agrees with the scanner. */
    private fun calleeAt(
        file: KtFile,
        nameStart: Int,
    ): KtNameReferenceExpression? {
        val leaf = file.findElementAt(nameStart) ?: return null
        val ref = PsiTreeUtil.getParentOfType(leaf, KtNameReferenceExpression::class.java, false) ?: return null
        if (ref.textRange.startOffset != nameStart) return null
        return ref.takeIf { (it.parent as? KtCallExpression)?.calleeExpression == it }
    }

    /**
     * Does the declaration live in a Streamlord package? Kotlin sources and decompiled Kotlin name their package; anything else is
     * judged by where its file sits, so the check needs no plugin beyond Kotlin's.
     */
    fun isStreamlord(target: PsiElement): Boolean = inPackage(target, PACKAGE) ?: true

    /** Does the declaration live in the official Datastar SDK, whose `patchSignals` defines signals as core's does? */
    fun isOfficialSdk(target: PsiElement): Boolean = inPackage(target, OFFICIAL_SDK) ?: false

    private const val OFFICIAL_SDK = "dev.datastar.kotlin"

    private fun inPackage(
        target: PsiElement,
        name: String,
    ): Boolean? {
        val file = target.containingFile ?: return null
        if (file is KtFile) return "${file.packageFqName.asString()}.".startsWith("$name.")
        val path = file.virtualFile?.path?.replace('\\', '/') ?: return null
        return "/${name.replace('.', '/')}/" in path
    }
}
