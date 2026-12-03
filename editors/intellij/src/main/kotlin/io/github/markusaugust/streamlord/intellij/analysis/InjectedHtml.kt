package io.github.markusaugust.streamlord.intellij.analysis

import com.intellij.lang.injection.general.LanguageInjectionContributor
import com.intellij.psi.PsiElement
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether HTML is injected into the literal of [file] that starts at an offset, its dollars counted into it, as the analysis
 * does: false for another language, and null for none.
 */
internal class InjectedHtml(
    private val file: KtFile,
) : (Int) -> Boolean? {
    /** The language of each literal asked of, empty for none. */
    private val answers = ConcurrentHashMap<Int, String>()

    override fun invoke(literalStart: Int): Boolean? {
        val language = answers[literalStart] ?: ask(literalStart).also { answers[literalStart] = it }
        return if (language.isEmpty()) null else isHtml(language)
    }

    /** Whether each answer given is still the answer. */
    fun holds(): Boolean = answers.all { (at, language) -> ask(at) == language }

    private fun ask(at: Int): String {
        val text = file.viewProvider.contents
        val quote = (at until text.length).firstOrNull { text[it] != '$' } ?: return ""
        val literal = file.findElementAt(quote)?.parentOfType<KtStringTemplateExpression>() ?: return ""
        val languages = injectedLanguages(literal).toList()
        return languages.firstOrNull(::isHtml) ?: languages.firstOrNull().orEmpty()
    }

    private fun isHtml(language: String) = language.equals("HTML", ignoreCase = true)
}

/**
 * The languages the IDE injects into [literal] for a mark on what it is or is given to, or for a setting of the user's, by their
 * ids. A sum is injected whole, and asked of as one; a literal in parentheses is no literal of it.
 */
internal fun injectedLanguages(literal: KtStringTemplateExpression): Sequence<String> {
    var whole: PsiElement = literal
    while (whole.parent.let { it is KtBinaryExpression && it.operationToken == KtTokens.PLUS }) whole = whole.parent
    return LanguageInjectionContributor.INJECTOR_EXTENSION
        .allForLanguageOrAny(KotlinLanguage.INSTANCE)
        .asSequence()
        .flatMap { c -> sequenceOf(literal, whole).distinct().mapNotNull { c.getInjection(it)?.injectedLanguageId } }
}
