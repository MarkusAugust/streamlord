package no.sobernetics.streamlord.intellij.inspections

import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInsight.intention.HighPriorityAction
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandQuickFix
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import no.sobernetics.streamlord.analysis.Fix
import no.sobernetics.streamlord.analysis.Issue
import no.sobernetics.streamlord.analysis.IssueCode
import no.sobernetics.streamlord.analysis.Severity
import no.sobernetics.streamlord.analysis.Source
import no.sobernetics.streamlord.analysis.SourceLanguage
import no.sobernetics.streamlord.analysis.Topic
import no.sobernetics.streamlord.analysis.projectSignalIssues
import no.sobernetics.streamlord.analysis.topicOf
import no.sobernetics.streamlord.analysis.withoutSuppressedInMarkup
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import no.sobernetics.streamlord.intellij.analysis.templateEngine
import no.sobernetics.streamlord.intellij.index.SignalIndex
import org.jetbrains.kotlin.psi.KtFile

/**
 * One inspection per topic of checks, all reading the same cached analysis of the file. The
 * Kotlin side judges Kotlin files, whether the string is handed to a Streamlord call or free-
 * standing; the HTML side judges HTML and template files.
 */
abstract class StreamlordInspection internal constructor(
    private val topic: Topic,
) : LocalInspectionTool() {
    /** The issues of the file, or null when the file is neither Kotlin nor markup. */
    protected open fun issues(file: PsiFile): List<Issue>? {
        val analysis = StreamlordAnalysis.getInstance(file.project)
        return when {
            file is KtFile -> analysis.kotlinIssues(file).flatMap { it.issues }
            StreamlordAnalysis.isMarkupSide(file) -> analysis.htmlIssues(file)
            else -> null
        }
    }

    /**
     * The issues of the file the editor shows: in a template IntelliJ reads as text, those no `<!--suppress ... -->` silences, read
     * as the platform reads one in an HTML tree, where it does so itself. In an HTML tree the platform reads a comment for the
     * tag around an end tag that matches nothing, and none before the end tag itself, so a `</template>` that ends Datastar's is
     * read by the analysis there too, as VS Code and the check read it.
     */
    private fun shownIssues(file: PsiFile): List<Issue>? {
        val issues = issues(file) ?: return null
        val source by lazy(LazyThreadSafetyMode.NONE) { Source(file.text, SourceLanguage.HTML, engine = templateEngine(file)) }
        if (StreamlordAnalysis.isTemplateText(file)) return withoutSuppressedInMarkup(source, issues)
        val ends = issues.filter { it.code == IssueCode.STRAY_TEMPLATE_END }
        if (ends.isEmpty()) return issues
        val kept = withoutSuppressedInMarkup(source, ends)
        return issues.filter { it.code != IssueCode.STRAY_TEMPLATE_END || it in kept }
    }

    override fun checkFile(
        file: PsiFile,
        manager: InspectionManager,
        isOnTheFly: Boolean,
    ): Array<ProblemDescriptor> {
        val issues = shownIssues(file) ?: return ProblemDescriptor.EMPTY_ARRAY
        val length = file.textLength
        val profiled = profileLevel(file)

        fun range(issue: Issue) = TextRange(issue.start, minOf(maxOf(issue.end, issue.start + 1), length))
        return issues
            .filter { topicOf(it.code) == topic && it.start < length }
            .map { issue ->
                val range = range(issue)
                val chosen = profiled?.takes(issue.severity) == true
                val type = if (chosen) ProblemHighlightType.GENERIC_ERROR_OR_WARNING else highlightType(issue.severity)
                // IntelliJ draws no weaker problem whose range an error's holds, so the error says it too and offers its fixes.
                val covered =
                    if (type != ProblemHighlightType.GENERIC_ERROR) {
                        emptyList()
                    } else {
                        issues.filter { it !== issue && it.severity != Severity.ERROR && it.start < length && range.contains(range(it)) }
                    }
                val on = elementOf(file, range)
                manager.createProblemDescriptor(
                    on,
                    range.shiftLeft(on.textRange.startOffset),
                    described(issue) + covered.joinToString("") { " Also: ${described(it)}" },
                    type,
                    isOnTheFly,
                    *quickFixes(issue.fixes + covered.flatMap { it.fixes }, range.startOffset, ::shownIssues),
                )
            }.toTypedArray()
    }

    /**
     * The smallest element that holds [range]: the platform looks for a `@Suppress` or a comment outwards from it. Of [file]'s
     * own tree, since a template has one of its engine's beside its HTML.
     */
    private fun elementOf(
        file: PsiFile,
        range: TextRange,
    ): PsiElement =
        generateSequence(file.viewProvider.findElementAt(range.startOffset, file.language)) { it.parent.takeIf { _ -> it !is PsiFile } }
            .firstOrNull { it.textRange.contains(range) } ?: file

    /**
     * The level the user has given this inspection in the profile, beside the one plugin.xml declares, or null when it is
     * the declared one. One topic mixes severities (a syntax error beside a Pro hint), so by default each issue keeps the one
     * the analysis gave it.
     */
    private fun profileLevel(file: PsiFile): ProfileLevel? {
        val key = HighlightDisplayKey.find(shortName) ?: return null
        val profile = InspectionProjectProfileManager.getInstance(file.project).currentProfile
        // The wrapper knows the level plugin.xml declares; the tool itself only knows the platform's default.
        val declared = profile.getInspectionTool(shortName, file)?.defaultLevel ?: return null
        val level = profile.getErrorLevel(key, file)
        return if (level == declared) null else ProfileLevel(declared.severity, level.severity)
    }

    /**
     * A level set in the profile applies to the issues at the declared level or above, as the profile promises, and lowers
     * any issue it is below: an inspection declared an error and set to a warning makes its errors warnings, but never its
     * hints warnings too.
     */
    private class ProfileLevel(
        val declared: HighlightSeverity,
        val chosen: HighlightSeverity,
    ) {
        fun takes(severity: Severity): Boolean {
            val own = highlightSeverity(severity)
            return own >= declared || chosen < own
        }
    }

    /**
     * The message and the page it links to, as a description template that says them as written. The platform reads a
     * template for XML entities, `<code>` and its marks `#ref`, `#loc`, `#end` and `#treeend`, and a message quotes the
     * project's text: the entities are escaped, and a mark has no escape, so a zero-width character sets it apart.
     */
    private fun described(issue: Issue): String =
        StringUtil.escapeXmlEntities(issue.message.replace(TEMPLATE_MARK, "#\u200C") + " See ${issue.link}")

    private fun highlightType(severity: Severity): ProblemHighlightType =
        when (severity) {
            Severity.ERROR -> ProblemHighlightType.GENERIC_ERROR

            Severity.WARNING -> ProblemHighlightType.WARNING

            // Hints are handled for you but never hidden: a weak warning shows the message on hover.
            Severity.INFO, Severity.HINT -> ProblemHighlightType.WEAK_WARNING
        }
}

