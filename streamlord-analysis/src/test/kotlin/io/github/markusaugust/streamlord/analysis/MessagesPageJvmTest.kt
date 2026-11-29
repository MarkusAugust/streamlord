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
