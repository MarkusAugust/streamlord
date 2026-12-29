@file:OptIn(ExperimentalJsExport::class)

package no.sobernetics.streamlord.editor

import no.sobernetics.streamlord.analysis.Analyzer
import no.sobernetics.streamlord.analysis.Completion
import no.sobernetics.streamlord.analysis.MarkedNames
import no.sobernetics.streamlord.analysis.Modules
import no.sobernetics.streamlord.analysis.ProjectFiles
import no.sobernetics.streamlord.analysis.ProjectIndex
import no.sobernetics.streamlord.analysis.ProjectSignals
import no.sobernetics.streamlord.analysis.SignalFacts
import no.sobernetics.streamlord.analysis.SignalProperty
import no.sobernetics.streamlord.analysis.SignalReference
import no.sobernetics.streamlord.analysis.SiteIssues
import no.sobernetics.streamlord.analysis.Source
import no.sobernetics.streamlord.analysis.SourceLanguage
import no.sobernetics.streamlord.analysis.TemplateEngine
import no.sobernetics.streamlord.analysis.Workspace
import no.sobernetics.streamlord.analysis.collectSelectors
import no.sobernetics.streamlord.analysis.collectSignalDefinitions
import no.sobernetics.streamlord.analysis.collectSignalFacts
import no.sobernetics.streamlord.analysis.collectSignals
import no.sobernetics.streamlord.analysis.complete
import no.sobernetics.streamlord.analysis.declaredNames
import no.sobernetics.streamlord.analysis.hover
import no.sobernetics.streamlord.analysis.projectSignalIssues
import no.sobernetics.streamlord.analysis.signalDeclarations
import no.sobernetics.streamlord.analysis.signalDriftIn
import no.sobernetics.streamlord.analysis.signalSites
import no.sobernetics.streamlord.analysis.signatureHelp
import no.sobernetics.streamlord.analysis.siteAt
import no.sobernetics.streamlord.analysis.unsuppressed
import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.analysis.Fix as AnalysedFix
import no.sobernetics.streamlord.analysis.Issue as AnalysedIssue
import no.sobernetics.streamlord.analysis.SignalDeclaration as AnalysedDeclaration
import no.sobernetics.streamlord.analysis.SignalSite as AnalysedSite

/*
 * The driving port of the analysis for an editor written in TypeScript: what the VS Code
 * extension's adapters call, and all they call. Text and plain values go in, plain objects come
 * out, and the TypeScript types of both are generated from this file and InspectorPort.kt.
 */

internal val analyzer = Analyzer()

// ---- Diagnostics -------------------------------------------------------------------------------

@JsExport
interface TextEdit {
    val start: Int
    val end: Int
    val text: String
}

@JsExport
interface Fix {
    val title: String
    val start: Int
    val end: Int

    /** Made when read, since most fixes are never applied. */
    val text: String
    val edits: Array<TextEdit>?

    /** False where the fix is offered and not preferred; absent otherwise. */
    val preferred: Boolean?
}

@JsExport
interface Issue {
    val start: Int
    val end: Int
    val message: String

    /** `error`, `warning`, `info` or `hint`. */
    val severity: String
    val code: String
    val link: String
    val fixes: Array<Fix>?
}

private fun plain(fix: AnalysedFix): Fix {
    val o =
        plain<Fix>(
            "title" to fix.title,
            "start" to fix.start,
            "end" to fix.end,
            "edits" to
                fix.edits
                    .takeIf { it.isNotEmpty() }
                    ?.map {
                        plain<TextEdit>(
                            "start" to it.start,
                            "end" to it.end,
                            "text" to it.text,
                        )
                    }?.toTypedArray(),
            "preferred" to if (fix.preferred) null else false,
        )
    val text: dynamic = js("({ enumerable: true })")
    text.get = { fix.text }
    js("Object").defineProperty(o, "text", text)
    return o
}

