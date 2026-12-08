package io.github.markusaugust.streamlord.intellij.analysis

import com.intellij.lang.html.HTMLLanguage
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.Catalog
import io.github.markusaugust.streamlord.analysis.DatastarString
import io.github.markusaugust.streamlord.analysis.Issue
import io.github.markusaugust.streamlord.analysis.Modules
import io.github.markusaugust.streamlord.analysis.ProjectFiles
import io.github.markusaugust.streamlord.analysis.SignalReference
import io.github.markusaugust.streamlord.analysis.SiteIssues
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import io.github.markusaugust.streamlord.analysis.TemplateEngine
import io.github.markusaugust.streamlord.analysis.ValueAnswer
import io.github.markusaugust.streamlord.analysis.ValueQuestion
import io.github.markusaugust.streamlord.analysis.datastarStrings
import io.github.markusaugust.streamlord.intellij.settings.StreamlordSettings
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** What was last read in a file, by the source it was read in. */
private typealias LastRead<T> = CachedValue<AtomicReference<Pair<Source, T>>>

private typealias StringsByStartAndEnd = Pair<Map<Int, DatastarString>, Map<Int, DatastarString>>

private val NOTHING_INJECTED: (Int) -> Boolean? = { null }

/**
 * The analysis, bound to the project's settings and cached per file: every inspection, the
 * annotator and the quick fixes read the same result for the same text.
 */
