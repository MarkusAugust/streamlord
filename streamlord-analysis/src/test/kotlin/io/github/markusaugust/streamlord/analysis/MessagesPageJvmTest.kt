package io.github.markusaugust.streamlord.analysis

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The documentation page on the editor messages holds one entry for each [IssueCode], and none for a
 * code that does not exist. An entry is a `###` heading whose text is the code's id in backticks, which
 * is also the anchor each issue's link points at.
 */
class MessagesPageJvmTest {
    private val page = File("../docs/src/content/docs/messages.md").readLines()

    private val entries = page.mapNotNull { Regex("""^### `([^`]+)`\s*$""").matchEntire(it)?.groupValues?.get(1) }

    @Test
    fun `every code has an entry`() {
        val missing = IssueCode.entries.map { it.id }.filter { it !in entries }
        assertEquals(emptyList(), missing, "codes with no entry in docs/src/content/docs/messages.md")
    }

    @Test
    fun `no entry is for a code that does not exist`() {
        val extra = entries.filter { id -> IssueCode.entries.none { it.id == id } }
        assertEquals(emptyList(), extra, "entries for codes the analysis does not report")
    }

    /** The example of [code]'s entry: its wrong and its right line, each a whole Kotlin file with the core imported. */
    private fun example(code: String): Pair<String, String> {
        val from = page.indexOf("### `$code`")
        val block =
            page
                .drop(from)
                .dropWhile { !it.startsWith("```kotlin") }
                .drop(1)
                .takeWhile { it != "```" }
        val wrong = block.dropWhile { it != "// wrong" }.drop(1).takeWhile { it != "// right" }
        val right = block.dropWhile { it != "// right" }.drop(1)
        val imports = "import io.github.markusaugust.streamlord.core.domain.*\n"
        return imports + wrong.joinToString("\n") to imports + right.joinToString("\n")
    }

    private fun strictFailures(source: String) =
        Analyzer()
            .analyzeKotlin(source)
            .map { ProjectIssue("Page.kt", 1, 1, it) }
            .filter { it.failsStrict }
            .map { it.issue.code.id }

    @Test
    fun `the trusted-outside-text example fails a strict build as wrong, and passes as right`() {
        val (wrong, right) = example("trusted-outside-text")
        assertEquals(listOf("trusted-outside-text"), strictFailures(wrong), wrong)
        assertEquals(emptyList(), strictFailures(right), right)
    }

    @Test
    fun `the HTML examples of the policy and indicator entries give their code as wrong, and nothing as right`() {
        for (code in listOf("indicator-shared", "indicator-invalid-form", "invalid-nonce", "unneeded-unsafe-eval")) {
            val block =
                page
                    .drop(page.indexOf("### `$code`"))
                    .dropWhile { !it.startsWith("```html") }
                    .drop(1)
                    .takeWhile { it != "```" }
            val wrong =
                block
                    .dropWhile { it != "<!-- wrong -->" }
                    .drop(1)
                    .takeWhile { it != "<!-- right -->" }
                    .joinToString("\n")
            val right = block.dropWhile { it != "<!-- right -->" }.drop(1).joinToString("\n")
            assertEquals(listOf(code), Analyzer().analyzeHtml(wrong).map { it.code.id }, wrong)
            assertEquals(emptyList(), Analyzer().analyzeHtml(right).map { it.code.id }, right)
        }
    }

    @Test
    fun `the missing-nonce example gives its code as wrong, and nothing as right`() {
        val (wrong, right) = example("missing-nonce")
        assertEquals(listOf("missing-nonce"), Analyzer().analyzeKotlin(wrong).map { it.code.id }, wrong)
        assertEquals(emptyList(), Analyzer().analyzeKotlin(right).map { it.code.id }, right)
    }

    @Test
    fun `no code has two entries`() {
        assertEquals(
            emptyList(),
            entries
                .groupBy { it }
                .filterValues { it.size > 1 }
                .keys
                .toList(),
        )
    }
}