private fun plain(issue: AnalysedIssue): Issue =
    plain(
        "start" to issue.start,
        "end" to issue.end,
        "message" to issue.message,
        "severity" to issue.severity.name.lowercase(),
        "code" to issue.code.id,
        "link" to issue.link,
        "fixes" to
            issue.fixes
                .takeIf { it.isNotEmpty() }
                ?.map(::plain)
                ?.toTypedArray(),
    )

/** How VS Code describes a file: by its text alone, which sees no classpath, so a Kotlin file's imports say which modules it has. */
private fun source(
    src: String,
    kotlin: Boolean,
    prefix: String = CatalogNames.PREFIX,
    constants: Array<String> = emptyArray(),
    engine: TemplateEngine? = null,
    withoutStreamlord: Boolean = false,
    marked: MarkedNames = MarkedNames(),
): Source =
    Source(
        src,
        if (kotlin) SourceLanguage.KOTLIN else SourceLanguage.HTML,
        prefix,
        if (withoutStreamlord) Modules.OFFICIAL_SDK else Modules.FROM_IMPORTS,
        constants.toHashSet(),
        marked = marked,
        prefixSetting = PREFIX_SETTING,
        engine = engine,
    )

/** The engine of a file: the one its document's [languageId] names, as the template extensions name their languages, or else its [path]'s. */
private fun engineOf(
    languageId: String?,
    path: String?,
): TemplateEngine? = engineOf(languageId) ?: path?.let(ProjectFiles::engineOf)

/** The engine of a document VS Code gives [languageId], as the template extensions name their languages. */
private fun engineOf(languageId: String?): TemplateEngine? =
    when (languageId) {
        "jte", "kte" -> TemplateEngine.JTE
        "freemarker", "ftl" -> TemplateEngine.FREEMARKER
        "velocity" -> TemplateEngine.VELOCITY
        "razor", "aspnetcorerazor" -> TemplateEngine.RAZOR
        "blade" -> TemplateEngine.BLADE
        "gotemplate" -> TemplateEngine.GO
        "erb", "ejs" -> TemplateEngine.ERB
        else -> null
    }

/** The prefix setting by the id VS Code's settings are searched by. */
private const val PREFIX_SETTING = "streamlord.attributePrefix"

/** The setting that turns the signal checks off, as a message names it. */
private const val SIGNALS_SWITCH = "the setting streamlord.diagnostics.unknownSignals"

// The adapters hand the same array until the workspace changes, so its set is made once.
private var lastNames: Array<String>? = null
private var lastSet: Set<String> = emptySet()

private fun setOf(names: Array<String>): Set<String> {
    if (names !== lastNames) {
        lastSet = names.toHashSet()
        lastNames = names
    }
    return lastSet
}

/**
 * What is wrong in [src], a Kotlin file when [kotlin] and markup otherwise. [constants] are the
 * `const val` names of the workspace. With [defined], the signals the workspace defines, a read of
 * a signal that is none of them is reported too; with [others], what the workspace's other files
 * say about signals, so is a signal the server reads that no page declares. [languageId] is VS
 * Code's for the document, which names the template engine that writes into it; where it names
 * none, the file's [path] does, as in IntelliJ and a build. [withoutStreamlord] is what [WorkspaceIndex.withoutStreamlord] says, and
 * [marked] what [WorkspaceIndex.marked] does.
 */
@JsExport
fun diagnose(
    src: String,
    kotlin: Boolean,
    prefix: String,
    constants: Array<String>,
    defined: Array<String>?,
    others: Array<DriftFacts>?,
    languageId: String? = null,
    path: String? = null,
    withoutStreamlord: Boolean = false,
    marked: Marked? = null,
): Array<Issue> {
    val file =
        source(src, kotlin, prefix, constants, engineOf(languageId, path), withoutStreamlord, marked?.names ?: MarkedNames())
    val found = if (kotlin) sites(file).flatMap { it.issues } else analyzer.analyzeHtml(file)
    val workspace =
        object : ProjectSignals {
            override fun defined() = defined?.let(::setOf)

            // Read once: the check asks for the file's facts, and the drift check again.
            private val ownFacts by lazy(LazyThreadSafetyMode.NONE) { others?.let { collectSignalFacts(file) } }

            override fun own() = ownFacts

            override fun others() = facts(others ?: emptyArray())

            override fun drift(): List<AnalysedIssue>? = own()?.let { mine -> others?.let { driftOf(mine, it) } }

            override val switch get() = SIGNALS_SWITCH
        }
    val project = projectSignalIssues(file.language, analyzer.signalReferences(file), workspace)
    return file.unsuppressed(found + project).map(::plain).toTypedArray()
}

