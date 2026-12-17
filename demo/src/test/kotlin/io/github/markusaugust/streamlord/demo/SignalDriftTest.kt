// The drift between signal classes and pages is read as the editors read it, which the analysis keeps for its own modules.
@file:OptIn(InternalStreamlordApi::class)

package io.github.markusaugust.streamlord.demo

import io.github.markusaugust.streamlord.analysis.SignalFacts
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.analysis.SourceLanguage
import io.github.markusaugust.streamlord.analysis.collectSignalFacts
import io.github.markusaugust.streamlord.analysis.signalDrift
import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The signals this service reads, against the signals the documentation's pages declare.
 *
 * It is the one check here that spans the two halves of the application. The pages are Astro and
 * the handlers are Kotlin, so a signal renamed in one and not the other compiles, deploys, and
 * then quietly hands the handler a default on every request. Nothing else in this build would
 * notice.
 */
class SignalDriftTest {
    private val kotlinSources = listOf("src/main/kotlin")

    // The generated folder holds the Run panels, which :docs-samples writes and the pages include.
    private val markupSources =
        listOf("../docs/src/pages", "../docs/src/content/docs", "../docs/src/components", "../docs/src/generated")

    private fun corpus(): Map<String, SignalFacts> {
        val facts = LinkedHashMap<String, SignalFacts>()
        for (dir in kotlinSources) {
            File(dir).walkTopDown().filter { it.extension == "kt" }.forEach {
                facts[it.path] = collectSignalFacts(Source(it.readText(), SourceLanguage.KOTLIN))
            }
        }
        for (dir in markupSources) {
            File(dir).walkTopDown().filter { it.extension in setOf("astro", "md", "html") }.forEach {
                facts[it.path] = collectSignalFacts(Source(it.readText(), SourceLanguage.HTML))
            }
        }
        return facts
    }

    @Test
    fun `every signal this service reads is declared by a page`() {
        val report = signalDrift(corpus())

        // An empty result means nothing only if the check had something to judge.
        assertTrue(report.read.isNotEmpty(), "no signal reads were recognised at all")
        assertEquals(emptyMap(), report.issues, "a signal is read here that no page declares")
    }

    /** The check is only worth running if it would fail, so this proves it would. */
    @Test
    fun `a signal renamed here and not on the pages is caught`() {
        val facts = LinkedHashMap(corpus())
        val main = File("src/main/kotlin/io/github/markusaugust/streamlord/demo/Main.kt")
        facts[main.path] =
            collectSignalFacts(
                Source(main.readText().replace("val query: String = \"\"", "val querry: String = \"\""), SourceLanguage.KOTLIN),
            )

        val issues = signalDrift(facts).issues.values.flatten()

        assertEquals(1, issues.size, issues.toString())
        assertTrue(issues[0].message.contains("SearchSignals.querry"), issues[0].message)
    }
}
