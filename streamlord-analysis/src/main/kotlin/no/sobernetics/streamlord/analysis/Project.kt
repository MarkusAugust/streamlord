package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.catalog.CatalogNames

/*
 * A whole project judged in one call: which files are read, what each is told of the others, and
 * what comes back.
 */

/**
 * The files of a project, as the analysis asks for them: the driven port of [Analyzer.analyzeProject].
 * A path is counted from the project's root, with `/` between its folders and none at either end;
 * the root itself is the empty string. For a project of `README.md` and `src/main/Page.kt`:
 * `list("")` gives `["src/", "README.md"]`, `list("src")` gives `["main/"]`, and the file is read
 * as `read("src/main/Page.kt")`.
 */
@InternalStreamlordApi
public interface ProjectTree {
    /** The names in [folder], in any order, a folder's own name ending in `/`. Empty where there is no such folder. */
    public fun list(folder: String): List<String>

    /** The text of [file], or null where it cannot be read. */
    public fun read(file: String): String?
}

/** The codes of a value from outside written into code the browser runs, whose warning fails a build. */
private val RUNS_AS_CODE = setOf(IssueCode.UNSAFE_INTERPOLATION, IssueCode.VALUE_AS_EXPRESSION)

/**
 * An [Issue] of a project's sources, as [Analyzer.analyzeProject] finds them: the [path] of its file, with the
 * folder that was read before it, and the [line] and [column] where it starts.
 */
public class ProjectIssue internal constructor(
    public val path: String,
    public val line: Int,
    public val column: Int,
    public val issue: Issue,
) {
    /** The issue with some of its fields changed. */
    @InternalStreamlordApi
    public fun copy(
        path: String = this.path,
        line: Int = this.line,
        column: Int = this.column,
        issue: Issue = this.issue,
    ): ProjectIssue = ProjectIssue(path, line, column, issue)

    override fun equals(other: Any?): Boolean =
        other is ProjectIssue && path == other.path && line == other.line && column == other.column && issue == other.issue

    override fun hashCode(): Int = listOf(path, line, column, issue).hashCode()

    override fun toString(): String = "ProjectIssue(path=$path, line=$line, column=$column, issue=$issue)"

    /**
     * Whether the issue should fail a build: an error, or a warning of a value from outside in code the browser runs,
     * `unsafe-interpolation` or `value-as-expression`, which escaping cannot save.
     */
    public val fails: Boolean
        get() = issue.severity == Severity.ERROR || (issue.code in RUNS_AS_CODE && issue.severity == Severity.WARNING)

    /** The issue as one line in the form compilers write, as [Issue.format] has it: `src/main/kotlin/Page.kt:12:5: error: ... [code]`. */
    public fun format(): String = issue.format(path, SourcePosition(line, column))
}

/** The issues that should fail a build: each error, and each `unsafe-interpolation` or `value-as-expression` warning. A hint never does. */
public fun List<ProjectIssue>.failures(): List<ProjectIssue> = filter { it.fails }

/**
 * Every issue of the project in [tree], read with [prefix]: its Kotlin files, and its HTML and
 * template files, each judged as an editor judges that kind of file, and each told what the
 * others declare: their constants that another file can see, so no private one, and the signals
 * they define and read. Which files are read is [ProjectFiles]' to say. The issues come in path
 * order, then by offset; [failures] keeps those that should fail a build.
 *
 * A host that resolves Kotlin says what it knows in [resolved], which is called once for each Kotlin file, in path order, after
 * all files are read. It gives the source back with [Source.modules], [Source.foreign] and
 * [Source.valueAnswer], the last gathered with [Analyzer.answered], or as it was where it knows nothing. The text must stay as
 * it is: every answer is asked for by its place in what [ProjectTree.read] gave. The signals a file defines are found by its
 * text alone.
 */
@InternalStreamlordApi
public fun Analyzer.analyzeProject(
    tree: ProjectTree,
    prefix: String = CatalogNames.PREFIX,
    resolved: (path: String, source: Source) -> Source = { _, source -> source },
): List<ProjectIssue> = analyzeProject(tree, prefix, above = "", resolved)

/** [analyzeProject] of a tree whose root stands at [above], `src/main`, where a folder named `out` may be a package. */
internal fun Analyzer.analyzeProject(
    tree: ProjectTree,
    prefix: String,
    above: String,
    resolved: (path: String, source: Source) -> Source = { _, source -> source },
): List<ProjectIssue> {
    val sources =
        ProjectFiles.under(tree, above).mapNotNull { path ->
            val language = ProjectFiles.kindOf(path.substringAfterLast('/')) ?: return@mapNotNull null
            tree.read(path)?.let { path to Source(it, language, prefix, engine = ProjectFiles.engineOf(path)) }
        }
    val index = ProjectIndex(prefix)
    for ((path, source) in sources) index.put(path, source.text, source.language)
    val constants = index.constants()
    val marked = index.marked()
    val modules = if (index.withoutStreamlord()) Modules.OFFICIAL_SDK else Modules.UNKNOWN
    return sources.flatMap { (path, file) ->
        val told = file.copy(constants = constants, marked = marked, modules = modules)
        val source = if (file.language == SourceLanguage.KOTLIN) resolved(path, told) else told
        val own =
            when (source.language) {
                SourceLanguage.KOTLIN -> analyzeKotlin(source)
                SourceLanguage.HTML -> analyzeHtml(source)
                SourceLanguage.SETTINGS -> emptyList()
            }
        val signals = projectSignalIssues(source.language, signalReferences(source), index.signalsFor(path))
        source.unsuppressed(own + signals).sortedWith(compareBy({ it.start }, { it.end })).map { issue ->
            val (line, column) = issue.position(source.text)
            ProjectIssue(path, line, column, issue)
        }
    }
}