/** What a workspace's Kotlin marks with `@DatastarExpression`, as [WorkspaceIndex.marked] gives it and [diagnose] takes it. */
@JsExport
class Marked internal constructor(
    internal val names: MarkedNames,
)

/** The drift check last worked out, for the file's own facts and the other files' as given, which the index hands back the same until one changes. */
private var lastDrift: Triple<SignalFacts, Array<DriftFacts>, List<AnalysedIssue>>? = null

/** The drift check for a file of [own] facts among [others], the last answer again while neither changed. */
private fun driftOf(
    own: SignalFacts,
    others: Array<DriftFacts>,
): List<AnalysedIssue> {
    lastDrift?.let { (ownBefore, othersBefore, issues) ->
        if (ownBefore == own && othersBefore.size == others.size &&
            othersBefore.indices.all { othersBefore[it] === others[it] }
        ) {
            return issues
        }
    }
    return signalDriftIn(own, { facts(others) }, SIGNALS_SWITCH).also { lastDrift = Triple(own, others.copyOf(), it) }
}

/** What the workspace's other files say about signals, as the analysis holds it. */
private fun facts(others: Array<DriftFacts>): List<SignalFacts> =
    others.map { o ->
        val classes =
            o.classes.associate { c ->
                c.name to
                    c.properties.mapIndexed {
                        i,
                        name,
                        ->
                        SignalProperty(name, 0, 0, c.kotlinNames.getOrNull(i)?.takeIf { it.isNotEmpty() })
                    }
            }
        SignalFacts(
            o.declared.toSet(),
            o.readInto.toSet(),
            classes,
            emptyList(),
            o.encoded.toSet(),
            o.patched.toSet(),
            o.packageName,
            o.imports.toSet(),
            o.renamesSignals,
            o.opaqueClasses.toSet(),
            o.writesAtRunTime,
            o.jacksonClasses.toSet(),
        )
    }

// The Kotlin file analysed last: the lightbulb asks about the text the diagnostics were just made for.
private var lastSites: Pair<Source, List<SiteIssues>>? = null

private fun sites(file: Source): List<SiteIssues> {
    lastSites?.takeIf { it.first == file }?.let { return it.second }
    return analyzer.analyzeKotlinSites(file).also { lastSites = file to it }
}

// ---- The workspace's signals -------------------------------------------------------------------

/** Which files of the workspace are read: as the analysis and the IntelliJ plugin read them. */
@JsExport
interface WorkspaceFiles {
    /** The folders left unread, with every hidden one. */
    val skippedFolders: Array<String>

    /** HTML's own extensions and the template files', read as markup whatever language an extension gives them. */
    val markupExtensions: Array<String>

    /**
     * The endings of a file's name that say it is markup the analysis reads, an open document of any language among
     * them, as a Ruby extension opens `.html.erb` as `ruby`: [markupExtensions] but `php` and `erb`, which a PHP file and a
     * Ruby one end in too, and those two only as `.blade.php` and as HTML's extensions before `.erb`. Without dots.
     */
    val markupNames: Array<String>

    /** How many markup files and how many Kotlin files are listed, and the size above which a listed file is left unread. */
    val fileCap: Int
    val sizeCap: Int

    /** A glob of Spring's settings files, read for how the codec names signals. */
    val settingsGlob: String
}

