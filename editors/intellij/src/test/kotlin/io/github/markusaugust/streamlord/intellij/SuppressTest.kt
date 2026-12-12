package io.github.markusaugust.streamlord.intellij

import io.github.markusaugust.streamlord.intellij.inspections.DatastarExpressionInspection
import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection
import io.github.markusaugust.streamlord.intellij.inspections.UnknownSignalInspection

/** A message somebody has judged and found fine is silenced where it stands, as IntelliJ's own are (#442). */
class SuppressTest : StreamlordTestCase() {
    private fun shown(): List<String> =
        myFixture
            .doHighlighting()
            .filter { it.inspectionToolId == "KotlinInterpolationInspection" || it.inspectionToolId == "DatastarExpressionInspection" }
            .sortedBy { it.startOffset }
            .map { it.text }

    fun `test an annotation silences the messages of the declaration or the statement it stands on`() {
        myFixture.enableInspections(KotlinInterpolationInspection(), DatastarExpressionInspection())
        val suppress = "@Suppress(\"KotlinInterpolationInspection\")"
        myFixture.configureByText(
            "Page.kt",
            """
            import io.github.markusaugust.streamlord.html.*
            import kotlinx.html.*
            fun FlowContent.a(q: String) = span { dataOnClick("go('${'$'}q')") }
            $suppress
            fun FlowContent.b(q: String) = span { dataOnClick("go('${'$'}q')") }
            $suppress
            class C(val q: String) { fun FlowContent.c() = span { dataOnClick("go('${'$'}q')") } }
            fun FlowContent.d(q: String) {
                $suppress
                span { dataOnClick("go('${'$'}q')") }
                span { dataOnClick("go(1, '${'$'}q')") }
            }
            $suppress
            fun FlowContent.e() = span { dataText("1 +") }
            """.trimIndent(),
        )
        assertEquals(listOf("${'$'}q", "${'$'}q", "\""), shown())
    }

    fun `test a comment silences the message of the tag after it`() {
        myFixture.enableInspections(DatastarExpressionInspection())
        myFixture.configureByText(
            "page.html",
            "<b data-text='1 +'></b>\n<!--suppress DatastarExpressionInspection -->\n<i data-text='2 +'></i>\n",
        )
        assertEquals(1, shown().size)
    }

    fun `test a template's own variable is none of Datastar's, and a message in its HTML is silenced`() {
        myFixture.enableInspections(UnknownSignalInspection(), DatastarExpressionInspection())
        myFixture.configureByText("own.html.vm", "<b data-text='${'$'}y'></b>\n<b data-text='${'$'}z + 1'></b>\n")
        assertEquals(
            setOf("VTL", "HTML"),
            myFixture.file.viewProvider.languages
                .mapTo(HashSet()) { it.id },
        )
        assertEquals(emptyList<String>(), myFixture.doHighlighting().mapNotNull { it.description }.filter { "defines the signal" in it })
        myFixture.configureByText(
            "page.html.vm",
            "<b data-text='1 +'></b>\n<!--suppress DatastarExpressionInspection -->\n<i data-text='2 +'></i>\n",
        )
        assertEquals(1, shown().size)
    }
}
