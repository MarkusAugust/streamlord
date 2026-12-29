package no.sobernetics.streamlord.intellij.documentation

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.icons.AllIcons
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.lang.html.HTMLLanguage
import com.intellij.model.Pointer
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.documentation.LookupElementDocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile
import no.sobernetics.streamlord.analysis.markdownToHtml
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import no.sobernetics.streamlord.intellij.completion.LookupDoc
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/** The documentation of one word, as the catalog has it. It holds text alone, so it stays good for as long as it is shown. */
class StreamlordDocumentationTarget(
    private val word: String,
    val html: String,
) : DocumentationTarget {
    override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)

    override fun computePresentation(): TargetPresentation =
        TargetPresentation.builder(word).icon(AllIcons.Actions.Lightning).presentation()

    // In the platform's content section, so it is set as the documentation of every other language is.
    override fun computeDocumentation(): DocumentationResult =
        DocumentationResult.documentation(DocumentationMarkup.CONTENT_START + html + DocumentationMarkup.CONTENT_END)
}

/**
 * Quick documentation at a place in a Kotlin file, an HTML file or a template read as text. On a call of
 * Streamlord's DSL it explains the attribute the call writes, beside the call's KDoc, as VS Code's hover does;
 * a call the Kotlin plugin resolves to somebody else's function is left to its KDoc.
 */
class StreamlordDocumentationTargetProvider : DocumentationTargetProvider {
    override fun documentationTargets(
        file: PsiFile,
        offset: Int,
    ): List<DocumentationTarget> {
        // A template read as text is plain text, or a file a bundled TextMate grammar colours (`.twig` or `.php` where no plugin of
        // the engine's is installed), which is no plain text.
        if (file !is KtFile && !file.language.isKindOf(HTMLLanguage.INSTANCE) &&
            file.language != PlainTextLanguage.INSTANCE && !StreamlordAnalysis.isTemplateText(file)
        ) {
            return emptyList()
        }
        // A call of somebody else's that the Kotlin plugin resolves is that function's, with KDoc of its own.
        if (file is KtFile && resolvesElsewhere(file, offset)) return emptyList()
        val (html, word) = StreamlordDocumentation.at(file, offset) ?: return emptyList()
        // The platform shows one provider's targets, so the call's own KDoc, where its source has one, follows the attribute's.
        val kdoc = if (file is KtFile) kdocAt(file, offset) else null
        return listOf(
            StreamlordDocumentationTarget(
                word,
                if (kdoc ==
                    null
                ) {
                    html
                } else {
                    "$html<hr/><p>${StringUtil.escapeXmlEntities(kdoc)}</p>"
                },
            ),
        )
    }

    /** The text of the KDoc of the DSL function the name at [offset] calls, where its source has one. */
    private fun kdocAt(
        file: KtFile,
        offset: Int,
    ): String? {
        val ref = file.findElementAt(offset)?.parent as? KtNameReferenceExpression ?: return null
        val target =
            try {
                ref.mainReference.resolve()
            } catch (_: IndexNotReadyException) {
                null
            }
        return (target as? KtDeclaration)
            ?.docComment
            ?.getDefaultSection()
            ?.getContent()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    /** Whether the name at [offset] is a call the Kotlin plugin resolves to a function outside Streamlord's DSL. */
    private fun resolvesElsewhere(
        file: KtFile,
        offset: Int,
    ): Boolean {
        val ref = file.findElementAt(offset)?.parent as? KtNameReferenceExpression ?: return false
        val target =
            try {
                ref.mainReference.resolve()
            } catch (_: IndexNotReadyException) {
                null
            } ?: return false
        return (target.containingFile as? KtFile)?.packageFqName?.asString() != DSL_PACKAGE
    }
}

/** An item of the completion list that has documentation, shown with F1 or Ctrl+Q while the list is open. */
class StreamlordLookupDocumentationTargetProvider : LookupElementDocumentationTargetProvider {
    override fun documentationTarget(
        psiFile: PsiFile,
        element: LookupElement,
        offset: Int,
    ): DocumentationTarget? {
        val item = element.`object` as? LookupDoc ?: return null
        return item.markdown?.let { StreamlordDocumentationTarget(item.name, markdownToHtml(it)) }
    }
}

/** The package of Streamlord's kotlinx.html DSL, whose calls write the attributes this explains. */
private const val DSL_PACKAGE = "no.sobernetics.streamlord.html"
