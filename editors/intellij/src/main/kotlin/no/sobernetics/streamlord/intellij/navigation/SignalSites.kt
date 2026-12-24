package no.sobernetics.streamlord.intellij.navigation

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.parentOfType
import com.intellij.psi.util.parentsOfType
import no.sobernetics.streamlord.analysis.Catalog
import no.sobernetics.streamlord.analysis.SignalDeclaration
import no.sobernetics.streamlord.analysis.signalSites
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import no.sobernetics.streamlord.intellij.analysis.StreamlordResolve
import no.sobernetics.streamlord.intellij.analysis.UiThreadWork
import no.sobernetics.streamlord.intellij.index.SignalIndex
import no.sobernetics.streamlord.intellij.settings.StreamlordSettings
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * A place in a file that names a signal: one part of a read's path, `name` in `$user.name` for
 * `user.name`, or the name a defining place writes, with [declaration] saying how a new one is
 * written there. [host] is where the innermost Kotlin string around it starts, which holds its
 * reference, or -1.
 */
class SignalSite(
    val start: Int,
    val end: Int,
    val signal: String,
    val declaration: SignalDeclaration?,
    val host: Int,
)

object SignalSites {
    /**
     * The sites of [file], worked out once for each change in the project, since which parts of a
     * read the project defines can change with any file. A read in a call that resolves to
     * something other than Streamlord is left out, and so is a definition in one.
     */
    fun of(file: PsiFile): List<SignalSite> =
        CachedValuesManager.getCachedValue(file) {
            CachedValueProvider.Result.create(
                compute(file),
                PsiModificationTracker.getInstance(file.project),
                StreamlordSettings.getInstance(file.project).tracker,
                // Which modules have the DSL decides which definitions count.
                ProjectRootManager.getInstance(file.project),
                DumbService.getInstance(file.project).modificationTracker,
            )
        }

    private fun compute(file: PsiFile): List<SignalSite> {
        val analysis = StreamlordAnalysis.getInstance(file.project)
        val reads =
            when {
                file is KtFile -> {
                    analysis.streamlordSignalReferences(file)
                }

                StreamlordAnalysis.isHtmlSide(file) && !InjectedLanguageManager.getInstance(file.project).isInjectedFragment(file) -> {
                    analysis.htmlSignalReferences(file)
                }

                // A template IntelliJ gives no HTML tree is read as text, as the inspections read it.
                StreamlordAnalysis.isTemplateText(file) -> {
                    analysis.htmlSignalReferences(file)
                }

                else -> {
                    return emptyList()
                }
            }
        val index = SignalIndex.getInstance(file.project)
        val declarations = index.declarationsIn(file).filter { file !is KtFile || byStreamlord(file, it.start) }
        val defined = index.definitionsSeenFrom(file)

        fun host(at: Int): Int =
            if (file is KtFile) {
                file
                    .findElementAt(at)
                    ?.parentOfType<KtStringTemplateExpression>()
                    ?.textRange
                    ?.startOffset ?: -1
            } else {
                -1
            }
        // A name the project defines only where go to declaration finds no place, in somebody else's `set` say, is no
        // link: a reference that resolves to nothing would say "Cannot find declaration".
        // The project's places are read once for every path, not once for each: a file may read thousands.
        val targeted = HashMap<String, Boolean>()
        val places by lazy(LazyThreadSafetyMode.NONE) { index.declarationsByName() }
        val manager = PsiManager.getInstance(file.project)

        fun linked(path: String) =
            targeted.getOrPut(path) {
                places[path].orEmpty().any { place ->
                    val target = psiOf(manager, place.file)
                    target != null && (target !is KtFile || byStreamlord(target, place.start))
                }
            }
        return signalSites(reads, declarations, defined)
            .filter { it.declaration != null || linked(it.signal) }
            .map { SignalSite(it.start, it.end, it.signal, it.declaration, host(it.start)) }
    }

    /**
     * The reference of a template read as text at [at]: starting there with [start], or else
     * holding it, as a caret does. Such a file holds no contributed references, so it is made from
     * the file's sites on the element that holds the site: the one PsiPlainText of plain text, or what holds it in a file a
     * bundled TextMate grammar colours (`.twig` or `.php` without the engine's plugin), which holds no plain text.
     */
    fun textReferenceAt(
        file: PsiFile,
        at: Int,
        start: Boolean,
    ): SignalPsiReference? {
        if (!StreamlordAnalysis.isTemplateText(file)) return null
        val site = of(file).firstOrNull { if (start) it.start == at else at in it.start..it.end } ?: return null
        // A caret just after a name that ends the file stands past the last element.
        val leaf = file.findElementAt(at) ?: file.findElementAt(at - 1) ?: return null
        val range = TextRange(site.start, site.end)
        val text = leaf.parentsOfType<PsiElement>(withSelf = true).firstOrNull { it.textRange.contains(range) } ?: return null
        return SignalPsiReference(text, site.start, site.end, site.signal, site.declaration)
    }

    /**
     * The tree of [vf] that holds its signal references: the HTML view of a template that has one,
     * which the base language's tree of the template does not hold, or else the file's own.
     */
    fun psiOf(
        manager: PsiManager,
        vf: VirtualFile,
    ): PsiFile? {
        val provider = manager.findViewProvider(vf) ?: return null
        val base = provider.getPsi(provider.baseLanguage)
        return provider.allFiles.firstOrNull { it !== base && StreamlordAnalysis.isHtmlSide(it) } ?: base
    }

    /** A `data*` helper names the attribute it writes, so it defines its signal whatever it resolves to, a helper of the project's own among them. */
    private val ATTRIBUTE_HELPERS: Set<String> by lazy { Catalog.default.attributes.flatMapTo(HashSet()) { it.kotlin } }

    /** The DSL's short helpers, whose names other APIs use too: Streamlord's only when they resolve there. */
    private val SHORT_HELPERS: Set<String> by lazy { Catalog.default.signalNameHelpers.keys }

    /** Core's calls, `patchSignals` and its kin: Streamlord's or the official SDK's, not those of a class of the project's own. */
    private val CORE_CALLS: Set<String> by lazy { Catalog.default.signalCalls.keys - ATTRIBUTE_HELPERS }

    /**
     * Is the definition at [at] in [file] Streamlord's? It is unless the nearest call around it that
     * defines signals resolves to something that does not, `headers { set("count", 1) }` say. A key
     * in markup written in a string or a property of a signals class has no such call, and a call that does not
     * resolve counts.
     */
    fun byStreamlord(
        file: KtFile,
        at: Int,
    ): Boolean {
        val leaf = file.findElementAt(at) ?: return true
        for (call in leaf.parentsOfType<KtCallExpression>()) {
            val callee = call.calleeExpression as? KtNameReferenceExpression ?: continue
            val name = callee.getReferencedName()
            if (name in ATTRIBUTE_HELPERS) return true
            if (name !in SHORT_HELPERS && name !in CORE_CALLS) continue
            UiThreadWork.note()
            val target = callee.mainReference.resolve() ?: return true
            return StreamlordResolve.isStreamlord(target) || (name in CORE_CALLS && StreamlordResolve.isOfficialSdk(target))
        }
        return true
    }
}
