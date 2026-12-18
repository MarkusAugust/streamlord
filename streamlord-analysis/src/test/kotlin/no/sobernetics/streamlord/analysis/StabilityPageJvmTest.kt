package no.sobernetics.streamlord.analysis

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The page on what 1.0 promises lists, for each `@Suppress` name, the codes it silences. Outside IntelliJ
 * that table is the only place a reader learns it, so it is held to [topicOf].
 */
class StabilityPageJvmTest {
    private val rows =
        File("../docs/src/content/docs/stability.md")
            .readLines()
            .mapNotNull { Regex("""^\| `(\w+Inspection)` \| (`.+`) \|$""").matchEntire(it) }
            .associate { row -> row.groupValues[1] to Regex("`([a-z-]+)`").findAll(row.groupValues[2]).map { it.groupValues[1] }.toList() }

    @Test
    fun `each suppress name lists the codes it silences, and every code is listed once`() {
        val expected =
            Topic.entries.associate { topic ->
                topic.inspection to IssueCode.entries.filter { topicOf(it) == topic }.map { it.id }
            }
        assertEquals(expected, rows, "the @Suppress table in docs/src/content/docs/stability.md")
    }
}
