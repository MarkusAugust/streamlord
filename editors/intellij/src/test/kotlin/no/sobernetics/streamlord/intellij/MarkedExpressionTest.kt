package no.sobernetics.streamlord.intellij

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LightProjectDescriptor
import no.sobernetics.streamlord.intellij.inspections.KotlinInterpolationInspection

/** `@DatastarExpression` in another file: its helpers are expressions, and what they are given is judged where it is given. */
class MarkedExpressionTest : StreamlordTestCase() {
    private val kit =
        "package kit\nimport no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
            "class Widget(private val id: String) {\n    @DatastarExpression\n    val busy = signal(\"loading_\" + id)\n" +
            "    @DatastarExpression\n" +
            "    fun load(@DatastarExpression vararg updates: String): String = statements(*updates, get(\"/x\"))\n}\n" +
            "fun FlowContent.runOnce(@DatastarExpression expression: String) { div { dataInit(expression) } }\n"

    private fun flagged(): List<String> =
        myFixture
            .doHighlighting()
            .filter { it.inspectionToolId == "KotlinInterpolationInspection" }
            .sortedBy { it.startOffset }
            .map { it.text }

    override fun getProjectDescriptor(): LightProjectDescriptor = CompiledKitProject

    fun `test a marked helper of a library is an expression, and what it is given is judged`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        val imports = "import no.sobernetics.streamlord.intellij.kit.*\nimport no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n"
        myFixture.configureByText(
            "Page.kt",
            imports + "fun FlowContent.page(t: CompiledTable, a: String, b: String, c: String) {\n    div { dataShow(t.busy) }\n" +
                "    button { dataOnClick(t.load()) }\n    div { dataShow(t.shown) }\n    div { dataShow(t.plain) }\n" +
                "    runCompiled(a, t.load())\n    runCompiled(\"\", b)\n    CompiledTable(c)\n}\n",
        )
        assertEquals(listOf("t.plain", "b", "c"), flagged())
        // Under a name of the file's own.
        myFixture.configureByText(
            "Renamed.kt",
            "import no.sobernetics.streamlord.intellij.kit.runCompiled as once\n" + imports +
                "fun FlowContent.page(q: String) = once(\"\", q)\n",
        )
        assertEquals(listOf("q"), flagged())
    }

    fun `test a marked helper of another file is an expression, until its mark is gone`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        val library = myFixture.addFileToProject("kit/Widget.kt", kit)
        myFixture.configureByText(
            "Page.kt",
            "import kit.*\nimport no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
                "fun FlowContent.page(w: Widget, name: String) {\n    div { dataShow(w.busy) }\n    button { dataOnClick(w.load()) }\n" +
                "    runOnce(w.load())\n    runOnce(name)\n    span { dataText(name) }\n}\n",
        )
        assertEquals(listOf("name", "name"), flagged())
        WriteCommandAction.runWriteCommandAction(project) {
            val document = PsiDocumentManager.getInstance(project).getDocument(library)!!
            document.setText(kit.replace("    @DatastarExpression\n    val", "    val"))
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
        assertEquals(listOf("w.busy", "name", "name"), flagged())
    }
}
