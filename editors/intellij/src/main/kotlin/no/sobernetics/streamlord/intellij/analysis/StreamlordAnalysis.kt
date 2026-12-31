package no.sobernetics.streamlord.intellij.analysis

import com.intellij.lang.html.HTMLLanguage
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import no.sobernetics.streamlord.analysis.Analyzer
import no.sobernetics.streamlord.analysis.Catalog
import no.sobernetics.streamlord.analysis.DatastarString
import no.sobernetics.streamlord.analysis.Issue
import no.sobernetics.streamlord.analysis.Modules
import no.sobernetics.streamlord.analysis.ProjectFiles
import no.sobernetics.streamlord.analysis.SignalReference
import no.sobernetics.streamlord.analysis.SiteIssues
import no.sobernetics.streamlord.analysis.Source
import no.sobernetics.streamlord.analysis.SourceLanguage
import no.sobernetics.streamlord.analysis.TemplateEngine
import no.sobernetics.streamlord.analysis.ValueAnswer
import no.sobernetics.streamlord.analysis.ValueQuestion
import no.sobernetics.streamlord.analysis.datastarStrings
import no.sobernetics.streamlord.intellij.index.SignalIndex
import no.sobernetics.streamlord.intellij.settings.StreamlordSettings
import no.sobernetics.streamlord.semantics.Whose
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** What was last read in a file, by the source it was read in. */
private typealias LastRead<T> = CachedValue<AtomicReference<Pair<Source, T>>>

private typealias StringsByStartAndEnd = Pair<Map<Int, DatastarString>, Map<Int, DatastarString>>

/**
 * The analysis, bound to the project's settings and cached per file: every inspection, the
 * annotator and the quick fixes read the same result for the same text.
 */
