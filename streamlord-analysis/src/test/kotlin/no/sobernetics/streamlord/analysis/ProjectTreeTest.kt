package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A project held in memory: the [ProjectTree] the tests hand [Analyzer.analyzeProject], each file by its path from the root. */
class MemoryTree(
    private val files: Map<String, String>,
) : ProjectTree {
    override fun list(folder: String): List<String> {
        val under = if (folder.isEmpty()) "" else "$folder/"
        return files.keys
            .filter { it.startsWith(under) }
            .map { it.removePrefix(under) }
            .map { if ('/' in it) it.substringBefore('/') + "/" else it }
            .distinct()
    }

    override fun read(file: String): String? = files[file]
}

/** [Analyzer.analyzeProject] over a [ProjectTree]: which files it reads, how each is judged, and what the files say of each other. */
class ProjectTreeTest {
    private val analyzer = Analyzer()

    private val written = LinkedHashMap<String, String>()

    private fun write(
        path: String,
        text: String,
    ) {
        written[path] = text
    }

    /** The issues of the files [write] has put in the project. */
    private fun project() = analyzer.analyzeProject(MemoryTree(written))

    private val ProjectIssue.name get() = path.substringAfterLast('/')

    private val swallowed = "fun f() = dataOnClick(\"\$count++\")\n"

    private fun found(vararg files: Pair<String, String>) =
        analyzer.analyzeProject(MemoryTree(files.toMap())).map { Triple(it.path, it.issue.code, "${it.line}:${it.column}") }

    @Test
    fun `judges a Kotlin file and an HTML file, each as its kind`() {
        assertEquals(
            listOf(
                Triple("kotlin/Page.kt", IssueCode.KOTLIN_INTERPOLATION, "1:24"),
                // A syntax error sits at the end of the expression, which is the closing quote of the attribute.
                Triple("resources/cart.html", IssueCode.EXPRESSION_SYNTAX, "2:27"),
            ),
            found(
                "kotlin/Page.kt" to "fun f() = dataOnClick(\"\$count++\")\n",
                "resources/cart.html" to "<main>\n<button data-on:click=\"1 +\">x</button>\n</main>\n",
            ),
        )
    }

    @Test
    fun `leaves out build output, dependencies and hidden folders, wherever they stand below the root`() {
        val left = listOf("build", "node_modules", ".gradle", "dist", "out", "target", ".idea", "src/.cache", "src/target")
        val files = left.map { "$it/B.kt" to swallowed } + ("src/A.kt" to swallowed) + ("src/building/C.kt" to swallowed)
        assertEquals(listOf("src/A.kt", "src/building/C.kt"), found(*files.toTypedArray()).map { it.first })
    }

    @Test
    fun `reads a package named as build output below a source folder, and no build output there`() {
        val read =
            listOf(
                "app/src/main/kotlin/com/acme/adapter/out/A.kt",
                "src/jvmMain/kotlin/build/B.kt",
                "src/main/java/target/dist/C.kt",
            )
        // A module's own name may be kotlin; what it builds is still output, and so are a generated source folder and a hidden one.
        val left =
            listOf(
                "kotlin/build/D.kt",
                "build/generated/src/main/kotlin/out/E.kt",
                "src/main/kotlin/.cache/F.kt",
                "src/main/resources/static/dist/g.html",
                "node_modules/x/src/main/java/H.kt",
                "src/main/kotlin/com/acme/web/node_modules/y/I.kt",
                "src/java/svc/target/classes/J.kt",
                "src/kotlin/app/build/generated/ksp/K.kt",
                "src/main/resources/kotlin/demo/build/l.html",
            )
        val files = (read + left).associateWith { if (it.endsWith(".kt")) swallowed else "<b data-text=\"1 +\"></b>" }
        assertEquals(read.sorted(), found(*files.toList().toTypedArray()).map { it.first })
    }

    @Test
    fun `reads no file that is neither Kotlin nor markup`() {
        assertEquals(
            emptyList(),
            found("notes.md" to "<button data-on:click=\"1 +\">x</button>", "Page.java" to "class Page { String s = \"\$count++\"; }"),
        )
    }

    // FreeMarker writes ${...} before the browser reads the value, so inside a JavaScript template it is the engine's too: a value
    // written into the expression. In plain HTML it is JavaScript's, where `user.name!'x'` does not parse.
    @Test
    fun `judges a template file by the rules of the engine its name gives it`() {
        val page = "<p data-text=\"`Hi \${user.name!'x'}`\"></p>\n"
        assertEquals(
            listOf("templates/hello.ftl" to IssueCode.VALUE_AS_EXPRESSION, "templates/hello.html" to IssueCode.EXPRESSION_SYNTAX),
            found("templates/hello.ftl" to page, "templates/hello.html" to page).map { it.first to it.second },
        )
    }