@JsExport
fun workspaceFiles(): WorkspaceFiles =
    plain(
        "skippedFolders" to ProjectFiles.SKIPPED_FOLDERS.plain(),
        "markupExtensions" to (ProjectFiles.HTML_EXTENSIONS + ProjectFiles.TEMPLATE_EXTENSIONS).plain(),
        "markupNames" to MARKUP_NAMES.plain(),
        "fileCap" to ProjectFiles.FILE_CAP,
        "sizeCap" to ProjectFiles.SIZE_CAP,
        "settingsGlob" to "**/application*.{properties,yml,yaml}",
    )

/** The extensions a file of code ends in too, read by its name only after the engine's or HTML's own. */
private val CODE_TOO = setOf("php", "erb")

private val MARKUP_NAMES: List<String> =
    (ProjectFiles.HTML_EXTENSIONS + ProjectFiles.TEMPLATE_EXTENSIONS).filter { it !in CODE_TOO } +
        "blade.php" +
        ProjectFiles.HTML_EXTENSIONS.map { "$it.erb" }

/**
 * Whether a file named [name] is markup by its name alone, whatever language its document has: it ends in one of
 * [WorkspaceFiles.markupNames], or it is `.erb` with no other extension before it, as Sinatra names a view, `card.erb`.
 * `card.js.erb` is a script.
 */
@JsExport
fun markupByName(name: String): Boolean =
    name.lowercase().let { lower ->
        MARKUP_NAMES.any { lower.endsWith(".$it") } || (lower.endsWith(".erb") && '.' !in lower.removeSuffix(".erb").trimStart('.'))
    }

/** Whether the file at [path], counted from the workspace folder that holds it, lies in a folder left unread. */
@JsExport
fun inSkippedFolder(path: String): Boolean = ProjectFiles.inSkippedFolder(path)

/** How a file named [name] is read where VS Code gives it no language the extension reads: `kotlin`, `html`, `settings`, or null for a file left unread. */
@JsExport
fun languageOfFile(name: String): String? =
    when (ProjectFiles.languageOf(name)) {
        SourceLanguage.KOTLIN -> "kotlin"
        SourceLanguage.HTML -> "html"
        SourceLanguage.SETTINGS -> "settings"
        null -> null
    }

/** What one file gives the workspace: the signals it names and defines, its ids and classes, and what its Kotlin lets other files see. */
@JsExport
interface FileSignals {
    val signals: Array<String>
    val definitions: Array<String>
    val ids: Array<String>
    val classes: Array<String>
    val constants: Array<String>
    val others: Array<String>
}

/** A `@Serializable` class of a file and the names of its properties, which are signals once something reads signals into it. */
@JsExport
interface SignalClass {
    val name: String
    val properties: Array<String>

    /** Each property's name in Kotlin where the codec writes it under another, beside [properties]; empty where the two are one. */
    val kotlinNames: Array<String>
}

/**
 * What one file tells another about the signals the server reads: the signals it declares, the
 * classes it reads signals into ([readInto]), declares a page from ([encoded]) and patches
 * ([patched]), and its own `@Serializable` classes. [reads] are the names it may read, its lookups and every property of
 * its classes: a name declared elsewhere or no more changes its verdict only when it is one. Its
 * [packageName] and [imports] say which class a name in [readInto] or [encoded] is.
 */
@JsExport
interface DriftFacts {
    val declared: Array<String>
    val readInto: Array<String>
    val encoded: Array<String>
    val patched: Array<String>
    val classes: Array<SignalClass>
    val reads: Array<String>
    val packageName: String
    val imports: Array<String>

    /** Whether the file sets a naming strategy for a Jackson mapper, and whether it writes signals at run time. */
    val renamesSignals: Boolean
    val writesAtRunTime: Boolean

    /** The classes the codec alone names, and the Jackson classes among [classes]. */
    val opaqueClasses: Array<String>
    val jacksonClasses: Array<String>
}

/** What [src] tells the other files about the signals the server reads. */
@JsExport
fun driftFactsOf(
    src: String,
    kotlin: Boolean,
    prefix: String,
): DriftFacts = plain(collectSignalFacts(source(src, kotlin, prefix)))

