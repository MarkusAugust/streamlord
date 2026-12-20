package no.sobernetics.streamlord.analysis

import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** `value-as-expression` in a project on disk, which only the JVM reads: it fails the check, and `@Suppress` silences it. */
class ValueAsExpressionJvmTest {
    private val analyzer = Analyzer()
    private val root = createTempDirectory("value-as-expression").toFile()

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private val head = "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n"

    @Test
    fun `the check fails on it, and an annotation of the inspection that shows it silences it`() {
        val page = root.resolve("src/Page.kt").apply { parentFile.mkdirs() }
        page.writeText(head + "fun FlowContent.f(userName: String) = span { dataText(userName) }\n")
        val failing = analyzer.analyzeProject(root).failures().map { it.issue.code }
        assertEquals(listOf(IssueCode.VALUE_AS_EXPRESSION), failing)
        assertFailsWith<AssertionError> { analyzer.checkProject(root) }
        page.writeText(
            head + "@Suppress(\"KotlinInterpolationInspection\")\nfun FlowContent.f(userName: String) = span { dataText(userName) }\n",
        )
        analyzer.checkProject(root)
    }
}