    @Test
    fun `a signal a file reads and no file defines is unknown, and known once another file defines it`() {
        val reads = "cart.html" to "<p data-text=\"\$total\"></p>\n"
        assertEquals(listOf(Triple("cart.html", IssueCode.UNKNOWN_SIGNAL, "1:15")), found(reads))
        assertEquals(emptyList(), found(reads, "Page.kt" to "fun f() = dataSignals(\"total\", \"0\")\n"))
        assertEquals(emptyList(), found(reads, "layout/base.jte" to "<body data-signals:total=\"0\"></body>\n"))
    }

    // The DSL's short helpers share their names with other APIs, so one counts only where the file names the DSL.
    @Test
    fun `a call named as a short helper of the DSL defines a signal only in a file that imports the DSL`() {
        val reads = "cart.html" to "<p data-text=\"\$total\"></p>\n"
        val call = "fun f() = toggle(\"total\")\n"
        assertEquals(listOf(Triple("cart.html", IssueCode.UNKNOWN_SIGNAL, "1:15")), found(reads, "Own.kt" to call))
        assertEquals(emptyList(), found(reads, "Page.kt" to "import no.sobernetics.streamlord.html.*\n\n$call"))
    }

    @Test
    fun `a signal the server reads that no page declares is told where the class names it`() {
        val handler =
            """
            @Serializable
            data class SearchSignals(val query: String = "", val drafft: String = "")

            fun route() {
                val signals = call.readSignalsOr(SearchSignals())
            }
            """.trimIndent()
        val page = "search.html" to "<div data-signals=\"{query: ''}\"><input data-bind=\"draft\"></div>\n"
        assertEquals(listOf(Triple("Routes.kt", IssueCode.SIGNAL_NEVER_DECLARED, "2:54")), found("Routes.kt" to handler, page))
    }

    @Test
    fun `places an issue by line and column from 1, a CRLF line ending being one line break`() {
        write("A.kt", swallowed)
        write("B.kt", "package p\r\n\r\n$swallowed")
        val found = project().failures().map { Triple(it.name, it.line, it.column) }
        assertEquals(listOf(Triple("A.kt", 1, 24), Triple("B.kt", 3, 24)), found)
    }

    @Test
    fun `a host that resolves the code tells of each file by its path, and a file it knows nothing of is read as before`() {
        val page = "fun f(q: Row) = p { dataOnClick(\"go('\${q.label}')\") }\n"
        val files = MemoryTree(mapOf("a/Page.kt" to page, "b/Page.kt" to page, "c/Page.kt" to page, "d.html" to "<p></p>"))
        val asked = ArrayList<String>()
        val found =
            analyzer.analyzeProject(files) { path, source ->
                asked += path
                when (path) {
                    "a/Page.kt" -> source.copy(valueAnswer = { _, _ -> ValueAnswer("kotlin.Int") })
                    "b/Page.kt" -> source.copy(valueAnswer = { _, _ -> ValueAnswer("kotlin.String") })
                    else -> source
                }
            }
        assertEquals(listOf("b/Page.kt" to Severity.WARNING, "c/Page.kt" to Severity.HINT), found.map { it.path to it.issue.severity })
        assertEquals(listOf("a/Page.kt", "b/Page.kt", "c/Page.kt"), asked)
    }

    @Test
    fun `fails a build on an error and on an unsafe interpolation that is a warning, not on a hint`() {
        write("Click.kt", swallowed)
        write("Link.kt", "fun link(url: String) = a { dataOnClick(\"@get('\$url')\") }\n")
        write("Cell.kt", "fun cell(r: Row) = td { dataOnClick(\"go(\${r.span})\") }\n")
        val all = project()
        val failing = all.failures().map { Triple(it.name, it.issue.code, it.issue.severity) }
        assertEquals(
            listOf(
                Triple("Click.kt", IssueCode.KOTLIN_INTERPOLATION, Severity.ERROR),
                Triple("Link.kt", IssueCode.UNSAFE_INTERPOLATION, Severity.WARNING),
            ),
            failing,
        )
        assertTrue(all.any { it.name == "Cell.kt" && it.issue.severity == Severity.HINT }, all.toString())
    }
}