private fun plain(facts: SignalFacts): DriftFacts =
    plain(
        "reads" to
            (
                facts.lookups.map { it.name } +
                    facts.classes.values
                        .flatten()
                        .map { it.name }
            ).toSet().plain(),
        "declared" to facts.declared.plain(),
        "readInto" to facts.signalTypes.plain(),
        "encoded" to facts.encodedTypes.plain(),
        "patched" to facts.patchedTypes.plain(),
        "classes" to
            facts.classes
                .map { (name, properties) ->
                    plain<SignalClass>(
                        "name" to name,
                        "properties" to properties.map { it.name }.plain(),
                        "kotlinNames" to properties.map { it.kotlinName.orEmpty() }.plain(),
                    )
                }.toTypedArray(),
        "packageName" to facts.packageName,
        "imports" to facts.imports.plain(),
        "renamesSignals" to facts.renamesSignals,
        "writesAtRunTime" to facts.writesAtRunTime,
        "opaqueClasses" to facts.opaqueClasses.plain(),
        "jacksonClasses" to facts.jacksonClasses.plain(),
    )

@JsExport
fun signalsOf(
    src: String,
    kotlin: Boolean,
    prefix: String,
): FileSignals {
    val file = source(src, kotlin, prefix)
    val selectors = collectSelectors(src)
    val names = if (kotlin) declaredNames(src) else null
    return plain(
        "signals" to collectSignals(file).plain(),
        "definitions" to collectSignalDefinitions(file).plain(),
        "ids" to selectors.ids.plain(),
        "classes" to selectors.classes.plain(),
        "constants" to names?.constants.orEmpty().plain(),
        "others" to names?.others.orEmpty().plain(),
    )
}

/**
 * The workspace's files as the analysis holds them, each known by the key the extension gives it: a
 * Kotlin file's imports say which modules it has. [put] and [remove] answer whether the other files are
 * to be judged again.
 */
@JsExport
class WorkspaceIndex(
    prefix: String,
) {
    private val index = ProjectIndex(prefix)

    // The analysis hands the same set until one changes, and so do these: `diagnose` knows an array it has read.
    private var definitions: Pair<Set<String>, Array<String>>? = null
    private var constants: Pair<Set<String>, Array<String>>? = null
    private val drift = HashMap<String, Pair<SignalFacts, DriftFacts>>()

    /**
     * Reads [text] as the file [key] in [language], as [languageOfFile] names it; without [facts], what it says of the server's
     * reads waits for [readFacts]. The engine that writes into it is the one an open document's [languageId] names, as its
     * checks have it, or else the one its name names.
     */
    fun put(
        key: String,
        text: String,
        language: String,
        facts: Boolean,
        languageId: String?,
    ): Boolean =
        index.put(
            key,
            text,
            when (language) {
                "kotlin" -> SourceLanguage.KOTLIN
                "settings" -> SourceLanguage.SETTINGS
                else -> SourceLanguage.HTML
            },
            facts,
            engineOf(languageId, key),
        )

    fun readFacts(
        key: String,
        text: String,
    ): Boolean = index.readFacts(key, text)

    /** Forgets the file [key], or every file under the folder there. */
    fun remove(key: String): Boolean = index.remove(key).also { drift.keys.retainAll(index.paths()) }

    fun signals(): Array<String> = index.signals().plain()

    fun definitions(): Array<String> = same(definitions, index.definitions()).also { definitions = it }.second

    fun constants(): Array<String> = same(constants, index.constants()).also { constants = it }.second

    fun marked(): Marked = Marked(index.marked())

    /** Whether the workspace has the official SDK and nothing of Streamlord, as its imports say. */
    fun withoutStreamlord(): Boolean = index.withoutStreamlord()

    fun ids(): Array<String> = index.selectors().ids.plain()

    fun classes(): Array<String> = index.selectors().classes.plain()

    /** What every file but [key] tells it about the signals the server reads. */
    fun driftExcept(key: String): Array<DriftFacts> =
        index
            .paths()
            .filter { it != key }
            .map { path ->
                val facts = index.signalsFor(path).own()!!
                (drift[path]?.takeIf { it.first === facts } ?: (facts to plain(facts)).also { drift[path] = it }).second
            }.toTypedArray()

    private fun same(
        last: Pair<Set<String>, Array<String>>?,
        now: Set<String>,
    ) = last?.takeIf { it.first === now } ?: (now to now.plain())
}

