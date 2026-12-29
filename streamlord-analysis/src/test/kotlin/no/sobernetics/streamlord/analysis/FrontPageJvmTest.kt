package no.sobernetics.streamlord.analysis

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** The front page draws an editor with the analysis's message on its broken example, written there by hand. */
class FrontPageJvmTest {
    @Test
    fun `the front page quotes the message its broken example gets`() {
        val broken =
            File("../docs/src/samples/front-page.md")
                .readText()
                .substringAfter("name=broken\n")
                .substringBefore("\n```")
        val message = Analyzer().analyzeKotlin(broken).single().message
        assertTrue("'$message'" in File("../docs/src/pages/index.astro").readText(), message)
    }
}