@Service(Service.Level.PROJECT)
class StreamlordAnalysis(
    private val project: Project,
) {
    val analyzer: Analyzer = Analyzer()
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
        return Modules.known(core, html)
    }

    /**
     * A Kotlin file as the analysis reads it, with each call it asks about resolved by the Kotlin plugin, and the constants the
     * project's other files declare, which no answer of a value's tells from a `val` of the same text.
     */
    private fun source(file: KtFile): Source {
        val text = source(file.text, SourceLanguage.KOTLIN, file)
        // Kotlin's analysis is not to run in a write action, as when a file is moved: there the names decide, as on the UI thread.
        if (ApplicationManager.getApplication().isWriteAccessAllowed) return text
        val calls = resolving(file)
        val index = SignalIndex.getInstance(project)
        return text.copy(
            foreign = calls.foreign,
            official = calls.official,
            constants = index.constants(),
            marked = index.marked(),
        )
    }

    /**
     * [file] as the analysis reads it for colouring, spelling, completion and hover, by the verdicts the issues are found by.
     * Nothing is resolved on the UI thread, should something ask from it: there the names and the text decide.
     */
    fun sourceIn(file: KtFile): Source =
        if (ApplicationManager.getApplication().isDispatchThread) source(file.text, SourceLanguage.KOTLIN, file) else source(file)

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
     * The issues of a Kotlin file, by call site, each value written into a Datastar expression judged by what the Kotlin
     * plugin knows of its type. A call that resolves to something other than Streamlord is read as any call is. The text is judged again when the file, the settings or the project's modules change, after one reading
     * more of it for the values the analysis asks about; an edit elsewhere types those again, and judges them again only when an
     * answer comes out different.
     */
    fun kotlinIssues(file: KtFile): List<SiteIssues> {
        val answers = valueAnswers(file)
        val source = judged(file)
        val memo =
            CachedValuesManager.getCachedValue(
                file,
            ) { CachedValueProvider.Result.create(AtomicReference<Judged>(), file, settings.tracker) }
        memo.get()?.takeIf { it.answers == answers && it.source == source }?.let { return it.issues }
        val issues = analyzer.analyzeKotlinSites(source.copy(valueAnswer = { start, end -> answers[start to end] }))
        memo.set(Judged(answers, source, issues))
        return issues
    }

    /** Whose a call is, as [Source.foreign] and [Source.official] ask, by the one verdict [resolving] keeps for it. */
    private class Calls(
        val foreign: (name: String, nameStart: Int) -> Boolean?,
        val official: (nameStart: Int) -> Boolean,
    )

    /**
     * Whose the call whose name starts at an offset of [file] is, each call resolved once. A call comes to resolve elsewhere
     * through this file's own text, its imports among it, or through a change of the project's libraries, so the verdicts, and
     * the functions with them, are kept until one of those changes; a declaration moved in another file is seen at this file's
     * next edit. While the IDE indexes, every call is taken by its name.
     */
    private fun resolving(file: KtFile): Calls =
        CachedValuesManager.getCachedValue(file) {
            val verdicts = ConcurrentHashMap<Int, Optional<Whose>>()
            val dumb = DumbService.getInstance(project)
            val whose = { at: Int ->
                // Two highlighting passes may resolve the same call at once; the first verdict kept is the one that counts.
                if (dumb.isDumb) {
                    null
                } else {
                    (
                        verdicts[at] ?: Optional.ofNullable(StreamlordResolve.whose(file, at)).let {
                            UiThreadWork.note()
                            verdicts.putIfAbsent(at, it) ?: it.also { resolves.incrementAndGet() }
                        }
                    ).orElse(null)
                }
            }
            val calls = Calls({ _, at -> whose(at)?.let { it == Whose.OTHER } }, { at -> whose(at) == Whose.OFFICIAL })
            CachedValueProvider.Result.create(calls, file, ProjectRootManager.getInstance(project), dumb.modificationTracker)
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

    /**
     * [file] as its issues are found: with each place a `@DatastarExpression` makes an expression, which may be written in any
     * file or library. While the IDE indexes, and on the UI thread, where nothing is resolved, the text finds them.
     */
    internal fun judged(file: KtFile): Source {
        val source = source(file)
        if (ApplicationManager.getApplication().isDispatchThread) return source
        val places =
            CachedValuesManager.getCachedValue(file) {
                val dumb = DumbService.getInstance(project)
                val places = if (dumb.isDumb) null else ValueAnswers.expressions(file)
                CachedValueProvider.Result.create(places, PsiModificationTracker.getInstance(project), dumb.modificationTracker)
            }
        return source.copy(expressions = places)
    }

    /** What is answered of the values the analysis asks about in a file; a value's type can change with any file in the project. Nothing while the IDE indexes. */
    internal fun valueAnswers(file: KtFile): Map<Pair<Int, Int>, ValueAnswer> =
        CachedValuesManager.getCachedValue(file) {
            val dumb = DumbService.getInstance(project)
            val read = judged(file)
            val answers =
                if (dumb.isDumb) emptyMap() else analyzer.answered(read, asked = valueQuestions(file)) { ValueAnswers.of(file, it) }
            CachedValueProvider.Result.create(answers, PsiModificationTracker.getInstance(project), dumb.modificationTracker)
        }

    /** The values of [file] the analysis asks about, found once for each reading of its text: an edit elsewhere asks nothing new. */
    private fun valueQuestions(file: KtFile): List<ValueQuestion> = bySource(file, QUESTIONS, judged(file), analyzer::valueQuestions)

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
     * expression handed to one is no Datastar.
     */
    fun streamlordSignalReferences(file: KtFile): List<SignalReference> =
        bySource(file, REFERENCES, source(file), analyzer::signalReferences)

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

        /**
         * The HTML side applies to HTML and XHTML files, and to the HTML view of a template file, but not to HTML injected into
         * Kotlin, nor into markup the plugin reads itself.
         */
        fun isHtmlSide(file: PsiFile): Boolean {
            if (!file.language.isKindOf(HTMLLanguage.INSTANCE)) return false
            val manager = InjectedLanguageManager.getInstance(file.project)
            if (!manager.isInjectedFragment(file)) return true
            // HTML injected into a Kotlin string is no DSL's, and stays quiet. HTML injected into markup, as the JavaScript plugin
            // injects it into a string of a <script> that holds a tag, is text of the file around it, which is read whole, as VS
            // Code and the check read it: judged on its own, its "</template>" would be a patch's stray end.
            val host = manager.getTopLevelFile(file) ?: return true
            return host !is KtFile && !isMarkupSide(host)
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
 * The template engine that writes into [file], from the file's type as an engine's plugin names it, or from its name
 * where none does. The file's type, not the tree's: the HTML view of a template file has HTML's.
 */
fun templateEngine(file: PsiFile): TemplateEngine? = templateEngine(file.viewProvider.fileType.name, file.name)

/** [templateEngine] of a file the project index reads, which may be open in no editor. */
fun templateEngine(file: VirtualFile): TemplateEngine? = templateEngine(file.fileType.name, file.name)

/**
 * The engine a [fileType] names, by the names of the engines' plugins: `Blade` (com.jetbrains.php.blade), `Go Template`
 * (org.jetbrains.plugins.go-template), `ERB` (org.jetbrains.plugins.ruby) and `EJS` (com.jetbrains.lang.ejs) among them.
 */
private fun templateEngine(
    fileType: String,
    name: String,
): TemplateEngine? =
    when (fileType.lowercase()) {
        "jte", "kte" -> TemplateEngine.JTE
        "ftl", "freemarker" -> TemplateEngine.FREEMARKER
        "velocity", "vtl" -> TemplateEngine.VELOCITY
        "razor" -> TemplateEngine.RAZOR
        "blade" -> TemplateEngine.BLADE
        "go template" -> TemplateEngine.GO
        "erb", "ejs" -> TemplateEngine.ERB
        else -> ProjectFiles.engineOf(name)
    }