// ---- Navigation and rename ---------------------------------------------------------------------

@JsExport
interface SignalDeclaration {
    val start: Int
    val end: Int
    val name: String

    /** How a new name is written there: `name`, `key`, `objectKey` or `property`. */
    val kind: String
}

@JsExport
interface SignalRead {
    val start: Int
    val end: Int
    val name: String
}

/** Where a file defines and reads signals. */
@JsExport
interface SignalPlaces {
    val declarations: Array<SignalDeclaration>
    val reads: Array<SignalRead>
}

/** One place that names a signal: a part of a read's path, or with [declaration] a place that defines it. */
@JsExport
interface SignalSite {
    val start: Int
    val end: Int
    val signal: String
    val declaration: SignalDeclaration?
}

private val KINDS =
    mapOf(
        AnalysedDeclaration.Kind.NAME to "name",
        AnalysedDeclaration.Kind.KEY to "key",
        AnalysedDeclaration.Kind.OBJECT_KEY to "objectKey",
        AnalysedDeclaration.Kind.PROPERTY to "property",
    )

private fun plain(d: AnalysedDeclaration): SignalDeclaration =
    plain(
        "start" to d.start,
        "end" to d.end,
        "name" to d.name,
        "kind" to KINDS[d.kind],
    )

private fun analysed(d: SignalDeclaration): AnalysedDeclaration =
    AnalysedDeclaration(d.start, d.end, d.name, KINDS.entries.first { it.value == d.kind }.key)

private fun plain(site: AnalysedSite): SignalSite =
    plain("start" to site.start, "end" to site.end, "signal" to site.signal, "declaration" to site.declaration?.let(::plain))

private fun analysed(site: SignalSite): AnalysedSite = AnalysedSite(site.start, site.end, site.signal, site.declaration?.let(::analysed))

private fun sites(
    places: SignalPlaces,
    defined: Array<String>,
): List<AnalysedSite> =
    signalSites(places.reads.map { SignalReference(it.start, it.end, it.name) }, places.declarations.map(::analysed), setOf(defined))

@JsExport
fun signalPlaces(
    src: String,
    kotlin: Boolean,
    prefix: String,
    path: String? = null,
    languageId: String? = null,
): SignalPlaces {
    val file = source(src, kotlin, prefix, engine = engineOf(languageId, path))
    return plain(
        "declarations" to signalDeclarations(file).map(::plain).toTypedArray(),
        "reads" to
            analyzer
                .signalReferences(file)
                .map { plain<SignalRead>("start" to it.start, "end" to it.end, "name" to it.name) }
                .toTypedArray(),
    )
}

/** The place at [offset] that names a signal of [defined], the signals the workspace defines, or null. */
@JsExport
fun signalSiteAt(
    places: SignalPlaces,
    defined: Array<String>,
    offset: Int,
): SignalSite? = siteAt(sites(places, defined), offset)?.let(::plain)

/** The places that name the signal [name], and with [under] those that define a signal under it. */
@JsExport
fun signalSitesNaming(
    places: SignalPlaces,
    defined: Array<String>,
    name: String,
    under: Boolean,
): Array<SignalSite> = sites(places, defined).filter { it.names(name, under) }.map(::plain).toTypedArray()

/** Why the signal at [site] cannot be renamed from there, or null. */
@JsExport
fun renameRefusal(site: SignalSite): String? = analysed(site).renameRefusal()

/** What goes over [site] in [text] when the signal [old] is renamed [newName], or null when nothing written there can name it. */
@JsExport
fun renameText(
    text: String,
    site: SignalSite,
    old: String,
    newName: String,
): String? = analysed(site).renameText(text, old, newName)

// ---- Completion, hover and signature help -----------------------------------------------------

