package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A project with Datastar's official Kotlin SDK and nothing of Streamlord: what is said is what helps there, and the markup handed to
 * the SDK is judged by what the client does with it.
 */
class OfficialSdkTest {
    private val analyzer = Analyzer()

    private val sdk = "package app\nimport dev.datastar.kotlin.sdk.*\nimport dev.datastar.kotlin.sdk.blocking.ServerSentEventGenerator\n"

    private fun patch(call: String) = "${sdk}fun f(sse: ServerSentEventGenerator, q: String) { sse.$call }\n"

    private fun found(vararg files: Pair<String, String>) = analyzer.analyzeProject(MemoryTree(files.toMap())).map { it.issue }

    private val view = "package app\nfun view(q: String) = \"<p title='\$q'>x</p>\"\n"

    @Test
    fun `no advice names what the project does not have, in any of its files`() {
        val issues = found("kotlin/View.kt" to view, "kotlin/Sse.kt" to patch("patchElements(\"<p id='a'>\$q</p>\")"))
        assertEquals(2, issues.size)
        for (issue in issues) {
            assertTrue("kotlinx.html" in issue.message && "interpolate" !in issue.message, issue.message)
            assertEquals(emptyList(), issue.fixes.filter { "interpolate" in it.title })
        }
    }

    @Test
    fun `one file that uses Streamlord says the project has it, and so does a project without the SDK`() {
        val page = "kotlin/View.kt" to view
        val official = "kotlin/Sse.kt" to patch("patchElements(\"<p id='a'>x</p>\")")
        val ours = "kotlin/Ours.kt" to "package app\nimport io.github.markusaugust.streamlord.core.domain.interpolate\n"
        for (files in listOf(arrayOf(page, official, ours), arrayOf(page))) {
            assertTrue("interpolate { }" in found(*files).single().message)
        }
    }

    @Test
    fun `what the project has follows the files as they change`() {
        val index = ProjectIndex()
        assertEquals(false, index.withoutStreamlord())
        assertTrue(index.put("a.kt", patch("patchSignals(\"{}\")"), SourceLanguage.KOTLIN))
        assertEquals(true, index.withoutStreamlord())
        assertTrue(index.put("b.kt", "import io.github.markusaugust.streamlord.core.domain.Html\n", SourceLanguage.KOTLIN))
        assertEquals(false, index.withoutStreamlord())
        assertTrue(index.remove("b.kt"))
        assertEquals(true, index.withoutStreamlord())
    }

    @Test
    fun `markup the client would pass over or close wrongly is told of, whoever sends it`() {
        val sources =
            mapOf(
                "patchElements(\"<p>No id</p>\")" to listOf(IssueCode.MISSING_ID),
                "patchElements(\"<p id='a'>x</p>\")" to emptyList(),
                "patchElements(\"<li>x</li>\", PatchElementsOptions(selector = \"#a\", mode = ElementPatchMode.Append))" to emptyList(),
                "patchElements(\"<li>x</li>\", options)" to emptyList(),
                "patchElements(\"3 new\")" to listOf(IssueCode.TOP_LEVEL_TEXT),
                "patchElements(\"3 new\", PatchElementsOptions(selector = \"#a\", mode = ElementPatchMode.Inner))" to emptyList(),
                "patchElements(\"<div id='a'><b>x</div>\")" to listOf(IssueCode.UNCLOSED),
            )
        // As VS Code reads the file, and as a host that resolves the call does, with Streamlord on the class path and without.
        val hosts = listOf(Modules.FROM_IMPORTS, Modules.known(core = false, htmlDsl = false), Modules.known(core = true, htmlDsl = false))
        for ((call, codes) in sources) {
            for (modules in hosts) {
                val source = Source(patch(call), SourceLanguage.KOTLIN, modules = modules)
                assertEquals(codes, analyzer.analyzeKotlin(source).map { it.code }, call)
            }
            assertEquals(codes, found("kotlin/Sse.kt" to patch(call)).map { it.code }, call)
        }
    }

    @Test
    fun `a patchElements of somebody else's in a file without the SDK is none`() {
        val source = Source("fun f(m: Mail) = m.patchElements(\"<p>Hi</p>\")\n", SourceLanguage.KOTLIN, foreign = { _, _ -> true })
        assertEquals(emptyList(), analyzer.analyzeKotlin(source).map { it.code })
    }

    @Test
    fun `a file that uses the SDK without importing it is judged as one that does`() {
        val sse = "kotlin/Sse.kt" to patch("patchElements(\"<p id='a'>x</p>\")")
        val page = "package app\nfun h() = stream { patchElements(\"<p>No id</p></b>\") }\n"
        assertEquals(listOf(IssueCode.MISSING_ID, IssueCode.STRAY_CLOSE), found(sse, "kotlin/Page.kt" to page).map { it.code })
    }

    @Test
    fun `a patchElements of the project's own is none of the SDK's`() {
        val own = "fun ServerSentEventGenerator.patchElements(at: String, html: String) = 1\nfun g(sse: ServerSentEventGenerator) = "
        assertEquals(emptyList(), found("kotlin/Own.kt" to sdk + own + "sse.patchElements(\"#list\", \"<li>x</li>\")\n").map { it.code })
        // In another file only a host that resolves the call can tell.
        val source =
            Source(
                patch(
                    "feed.patchElements(\"<li>x</li>\")",
                ),
                SourceLanguage.KOTLIN,
                modules = Modules.known(core = false, htmlDsl = false),
                foreign = {
                    _,
                    _,
                    ->
                    true
                },
            )
        assertEquals(emptyList(), analyzer.analyzeKotlin(source).map { it.code })
    }

    @Test
    fun `Streamlord's own patch of text into a selector is as right as the SDK's`() {
        fun codes(call: String) =
            analyzer
                .analyzeKotlin(
                    "import io.github.markusaugust.streamlord.core.domain.*\nsuspend fun DatastarStream.f() = $call\n",
                ).map { it.code }
        assertEquals(emptyList(), codes("patchElements(\"3 new\", selector = \"#count\", mode = ElementPatchMode.INNER)"))
        assertEquals(listOf(IssueCode.TOP_LEVEL_TEXT), codes("patchElements(\"3 new\")"))
    }
}
