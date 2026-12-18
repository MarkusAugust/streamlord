package no.sobernetics.streamlord.intellij.analysis

import com.intellij.psi.PsiElement
import no.sobernetics.streamlord.semantics.Whose
import no.sobernetics.streamlord.semantics.whose
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.psi.KtFile

/**
 * Names first, resolve as confirmation. The scanner finds a call by its name, which works before
 * the indexes are ready and in a file that does not compile. When the Kotlin plugin can resolve
 * the call and it is not Streamlord's, the analysis is told so through
 * [Source.foreign][no.sobernetics.streamlord.analysis.Source.foreign]:
 * the strings of a `patchElements` of the user's own are then judged as any string handed to an
 * unknown function. The official SDK's is not one of those: the same client takes its markup.
 */
object StreamlordResolve {
    private const val PACKAGE = "no.sobernetics.streamlord"

    /**
     * Whose the call whose name starts at [nameStart] is, by streamlord-semantics' reading, which the check in a build shares: a call
     * of a function that overrides one of Streamlord's is Streamlord's. Null where it does not resolve.
     */
    fun whose(
        file: KtFile,
        nameStart: Int,
    ): Whose? = resolved(file) { this.whose(file, nameStart) }

    /**
     * What [read] finds in [file] with Kotlin's analysis. The platform asks for references on the UI thread too, where the Kotlin
     * plugin's own references allow the analysis as this does.
     */
    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun <T> resolved(
        file: KtFile,
        read: KaSession.() -> T,
    ): T = allowAnalysisOnEdt { analyze(file) { read() } }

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
