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
}
