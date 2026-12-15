package io.github.markusaugust.streamlord.intellij.completion

import com.intellij.lang.html.HTMLLanguage
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.psi.PsiFile
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import io.github.markusaugust.streamlord.intellij.analysis.StreamlordAnalysis
import io.github.markusaugust.streamlord.intellij.analysis.templateEngine
import org.jetbrains.kotlin.psi.KtFile

/** What completion, hover and parameter info hand the analysis: the [file] whose text [source] is, and the caret in it. */
class Asked(
    val file: PsiFile,
    val source: Source,
    val offset: Int,
)

/**
 * The question a caret in any file the plugin reads puts to the analysis: the file's own text, for
 * markup and Kotlin, with what the project's libraries and the Kotlin plugin know of the file; the
 * host's for another language injected into a Kotlin string. HTML injected there puts none.
 */
object DatastarCaret {
    fun at(
        file: PsiFile,
        offset: Int,
    ): Asked? {
        val analysis = StreamlordAnalysis.getInstance(file.project)
        if (file is KtFile) return inKotlin(analysis, file, offset)
        // Another language injected into a Kotlin string is read on the Kotlin side, where the string is decoded. HTML
        // injected there is no DSL's: Streamlord reads the DSL and HTML files, and stays quiet in it.
        val manager = InjectedLanguageManager.getInstance(file.project)
        val host = if (manager.isInjectedFragment(file)) manager.getInjectionHost(file)?.containingFile else null
        if (host is KtFile) {
            if (file.language.isKindOf(HTMLLanguage.INSTANCE)) return null
            return inKotlin(analysis, host, manager.injectedToHost(file, offset))
        }
        // Markup: an HTML file, a template read as text, or a template whose plugin gives it an HTML view beside its own
        // language (FreeMarker, Thymeleaf), where parameter info and hover are handed the template's file and not the view.
        val markup =
            file.language.isKindOf(HTMLLanguage.INSTANCE) ||
                StreamlordAnalysis.isTemplateText(file) ||
                file.viewProvider.allFiles.any { it.language.isKindOf(HTMLLanguage.INSTANCE) }
        if (!markup) return null
        // The engine that writes into the file, whose comments hold nothing to help with, as the checks read it (#517).
        return Asked(file, analysis.source(file.text, SourceLanguage.HTML, file).copy(engine = templateEngine(file)), offset)
    }

    private fun inKotlin(
        analysis: StreamlordAnalysis,
        file: KtFile,
        offset: Int,
    ): Asked = Asked(file, analysis.sourceIn(file), offset)
}
