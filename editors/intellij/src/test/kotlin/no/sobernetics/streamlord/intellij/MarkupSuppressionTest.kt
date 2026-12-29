package no.sobernetics.streamlord.intellij

import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.intellij.inspections.DatastarAttributeInspection
import no.sobernetics.streamlord.intellij.inspections.DatastarExpressionInspection
import no.sobernetics.streamlord.intellij.inspections.DatastarKeyCaseInspection
import no.sobernetics.streamlord.intellij.inspections.KotlinInterpolationInspection
import no.sobernetics.streamlord.intellij.inspections.StreamlordMarkupInspection
import java.io.File

/**
 * The cases of `corpus/markup-suppression.json`, which the analysis and VS Code judge as the check does: in an HTML file the
 * platform's own reading of `<!--suppress ... -->` silences them, and in a template IntelliJ reads as text the analysis's,
 * and both leave what the case says.
 */
class MarkupSuppressionTest : StreamlordTestCase() {
    private val cases = File(System.getProperty("streamlord.repo"), "editors/vscode/test/fixtures/corpus/markup-suppression.json")

    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(
            KotlinInterpolationInspection(),
            DatastarExpressionInspection(),
            DatastarAttributeInspection(),
            DatastarKeyCaseInspection(),
            StreamlordMarkupInspection(),
        )
    }

    /** What the editor shows of [text] in a file named [name]: each problem's code, from its link, and its range. */
    private fun shown(
        name: String,
        text: String,
    ): List<String> {
        myFixture.configureByText(name, text)
        return myFixture
            .doHighlighting()
            .mapNotNull { h ->
                h.description
                    ?.substringAfterLast(
                        "/messages/#",
                        "",
                    )?.takeIf { it.isNotEmpty() }
                    ?.let { "$it ${h.startOffset}-${h.endOffset}" }
            }.sorted()
    }

    fun `test an HTML file and a template read as text leave what each case says`() {
        val failed = ArrayList<String>()
        for ((k, case) in JsonParser
            .parseObject(cases.readText())
            .array("cases")!!
            .objects()
            .withIndex()) {
            val text = case.string("source")!!
            val wanted =
                case
                    .array("issues")!!
                    .objects()
                    .map { "${it.string("code")} ${it.int("start")}-${it.int("end")}" }
                    .sorted()
            for (name in listOf("case$k.html", "case$k.peb")) {
                val shown = shown(name, text)
                if (shown != wanted) failed += "$name, ${case.string("name")}: expected $wanted but was $shown"
            }
        }
        assertEquals(emptyList<String>(), failed)
    }
}