private val TEMPLATE_MARK = Regex("#(?=ref|loc|end|treeend)")

private fun highlightSeverity(severity: Severity): HighlightSeverity =
    when (severity) {
        Severity.ERROR -> HighlightSeverity.ERROR
        Severity.WARNING -> HighlightSeverity.WARNING
        Severity.INFO, Severity.HINT -> HighlightSeverity.WEAK_WARNING
    }

/**
 * The analysis's fixes, the first at the top of the Alt+Enter list where it is preferred or leads: the IDE
 * sorts one problem's other fixes by their titles, and would put "Mark … as markup" above the fix that marks the
 * values with `+`. Where the choice between other fixes is the author's, no fix goes above the others.
 */
private fun quickFixes(
    fixes: List<Fix>,
    from: Int,
    issues: (PsiFile) -> List<Issue>?,
): Array<LocalQuickFix> =
    fixes
        .mapIndexed { i, fix ->
            val after = fix.start - from
            when {
                i > 0 -> ReplaceTextFix(fix.title, after, issues)
                fix.preferred -> PreferredReplaceTextFix(fix.title, after, issues)
                fix.leads -> FirstReplaceTextFix(fix.title, after, issues)
                else -> ReplaceTextFix(fix.title, after, issues)
            }
        }.toTypedArray()

/**
 * The fix and its further edits (an import) made in [document], from the end backwards so no offset
 * moves; nothing is changed, and false is returned, where the text is no longer the one the fix was made for.
 */
internal fun Fix.applyTo(document: Document): Boolean {
    val all = replacements
    if (all.any { it.end > document.textLength }) return false
    for (e in all) document.replaceString(e.start, e.end, e.text)
    return true
}

/**
 * A quick fix that replaces ranges of the file with text, as the analysis spells it out: the fix called [title] that [issues]
 * finds [after] the start of the descriptor's place, which tells two of one title apart. The analysis gives offsets of one text, and the file may have been edited since
 * the problem was found, so the fix is asked for again when it is applied, which the platform does in the background.
 */