@Service(Service.Level.PROJECT)
class StreamlordAnalysis(
    private val project: Project,
) {
    val analyzer: Analyzer = Analyzer(Catalog.default)
    val catalog: Catalog get() = analyzer.catalog

    private val settings: StreamlordSettings get() = StreamlordSettings.getInstance(project)

    val prefix: String get() = settings.attributePrefix

    /** [text] as the analysis reads it, with the prefix and which of Streamlord's modules the module of [file] has. */
    fun source(
        text: String,
        language: SourceLanguage,
        file: PsiFile? = null,
    ): Source = Source(text, language, prefix, modules(file))

    /** Which of Streamlord's modules the module of [file] has: unknown while the IDE indexes, and with no file. */
    fun modules(file: PsiFile?): Modules {
        if (file == null) return Modules.UNKNOWN
        val core = ProjectLibraries.known(file, StreamlordLibrary.CORE) ?: return Modules.UNKNOWN
        val html = ProjectLibraries.known(file, StreamlordLibrary.HTML) ?: return Modules.UNKNOWN
        return Modules.known(core, html, ProjectLibraries.coreHtml(file) != false)
    }

    /** A Kotlin file as the analysis reads it, with each call and each literal it asks about resolved by the Kotlin plugin. */
    private fun source(file: KtFile): Source =
        source(file.text, SourceLanguage.KOTLIN, file).copy(foreign = resolving(file), markedHtml = injected(file))

    /**
     * [file] as the analysis reads it for colouring, spelling, completion and hover, by the verdicts the issues are found by.
     * Nothing is resolved on the UI thread, should something ask from it: there the names and the text decide.
     */
    fun sourceIn(file: KtFile): Source =
        if (ApplicationManager.getApplication().isDispatchThread) source(file.text, SourceLanguage.KOTLIN, file) else source(file)

    /**
     * What the Kotlin plugin injects into the literals of [file], each asked of once. A mark may be written in another file, so an
     * edit anywhere asks of those again, and the same function is kept while the answers are the same: the file is then not
     * judged again. Nothing is told while the IDE indexes. On the UI thread the Kotlin plugin answers what it last knew, so what
     * is told there is kept apart: it must not answer for a highlighting pass.
     */
    private fun injected(file: KtFile): (literalStart: Int) -> Boolean? =
        if (ApplicationManager.getApplication().isDispatchThread) {
            CachedValuesManager.getCachedValue(file) {
                askInjected(file, CachedValuesManager.getCachedValue(file) { CachedValueProvider.Result.create(AtomicReference(), file) })
            }
        } else {
            CachedValuesManager.getCachedValue(file) {
                askInjected(file, CachedValuesManager.getCachedValue(file) { CachedValueProvider.Result.create(AtomicReference(), file) })
            }
        }

    private fun askInjected(
        file: KtFile,
        kept: AtomicReference<InjectedHtml>,
    ): CachedValueProvider.Result<(Int) -> Boolean?> {
        val dumb = DumbService.getInstance(project)
        return CachedValueProvider.Result.create(
            if (dumb.isDumb) NOTHING_INJECTED else kept.get()?.takeIf { it.holds() } ?: InjectedHtml(file).also(kept::set),
            PsiModificationTracker.getInstance(project),
            ProjectRootManager.getInstance(project),
            dumb.modificationTracker,
        )
    }

    /** What [find] reads in [file], read again only when [source] comes out different: an edit elsewhere may change an answer in it. */
    private fun <T> bySource(
        file: KtFile,
        key: Key<LastRead<T>>,
        source: Source,
        find: (Source) -> T,
    ): T {
        val memo =
            CachedValuesManager.getManager(project).getCachedValue(
                file,
                key,
                { CachedValueProvider.Result.create(AtomicReference<Pair<Source, T>>(), file, settings.tracker) },
                false,
            )
        memo.get()?.takeIf { it.first == source }?.let { return it.second }
        return find(source).also { memo.set(source to it) }
    }

    /**
     * The issues of a Kotlin file, by call site or HTML string, each value joined into an HTML string judged by what the Kotlin
     * plugin knows of its type. A call that resolves to something other than Streamlord is read as any call is, its HTML string
     * a free one. The text is judged again when the file, the settings or the project's modules change, after one reading
     * more of it for the values the analysis asks about; an edit elsewhere types those again, and judges them again only when an
     * answer comes out different.
     */
    fun kotlinIssues(file: KtFile): List<SiteIssues> {
        val answers = valueAnswers(file)
        val source = source(file)
        val memo =
            CachedValuesManager.getCachedValue(
                file,
            ) { CachedValueProvider.Result.create(AtomicReference<Judged>(), file, settings.tracker) }
        memo.get()?.takeIf { it.answers == answers && it.source == source }?.let { return it.issues }
        val issues = analyzer.analyzeKotlinSites(source.copy(valueAnswer = { start, end -> answers[start to end] }))
        memo.set(Judged(answers, source, issues))
        return issues
    }

    /**
     * Whether the call whose name starts at an offset of [file] resolves to something other than Streamlord, each call resolved
     * once. A call comes to resolve elsewhere through this file's own text, its imports among it, or through a change of the
     * project's libraries, so the verdicts, and this function with them, are kept until one of those changes; a declaration
     * moved in another file is seen at this file's next edit. While the IDE indexes, every call is taken by its name.
     */
    private fun resolving(file: KtFile): (name: String, nameStart: Int) -> Boolean? =
        CachedValuesManager.getCachedValue(file) {
            val verdicts = ConcurrentHashMap<Int, Optional<Boolean>>()
            val dumb = DumbService.getInstance(project)
            val foreign = { _: String, at: Int ->
                // Two highlighting passes may resolve the same call at once; the first verdict kept is the one that counts.
                if (dumb.isDumb) {
                    null
                } else {
                    (
                        verdicts[at] ?: Optional.ofNullable(StreamlordResolve.foreign(file, at)).let {
                            UiThreadWork.note()
                            verdicts.putIfAbsent(at, it) ?: it.also { resolves.incrementAndGet() }
                        }
                    ).orElse(null)
                }
            }
            CachedValueProvider.Result.create(foreign, file, ProjectRootManager.getInstance(project), dumb.modificationTracker)
        }

    /**
     * The strings of [file] that are Datastar's, by where each starts and where each ends: what colouring and spelling ask of a
     * string. Found once for each reading of the file, which is made again after an edit anywhere.
     * What the UI thread finds is kept apart: nothing is resolved there, so it must not answer for a highlighting pass.
     */
    private fun datastarStrings(file: KtFile): StringsByStartAndEnd =
        if (ApplicationManager.getApplication().isDispatchThread) {
            CachedValuesManager.getCachedValue(file) { findDatastarStrings(file) }
        } else {
            CachedValuesManager.getCachedValue(file) { findDatastarStrings(file) }
        }

    private fun findDatastarStrings(file: KtFile): CachedValueProvider.Result<StringsByStartAndEnd> {
        val found =
            bySource(file, STRINGS, sourceIn(file)) { source ->
                val strings = analyzer.datastarStrings(source)
                strings.associateBy { it.string.start } to strings.associateBy { it.string.end }
            }
        return CachedValueProvider.Result.create(
            found,
            PsiModificationTracker.getInstance(project),
            settings.tracker,
            ProjectRootManager.getInstance(project),
            DumbService.getInstance(project).modificationTracker,
        )
    }

    /** What [string] is to Datastar, or null when it is nothing to it. */
    fun datastarString(string: KtStringTemplateExpression): DatastarString? {
        val file = string.containingFile as? KtFile ?: return null
        val (byStart, byEnd) = datastarStrings(file)
        val range = string.textRange
        // The analysis counts the dollars before a multi-dollar literal's quote into it.
        return byStart[range.startOffset] ?: byEnd[range.endOffset]?.takeIf { it.string.start < range.startOffset }
    }

    /**
     * How many verdicts have been kept, one for each call each time the verdicts are found anew, for a test to see that an
     * edit elsewhere resolves none again; a call two passes resolve at once counts once.
     */
    internal val resolves = AtomicInteger()

    /** What is answered of the values the analysis asks about in a file; a value's type can change with any file in the project. Nothing while the IDE indexes. */
    internal fun valueAnswers(file: KtFile): Map<Pair<Int, Int>, ValueAnswer> =
        CachedValuesManager.getCachedValue(file) {
            val dumb = DumbService.getInstance(project)
            val read = source(file)
            val answers =
                if (dumb.isDumb) emptyMap() else analyzer.answered(read, asked = valueQuestions(file)) { ValueAnswers.of(file, it) }
            CachedValueProvider.Result.create(answers, PsiModificationTracker.getInstance(project), dumb.modificationTracker)
        }

    /** The values of [file] the analysis asks about, found once for each reading of its text: an edit elsewhere asks nothing new. */
    private fun valueQuestions(file: KtFile): List<ValueQuestion> = bySource(file, QUESTIONS, source(file), analyzer::valueQuestions)

    /** The answers and the file as it was read, and the issues they gave. */
    private class Judged(
        val answers: Map<Pair<Int, Int>, ValueAnswer>,
        val source: Source,
        val issues: List<SiteIssues>,
    )

    /** The issues of an HTML document or template. */
    fun htmlIssues(file: PsiFile): List<Issue> =
        CachedValuesManager.getCachedValue(file) {
            CachedValueProvider.Result.create(
                analyzer.analyzeHtml(source(file.text, SourceLanguage.HTML).copy(engine = templateEngine(file))),
                file,
                settings.tracker,
            )
        }

    /**
     * The signals the expressions of a Kotlin file read, with the calls the Kotlin plugin resolves elsewhere named: an
     * expression handed to one is no Datastar, and its HTML string is a free one.
     */
    fun streamlordSignalReferences(file: KtFile): List<SignalReference> =
        bySource(file, REFERENCES, source(file), analyzer::signalReferences)

    /**
     * The same with every literal read for markup, as the project's index reads a file: what it finds beyond
     * [streamlordSignalReferences] stands in a literal this file's own reading takes for no markup.
     */
    fun signalReferencesInEveryLiteral(file: KtFile): List<SignalReference> =
        analyzer.signalReferences(source(file).copy(markedHtml = { true }))

    /** The signals the expressions of an HTML document or template read. */
    fun htmlSignalReferences(file: PsiFile): List<SignalReference> =
        CachedValuesManager.getCachedValue(file) {
            CachedValueProvider.Result.create(
                analyzer.signalReferences(source(file.text, SourceLanguage.HTML).copy(engine = templateEngine(file))),
                file,
                settings.tracker,
            )
        }

    companion object {
        private val STRINGS = Key.create<LastRead<StringsByStartAndEnd>>("streamlord.datastarStrings")
        private val QUESTIONS = Key.create<LastRead<List<ValueQuestion>>>("streamlord.valueQuestions")
        private val REFERENCES = Key.create<LastRead<List<SignalReference>>>("streamlord.signalReferences")

        fun getInstance(project: Project): StreamlordAnalysis = project.service()

        /** The HTML side applies to HTML and XHTML files, and to the HTML view of a template file, but not to HTML injected into Kotlin. */
        fun isHtmlSide(file: PsiFile): Boolean {
            if (!file.language.isKindOf(HTMLLanguage.INSTANCE)) return false
            val manager = InjectedLanguageManager.getInstance(file.project)
            if (!manager.isInjectedFragment(file)) return true
            // Inside a Kotlin string the Kotlin side judges the text, with the exact offsets; the injected copy stays quiet.
            return manager.getInjectionHost(file)?.containingFile !is KtFile
        }

        /**
         * A template file no plugin has given an HTML tree (a `.jte` or `.ftl` in Community, say) is judged as text: the
         * analysis reads the markup itself and knows the engines' syntax. Only the base file of the document, and only when
         * no HTML view exists, so a plugin that does provide one is never doubled.
         */
        fun isTemplateText(file: PsiFile): Boolean {
            val vf = file.viewProvider.virtualFile
            val extension = vf.extension?.lowercase() ?: return false
            if (extension !in StreamlordSettings.getInstance(file.project).templateExtensions) return false
            val provider = file.viewProvider
            if (provider.getPsi(provider.baseLanguage) !== file) return false
            return provider.allFiles.none { it.language.isKindOf(HTMLLanguage.INSTANCE) }
        }

        /** Either side of markup: an HTML tree, or a template read as text. */
        fun isMarkupSide(file: PsiFile): Boolean = isHtmlSide(file) || isTemplateText(file)
    }
}

/**
 * The template engine that writes into [file], from its file type as an engine's plugin names it,
 * or from its extension where IntelliJ reads the file as text.
 */
fun templateEngine(file: PsiFile): TemplateEngine? =
    when (file.fileType.name.lowercase()) {
        "jte", "kte" -> TemplateEngine.JTE
        "ftl", "freemarker" -> TemplateEngine.FREEMARKER
        "velocity", "vtl" -> TemplateEngine.VELOCITY
        "razor" -> TemplateEngine.RAZOR
        else -> ProjectFiles.engineOf(file.name)
    }
