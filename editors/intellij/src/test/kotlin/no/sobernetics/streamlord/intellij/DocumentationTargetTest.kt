package no.sobernetics.streamlord.intellij

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.injected.editor.DocumentWindow
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.psi.PsiDocumentManager
import no.sobernetics.streamlord.intellij.documentation.StreamlordDocumentationTarget
import no.sobernetics.streamlord.intellij.documentation.StreamlordDocumentationTargetProvider

/** Quick documentation as the platform asks for it: by a place in a file, and by an item of the completion list. */
class DocumentationTargetTest : StreamlordTestCase() {
    /** What the platform would show at [offset] of the open file, with Streamlord's own told from the rest. */
    private fun at(offset: Int): List<DocumentationTarget> {
        val provider = IdeDocumentationTargetProvider.getInstance(project)
        return inBackground { provider.documentationTargets(myFixture.editor, myFixture.file, offset) }
    }

    private fun of(item: LookupElement): List<DocumentationTarget> {
        val provider = IdeDocumentationTargetProvider.getInstance(project)
        return inBackground { provider.documentationTargets(myFixture.editor, myFixture.file, item) }
    }

    private fun List<DocumentationTarget>.streamlord() = filterIsInstance<StreamlordDocumentationTarget>()

    fun `test an attribute and an action in html are documented by Streamlord, in place of what html says of them`() {
        myFixture.configureByText("a.html", "<div data-on:click=\"@post('/x')\"></div>")
        val attribute = at(myFixture.file.text.indexOf("data-on") + 6)
        assertEquals(1, attribute.size)
        assertTrue(attribute.streamlord().single().html, "data-on" in attribute.streamlord().single().html)

        val action = at(myFixture.file.text.indexOf("@post") + 2)
        assertEquals(1, action.size)
        assertTrue(action.streamlord().single().html, "@post" in action.streamlord().single().html)
    }

    fun `test an action in a Kotlin string is documented, and a DSL call gets the attribute's beside its KDoc`() {
        myFixture.configureByText(
            "View.kt",
            "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\nfun DIV.f() { dataOnClick(\"@post('/x')\") }",
        )
        assertEquals(1, at(myFixture.file.text.indexOf("@post") + 2).streamlord().size)

        // As VS Code's hover does there: what the attribute does, and the KDoc of the call as well.
        val call = at(myFixture.file.text.indexOf("dataOnClick") + 3)
        assertEquals(1, call.streamlord().size)
        assertTrue(call.size > 1)
    }

    fun `test a call of the same name that is somebody else's is left to its KDoc`() {
        myFixture.addFileToProject("other/Text.kt", "package other\n/** Mine. */\nfun dataText(expression: String) = expression")
        myFixture.configureByText("View.kt", "import other.dataText\nfun f() { dataText(\"x\") }")
        val call = at(myFixture.file.text.indexOf("dataText(") + 3)
        assertEquals(emptyList<StreamlordDocumentationTarget>(), call.streamlord())
    }

    fun `test a word that is no Datastar is nobody's`() {
        myFixture.configureByText("b.html", "<div title=\"plain\"></div>")
        assertEquals(emptyList<StreamlordDocumentationTarget>(), at(myFixture.file.text.indexOf("plain") + 2).streamlord())
        myFixture.configureByText("C.java", "class C { String s = \"data-text\"; }")
        assertEquals(emptyList<StreamlordDocumentationTarget>(), at(myFixture.file.text.indexOf("data-text") + 6).streamlord())
    }

    // F1 or Ctrl+Q while the list is open.
    fun `test an option in the completion list is documented`() {
        myFixture.configureByText("j.html", "<div data-on:click=\"@get('/x', {<caret>})\"></div>")
        myFixture.completeBasic()
        val retry = of(myFixture.lookupElements!!.first { it.lookupString == "retry" })
        assertTrue(retry.streamlord().single().html, "<b>retry</b>" in retry.streamlord().single().html)
    }
}