open class ReplaceTextFix(
    private val title: String,
    private val after: Int,
    private val issues: (PsiFile) -> List<Issue>?,
) : ModCommandQuickFix() {
    override fun getFamilyName(): String = title

    // "Fix all" takes the fixes of one class for one kind of fix, and this class writes every fix of the analysis.
    override fun availableInBatchMode(): Boolean = false

    override fun perform(
        project: Project,
        descriptor: ProblemDescriptor,
    ): ModCommand {
        val element = descriptor.psiElement ?: return ModCommand.nop()
        val file = element.containingFile ?: return ModCommand.nop()
        val at = (descriptor.textRangeInElement ?: TextRange(0, element.textLength)).shiftRight(element.textRange.startOffset)
        val fix =
            issues(file)
                .orEmpty()
                .firstNotNullOfOrNull { issue -> issue.fixes.firstOrNull { it.title == title && it.start == at.startOffset + after } }
                ?: return ModCommand.error("The problem is no longer there.")
        return ModCommand.psiUpdate(file) { copy -> fix.applyTo(copy.fileDocument) }
    }
}

/** The fix the analysis lists first and prefers is the one it means: it goes to the top of the Alt+Enter list, above the IDE's own. */
class PreferredReplaceTextFix(
    title: String,
    after: Int,
    issues: (PsiFile) -> List<Issue>?,
) : ReplaceTextFix(title, after, issues),
    HighPriorityAction

/** A fix the analysis lists first without preferring it: at the top of the list all the same. */
class FirstReplaceTextFix(
    title: String,
    after: Int,
    issues: (PsiFile) -> List<Issue>?,
) : ReplaceTextFix(title, after, issues),
    HighPriorityAction

/**
 * `$count` in a Kotlin string is a Kotlin template, not a signal: the interpolation trap. And a
 * Kotlin value written into a Datastar expression, judged by its type.
 */
class KotlinInterpolationInspection : StreamlordInspection(Topic.INTERPOLATION)

/**
 * Datastar expression syntax, unknown actions, Pro actions, the arguments and options an action is
 * given, the types a datastar-fetch handler compares, kebab-case signals, what the client's own
 * rewrite of an expression does that JavaScript would not, `patch` where the attribute does not
 * hand it over, and a comma that a helper writing one value turns into the comma operator.
 */
class DatastarExpressionInspection : StreamlordInspection(Topic.EXPRESSION)

/**
 * `data-*` attribute names, keys, modifiers and their arguments, values, an indicator with nothing
 * to show or set up too late, signal names the client cannot hold, and the values it evaluates as filters or computeds.
 */
class DatastarAttributeInspection : StreamlordInspection(Topic.ATTRIBUTE)

/**
 * A `$name` no file in the project defines: a misspelt signal, or one renamed on one side only.
 * The analysis finds what each expression reads; the project index says what is defined, from
 * every Kotlin and markup file. Not run while the IDE indexes, when the index is not complete. An
 * expression handed to a call that resolves to something other than Streamlord is not read.
 *
 * The other direction goes with it, as VS Code's `diagnostics.unknownSignals` turns both on: a
 * signal a Kotlin file reads through a `@Serializable` class or a `Signals` lookup that no page
 * declares, `signal-never-declared`. A local inspection, though it reads the other files, since
 * it reports in this one only ("operate on one file at a time",
 * https://plugins.jetbrains.com/docs/intellij/code-inspections.html); the index holds the rest.
 */
class UnknownSignalInspection : StreamlordInspection(Topic.UNKNOWN_SIGNAL) {
    override fun issues(file: PsiFile): List<Issue>? {
        val analysis = StreamlordAnalysis.getInstance(file.project)
        val index = SignalIndex.getInstance(file.project)
        val refs =
            when {
                file is KtFile -> analysis.streamlordSignalReferences(file)
                StreamlordAnalysis.isMarkupSide(file) -> analysis.htmlSignalReferences(file)
                else -> return null
            }
        val language = if (file is KtFile) SourceLanguage.KOTLIN else SourceLanguage.HTML
        return projectSignalIssues(language, refs, index.projectSignals(file))
    }
}

/**
 * Capitals in keys, which the browser lowercases, what the DSL writes on the wire, a key the DSL
 * refuses, a hyphen in a signal name, and a capital in the name of an attribute.
 */
class DatastarKeyCaseInspection : StreamlordInspection(Topic.KEY_CASE)

/** The markup of a patch: complete elements, ids, selectors and modes, scripts, and the arguments core refuses as it runs. */
class StreamlordMarkupInspection : StreamlordInspection(Topic.MARKUP)
