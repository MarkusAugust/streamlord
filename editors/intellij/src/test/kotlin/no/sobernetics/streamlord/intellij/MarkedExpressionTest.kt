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

    fun `test a value reaches a marked one by each way Kotlin has`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject(
            "kit/Ways.kt",
            "package kit\nimport no.sobernetics.streamlord.html.*\n" +
                "class Panel { @DatastarExpression var busy: String = signal(\"p\") }\n" +
                "interface Busy { @DatastarExpression val shows: String }\ninterface Busier : Busy\n" +
                "class Shows(override val shows: String) : Busier\ntypealias Shown = Shows\n" +
                "data class Row(val title: String, @DatastarExpression val click: String)\n" +
                "class Chain { infix fun then(@DatastarExpression e: String) = this }\n" +
                "fun interface Gives { @DatastarExpression fun give(): String }\n",
        )
        val ways =
            listOf(
                "fun a(p: Panel, q1: String) { p.busy = q1 }",
                "fun b(q2: String) = Shows(q2)",
                "fun c(q3: String) = Shown(q3)",
                "fun d(r: Row, q4: String) = r.copy(title = q4, click = q4)",
                "fun e(c: Chain, q5: String) = c then q5",
                "fun f(q6: String) = Gives { q6 }",
                "fun g(l: List<String>, r: Row) = l.map(::Shows)",
            )
        myFixture.configureByText("Ways.kt", "import kit.*\n" + ways.joinToString("\n"))
        assertEquals(listOf("q1", "q2", "q3", "q4", "q5", "q6", "::Shows"), flagged())
    }
}
