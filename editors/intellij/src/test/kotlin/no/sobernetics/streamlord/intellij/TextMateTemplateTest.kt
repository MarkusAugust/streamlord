package no.sobernetics.streamlord.intellij

import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.psi.PsiElement
import no.sobernetics.streamlord.intellij.documentation.StreamlordDocumentationTarget

/**
 * A template IntelliJ reads with a bundled TextMate grammar, where no plugin of the engine's is installed: Twig, PHP and
 * Blade, Razor, ERB, Handlebars and EJS in IntelliJ IDEA. Its tree is a TextMate file, which holds no plain
 * text, and hover, completion and go to declaration work there as in a template read as plain text.
 */
class TextMateTemplateTest : StreamlordTestCase() {
    private val names =
        listOf("twig.twig", "page.html.twig", "razor.cshtml", "php.php", "blade.blade.php", "erb.html.erb", "page.hbs", "ejs.ejs")

    private fun documented(offset: Int): List<String> {
        val provider = IdeDocumentationTargetProvider.getInstance(project)
        return inBackground {
            provider.documentationTargets(myFixture.editor, myFixture.file, offset).filterIsInstance<StreamlordDocumentationTarget>()
        }.map { it.html }
    }

    fun `test each is read with a TextMate grammar`() {
        for (name in names) {
            myFixture.configureByText(name, "<p></p>")
            assertEquals(name, "textmate", myFixture.file.language.id)
        }
    }

    fun `test an attribute and an action are documented`() {
        for (name in names) {
            myFixture.configureByText(name, "<button data-on:click=\"@get('/rides')\"></button>")
            val attribute = documented(myFixture.file.text.indexOf("data-on") + 6)
            assertTrue("$name: $attribute", attribute.singleOrNull()?.contains("data-on") == true)
            val action = documented(myFixture.file.text.indexOf("@get") + 2)
            assertTrue("$name: $action", action.singleOrNull()?.contains("@get") == true)
        }
    }

    // Razor writes an @ of the page's as @@.
    fun `test an action Razor writes with two at signs is documented`() {
        myFixture.configureByText("razor2.cshtml", "<button data-on:click=\"@@post('/ride')\"></button>")
        val action = documented(myFixture.file.text.indexOf("@@post") + 3)
        assertTrue(action.toString(), action.singleOrNull()?.contains("@post") == true)
    }

    fun `test go to declaration from a signal read`() {
        for ((i, name) in names.withIndex()) {
            // A signal of each file's own, as each file stays in the project.
            myFixture.configureByText(name, "<div data-signals=\"{sig$i: 0}\"></div>\n<p data-text=\"\$si<caret>g$i\"></p>\n")
            val found = GotoDeclarationAction.findAllTargetElements(project, myFixture.editor, myFixture.caretOffset)
            val text = { e: PsiElement -> e.containingFile.text.substring(e.textRange.startOffset, e.textRange.endOffset) }
            assertEquals(name, listOf(name to "sig$i"), found.map { it.containingFile.name to text(it) })
        }
    }

    fun `test an attribute is completed`() {
        for ((i, name) in names.withIndex()) {
            myFixture.configureByText("c$i-$name", "<div data-<caret>")
            val items = myFixture.completeBasic()?.map { it.lookupString }
            assertTrue("$name: $items", "data-on" in items.orEmpty())
        }
    }
}
