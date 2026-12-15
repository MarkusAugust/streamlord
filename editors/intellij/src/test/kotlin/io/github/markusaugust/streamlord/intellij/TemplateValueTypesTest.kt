package io.github.markusaugust.streamlord.intellij

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInsight.intention.HighPriorityAction
import com.intellij.codeInspection.ex.QuickFixWrapper
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.psi.PsiDocumentManager
import io.github.markusaugust.streamlord.analysis.IssueCode
import io.github.markusaugust.streamlord.core.json.JsonArray
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.intellij.analysis.StreamlordAnalysis
import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection
import io.github.markusaugust.streamlord.intellij.inspections.ReplaceTextFix
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/** What the Kotlin plugin's types decide of a Kotlin value in a Datastar expression, beyond the text alone. */
class TemplateValueTypesTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(KotlinInterpolationInspection())
    }

    fun `test a number from an elvis and a constant from another file`() {
        myFixture.addFileToProject("Limits.kt", "package limits\nconst val MAX = \"10\"")
        myFixture.configureByText(
            "Page.kt",
            """
            import io.github.markusaugust.streamlord.html.dataOnClick
            import kotlinx.html.*
            import limits.MAX
            fun FlowContent.card(n: Int?, s: String) {
                val total = n ?: 0
                button { dataOnClick("go(${'$'}{total}, '${'$'}{MAX}', ${'$'}{s.length})") }
            }
            """.trimIndent(),
        )
        val seen =
            myFixture
                .doHighlighting()
                .filter { it.inspectionToolId == "KotlinInterpolationInspection" }
                .map { "${it.text} ${severity(it.severity)}" }
        assertEquals(emptyList<String>(), seen)
    }

    fun `test a level set in the profile lowers the errors and leaves the warnings alone`() {
        fun shown(name: String): List<String> {
            // A fresh file each time: the daemon keeps the highlights of an unchanged document.
            myFixture.configureByText(name, SEVERITY_PAGE)
            return myFixture
                .doHighlighting()
                .filter { it.inspectionToolId == "KotlinInterpolationInspection" }
                .sortedBy { it.startOffset }
                .map { "${it.text} ${severity(it.severity)}" }
        }
        val own = shown("Own.kt")
        assertEquals(listOf("\$count error", "\$name warning"), own)
        val key = HighlightDisplayKey.find("KotlinInterpolationInspection")!!
        val profile = InspectionProjectProfileManager.getInstance(project).currentProfile
        try {
            profile.setErrorLevel(key, HighlightDisplayLevel.WARNING, project)
            assertEquals(listOf("\$count warning", "\$name warning"), shown("Warning.kt"))
            profile.setErrorLevel(key, HighlightDisplayLevel.WEAK_WARNING, project)
            assertEquals(listOf("\$count hint", "\$name hint"), shown("Weak.kt"))
        } finally {
            profile.setErrorLevel(key, HighlightDisplayLevel.ERROR, project)
        }
    }

    fun `test an edit in another file that changes a type judges the file again`() {
        myFixture.addFileToProject("Values.kt", "package values\nfun v(): Int = 1")
        val file =
            myFixture.configureByText(
                "Page.kt",
                "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\nimport values.v\n" +
                    "fun FlowContent.page() = p { dataOnClick(\"go(\${v()})\") }",
            ) as KtFile
        val analysis = StreamlordAnalysis.getInstance(project)
        val number = inBackground { analysis.kotlinIssues(file) }.flatMap { it.issues }
        assertEquals(emptyList<IssueCode>(), number.map { it.code })
        val values = myFixture.findFileInTempDir("Values.kt")
        WriteCommandAction.runWriteCommandAction(project) {
            val document = FileDocumentManager.getInstance().getDocument(values)!!
            document.setText("package values\nfun v(): String = \"\"")
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
        val string = inBackground { analysis.kotlinIssues(file) }.flatMap { it.issues }
        assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION), string.map { it.code })
    }

    fun `test an edit in another file types the placeholders again but does not run the analysis again`() {
        val text =
            buildString {
                append("package big\nimport io.github.markusaugust.streamlord.html.dataOnClick\nimport kotlinx.html.*\n")
                for (i in 0 until 2000) append("fun FlowContent.card$i(name: String, n: Int) = p { dataOnClick(\"go(\$n, '\$name')\") }\n")
            }
        val file = myFixture.configureByText("Big.kt", text) as KtFile
        val analysis = StreamlordAnalysis.getInstance(project)
        val first = measure { analysis.kotlinIssues(file) }
        assertTrue(first.second.isNotEmpty())
        myFixture.addFileToProject("Other.kt", "package other\nval x = 1")
        val again = measure { analysis.kotlinIssues(file) }
        assertSame("the analysis and the filter are kept", first.second, again.second)
        println("2000 DSL functions: first ${first.first} ms, after an edit elsewhere ${again.first} ms")
    }

    private fun <T> measure(block: () -> T): Pair<Long, T> {
        val start = System.nanoTime()
        val value = inBackground(block)
        return (System.nanoTime() - start) / 1_000_000 to value
    }

    private fun severity(s: HighlightSeverity): String =
        when (s) {
            HighlightSeverity.ERROR -> "error"
            HighlightSeverity.WARNING -> "warning"
            HighlightSeverity.WEAK_WARNING -> "hint"
            else -> s.name
        }

    private companion object {
        val SEVERITY_PAGE =
            """
            import io.github.markusaugust.streamlord.html.dataOnClick
            import kotlinx.html.*
            fun FlowContent.card(count: Int, name: String) = button { dataOnClick("¤count++; go('¤name')") }
            """.trimIndent().replace('¤', '$')
    }
}