@JsExport
interface SnippetPlace {
    val start: Int
    val end: Int
    val choices: Array<String>
}

@JsExport
interface SnippetText {
    val text: String

    /** In the order the caret visits them. */
    val places: Array<SnippetPlace>
}

@JsExport
interface CompletionItem {
    val label: String

    /** `signal`, `action`, `option`, `scope`, `attribute`, `event`, `modifier`, `value`, `id` or `class`. */
    val kind: String

    /** Where the text the item replaces starts; it ends at the caret, or, where the editor replaces, at [replaceTo]. */
    val replaceFrom: Int

    /** Where the word the caret stands in ends: what the item replaces when the editor replaces rather than inserts. */
    val replaceTo: Int
    val insert: String?
    val snippet: SnippetText?
    val detail: String?
    val tail: String?

    /** Markdown. */
    val doc: String?
    val filter: String?
}

@JsExport
interface HoverText {
    val start: Int
    val end: Int
    val markdown: String
}

@JsExport
interface Signature {
    val label: String
    val doc: String

    /** Where each parameter stands in [label], as `[start, end]`. */
    val parameters: Array<Array<Int>>
    val active: Int

    /** What each parameter is, in Markdown, in order. */
    val parameterDocs: Array<String>
}

/** The attribute prefix Datastar reads when none is set. */
@JsExport
fun defaultPrefix(): String = CatalogNames.PREFIX

/**
 * The items to offer at [offset] of [src], in the order shown: [signals], [ids] and [classes] are
 * those the workspace defines, and [attributeNames] is false where the editor offers those already.
 */
@JsExport
fun complete(
    src: String,
    offset: Int,
    kotlin: Boolean,
    prefix: String,
    signals: Array<String>,
    ids: Array<String>,
    classes: Array<String>,
    attributeNames: Boolean,
    languageId: String? = null,
    path: String? = null,
): Array<CompletionItem> {
    val workspace = Workspace(signals.asList(), ids.asList(), classes.asList(), called = "workspace")
    return analyzer
        .complete(source(src, kotlin, prefix, engine = engineOf(languageId, path)), offset, workspace, attributeNames)
        .items
        .map(::plain)
        .toTypedArray()
}

private fun plain(item: Completion): CompletionItem {
    val snippet =
        item.snippet?.let { s ->
            val places = s.places.map { plain<SnippetPlace>("start" to it.start, "end" to it.end, "choices" to it.choices.plain()) }
            plain<SnippetText>("text" to s.text, "places" to places.toTypedArray())
        }
    return plain(
        "label" to item.label,
        "kind" to item.kind.name.lowercase(),
        "replaceFrom" to item.replaceFrom,
        "replaceTo" to item.replaceTo,
        "insert" to item.insert,
        "snippet" to snippet,
        "detail" to item.detail,
        "tail" to item.tail,
        "doc" to item.doc,
        "filter" to item.filter,
    )
}

/** The documentation of what stands at [offset] of [src], or null. */
@JsExport
fun hover(
    src: String,
    offset: Int,
    kotlin: Boolean,
    prefix: String,
    languageId: String? = null,
    path: String? = null,
): HoverText? {
    val found = analyzer.hover(source(src, kotlin, prefix, engine = engineOf(languageId, path)), offset) ?: return null
    return plain("start" to found.start, "end" to found.end, "markdown" to found.markdown)
}

/** The parameters of the action call [offset] of [src] stands in, or null. */
@JsExport
fun signatureHelp(
    src: String,
    offset: Int,
    kotlin: Boolean,
    prefix: String,
    languageId: String? = null,
    path: String? = null,
): Signature? {
    val help = analyzer.signatureHelp(source(src, kotlin, prefix, engine = engineOf(languageId, path)), offset) ?: return null
    val parameters = help.parameters.map { arrayOf(it.first, it.last + 1) }.toTypedArray()
    return plain(
        "label" to help.label,
        "doc" to help.doc,
        "parameters" to parameters,
        "active" to help.active,
        "parameterDocs" to help.parameterDocs.toTypedArray(),
    )
}
