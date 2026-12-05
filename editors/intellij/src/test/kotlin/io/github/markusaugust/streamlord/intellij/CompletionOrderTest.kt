package io.github.markusaugust.streamlord.intellij

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil

class CompletionOrderTest : StreamlordTestCase() {
    fun `test only signals are offered after a dollar in a dsl expression`() {
        myFixture.addFileToProject("Other.kt", "fun g() { dataSignals(\"busy\" to 0, \"a\" to 1, \"END\" to 2); val alpha = 1 }")
        myFixture.configureByText("Feed.kt", "fun f() { val local = 1; dataSignals(\"count\" to 0); dataOnClick(\"\$<caret>\") }")
        val items = myFixture.completeBasic()!!
        val rendered =
            items.map { e ->
                LookupElementPresentation().also { e.renderElement(it) }.let { "${e.lookupString}|${it.itemText}|${it.typeText}" }
            }
        println("ITEMS: $rendered")
        assertEquals(listOf("\$count", "\$END", "\$a", "\$busy"), items.map { it.lookupString })
    }

    /** What [open] and [close] make of `data-on:cli` in a Kotlin string, with the first item taken. */
    private fun taken(
        open: String,
        close: String,
    ): String {
        myFixture.configureByText("Page.kt", "fun f() = $open<button data-on:cli<caret>$close")
        assertEquals(listOf("click", "auxclick", "dblclick"), myFixture.completeBasic()!!.map { it.lookupString }.take(3))
        myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
        return InjectedLanguageEditorUtil.getTopLevelEditor(myFixture.editor).document.text
    }

    fun `test an event that starts with the letters comes first, and its quotes are escaped in a string`() {
        assertEquals("fun f() = \"<button data-on:click=\\\"\\\"\"", taken("\"", "\""))
    }

    fun `test an event in a raw string has bare quotes`() {
        assertEquals("fun f() = \"\"\"<button data-on:click=\"\"\"\"\"", taken("\"\"\"", "\"\"\""))
    }

    fun `test the list is sorted again for each letter typed`() {
        myFixture.configureByText("page.html", "<button data-on:<caret>")
        myFixture.completeBasic()
        myFixture.type("cli")
        assertEquals("click", myFixture.lookupElementStrings!!.first())
    }
}
