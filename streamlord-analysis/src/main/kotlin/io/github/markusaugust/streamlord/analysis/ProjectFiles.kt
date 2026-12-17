package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.client.regex

/** Which files of a project the analysis and both editors read, and which folders they leave out. */
@InternalStreamlordApi
public object ProjectFiles {
    /**
     * The folders left unread below a project's root, with every hidden one: build output and dependencies. In a source
     * folder as Gradle and Maven have one, `src/main/kotlin`, all but `node_modules` are packages, and read.
     */
    public val SKIPPED_FOLDERS: Set<String> = setOf("build", "node_modules", ".gradle", "dist", "out", "target")

    /**
     * How many markup files and how many Kotlin files an editor lists to read a project, each counted apart
     * so that the pages are not crowded out by sources, and the size above which it leaves a listed file unread.
     * A build reads every file.
     */
    public const val FILE_CAP: Int = 5000
    public const val SIZE_CAP: Int = 1_000_000

    /** HTML's own extensions. */
    public val HTML_EXTENSIONS: Set<String> = setOf("html", "htm", "xhtml")

    /** The template files read as markup by default, whatever language an editor gives them, lowercased and without dots. */
    public val TEMPLATE_EXTENSIONS: List<String> =
        (
            "jte kte ftl ftlh vm mustache hbs handlebars peb pebble twig jinja jinja2 j2 cshtml razor php erb ejs liquid njk edge " +
                "astro svelte vue tmpl gotmpl gohtml"
        ).split(' ')

    /**
     * How the file at [path] is read, a path from the project's root with `/` between its folders: Kotlin or markup
     * by its extension, and null for any other file and for one in a folder left unread.
     */
    public fun languageOf(path: String): SourceLanguage? = if (inSkippedFolder(path)) null else kindOf(path.substringAfterLast('/'))

    /** How a file named [name] is read, wherever it lies. */
    internal fun kindOf(name: String): SourceLanguage? {
        if (isSettings(name)) return SourceLanguage.SETTINGS
        return when (name.substringAfterLast('.', "").lowercase()) {
            "kt" -> SourceLanguage.KOTLIN
            in HTML_EXTENSIONS, in TEMPLATE_EXTENSIONS -> SourceLanguage.HTML
            else -> null
        }
    }

    /** Whether a file named [name] holds Spring's settings, `application.yml` and `application-dev.properties` among them: read for how the codec names signals. */
    public fun isSettings(name: String): Boolean = SETTINGS_FILE.matchEntire(name) != null

    private val SETTINGS_FILE = regex("""application(?:-[\w.-]+)?\.(?:properties|ya?ml)""")

    /**
     * Whether the file at [path], a path from the project's root, lies in a folder left unread: one of
     * [SKIPPED_FOLDERS] that is no package, or a hidden one, anywhere on the way down. A folder above the root is not asked about.
     */
    public fun inSkippedFolder(path: String): Boolean = inSkippedFolder(path, "")

    /** [inSkippedFolder] of a [path] from a root that stands at [above], which may be in a source folder itself. */
    private fun inSkippedFolder(
        path: String,
        above: String,
    ): Boolean {
        val outside = above.split('/')
        val folders = outside + path.split('/').dropLast(1)
        // `src/<source set>/kotlin`, and no other folder of that name: a module may be named so, and has build output of its own.
        val sources = (2 until folders.size).firstOrNull { folders[it] in SOURCE_FOLDERS && folders[it - 2] == "src" } ?: folders.size
        return (outside.size until folders.size).any {
            val folder = folders[it]
            folder.startsWith(".") || folder == "node_modules" || (folder in SKIPPED_FOLDERS && it < sources)
        }
    }

    private val SOURCE_FOLDERS = setOf("kotlin", "java")

    /** The template engine that writes into the file at [path], where its extension names one whose rules are its own. */
    public fun engineOf(path: String): TemplateEngine? =
        when (path.substringAfterLast('.', "").lowercase()) {
            "jte", "kte" -> TemplateEngine.JTE
            "ftl", "ftlh", "ftlx" -> TemplateEngine.FREEMARKER
            "vm", "vtl" -> TemplateEngine.VELOCITY
            "cshtml", "razor" -> TemplateEngine.RAZOR
            "php" -> if (path.lowercase().endsWith(".blade.php")) TemplateEngine.BLADE else null
            "gohtml", "gotmpl", "tmpl" -> TemplateEngine.GO
            "erb", "ejs" -> TemplateEngine.ERB
            else -> null
        }

    /** The path of every file of [tree] that is read, in path order, its root standing at [above]. */
    internal fun under(
        tree: ProjectTree,
        above: String,
    ): List<String> {
        val out = ArrayList<String>()

        fun walk(folder: String) {
            for (name in tree.list(folder)) {
                val path = if (folder.isEmpty()) name.removeSuffix("/") else folder + "/" + name.removeSuffix("/")
                when {
                    !name.endsWith("/") -> if (kindOf(name) != null) out += path
                    !inSkippedFolder("$path/", above) -> walk(path)
                }
            }
        }
        walk("")
        return out.sorted()
    }
}
