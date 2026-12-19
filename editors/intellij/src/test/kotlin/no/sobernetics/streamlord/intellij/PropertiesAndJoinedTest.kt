package no.sobernetics.streamlord.intellij

import no.sobernetics.streamlord.intellij.highlighting.DatastarColors
import no.sobernetics.streamlord.intellij.inspections.DatastarAttributeInspection
import no.sobernetics.streamlord.intellij.inspections.DatastarExpressionInspection
import no.sobernetics.streamlord.intellij.inspections.KotlinInterpolationInspection
import no.sobernetics.streamlord.intellij.inspections.UnknownSignalInspection

/**
 * A signal named by a Kotlin property, `dataBind(QuestForm::title)`, and an expression joined from
 * literals with `+`, in IntelliJ: the same verdicts the analysis gives the build check, drawn where
 * they stand, with completion and colour in every literal of a joined expression.
 */
class PropertiesAndJoinedTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(
            KotlinInterpolationInspection(),
            DatastarExpressionInspection(),
            DatastarAttributeInspection(),
            UnknownSignalInspection(),
        )
    }

    private fun described(part: String) = myFixture.doHighlighting().filter { it.description?.contains(part) == true }.map { it.text }

    fun `test a slip in a later literal of a joined attribute value is drawn where it stands`() {
        myFixture.configureByText(
            "Page.kt",
            "import kotlinx.html.*\nfun FlowContent.f() { div {\n" +
                "    attributes[\"data-on:click\"] =\n" +
                "        \"evt.preventDefault() && \" +\n" +
                "        \"@pots('/quests')\"\n" +
                "} }",
        )
        val found = described("pots")
        assertTrue(found.toString(), found.isNotEmpty() && found.all { "pots" in it })
    }

    fun `test the dollar trap in a later literal of a joined attribute value is an error`() {
        myFixture.configureByText(
            "Page.kt",
            "import kotlinx.html.*\nfun FlowContent.f() { button { attributes[\"data-on:click\"] = \"evt.preventDefault(); \" + \"\$count++\" } }",
        )
        assertEquals(listOf("\$count"), described("Kotlin interpolates"))
    }

    fun `test a joined expression that is right draws no problem`() {
        myFixture.configureByText(
            "Page.kt",
            "import kotlinx.html.*\nfun FORM.f() {\n" +
                "    attributes[\"data-on:datastar-fetch\"] =\n" +
                "        \"evt.detail.el === el && ['error', 'retries-failed'].includes(evt.detail.type) && \" +\n" +
                "        \"!el.querySelector('[aria-invalid=true]') && \" +\n" +
                "        \"(document.getElementById('order-errors').hidden = true)\"\n" +
                "}",
        )
        val problems =
            myFixture.doHighlighting().filter {
                it.description?.contains("streamlord.sobernetics.no") == true
            }
        assertEquals(emptyList<String>(), problems.map { "${it.text}: ${it.description}" })
    }

    fun `test completion in a later literal of a joined call offers actions`() {
        myFixture.configureByText("Feed.kt", "fun f() { dataOnClick(\"\\\$busy = true; \" + \"@<caret>\") }")
        val items = myFixture.completeBasic()!!.map { it.lookupString }
        assertTrue(items.toString(), "@post" in items && "@get" in items)
    }

    fun `test each literal of a joined expression is coloured`() {
        myFixture.configureByText(
            "Page.kt",
            "import kotlinx.html.*\nfun FlowContent.f() { div { attributes[\"data-on:click\"] = \"\\\$open && \" +\n        \"@post('/quests')\" } }",
        )
        val painted =
            myFixture
                .doHighlighting()
                .filter { it.forcedTextAttributesKey?.externalName?.startsWith("STREAMLORD_") == true }
                .map { it.text to it.forcedTextAttributesKey }
        assertTrue(painted.toString(), "@post" to DatastarColors.ACTION_BACKEND in painted)
        assertTrue(painted.toString(), painted.any { it.second == DatastarColors.SIGNAL && it.first.endsWith("open") })
    }

    fun `test a page that binds a property declares the signal for a template`() {
        myFixture.addFileToProject(
            "QuestForm.kt",
            "data class Address(val city: String = \"\")\ndata class QuestForm(val title: String = \"\", val address: Address = Address())",
        )
        myFixture.addFileToProject(
            "Page.kt",
            "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
                "fun FlowContent.f() { input { dataBind(QuestForm::title) }; input { dataBind(QuestForm::address then Address::city) } }",
        )
        myFixture.configureByText("quest.html", "<p data-text=\"\$title + \$address.city + \$titel\"></p>")
        assertEquals(listOf("\$titel"), described("defines the signal"))
    }

    fun `test a helper given a property inside a template is no value from outside`() {
        myFixture.configureByText(
            "Page.kt",
            "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
                "data class QuestForm(val count: Int = 0)\n" +
                "fun FlowContent.f() { span { dataText(\"\${signal(QuestForm::count)} * 2\") } }",
        )
        val problems =
            myFixture.doHighlighting().filter {
                it.description?.contains("streamlord.sobernetics.no") == true
            }
        assertEquals(emptyList<String>(), problems.map { "${it.text}: ${it.description}" })
    }

    fun `test a property its codec renames is an error where the DSL names it`() {
        myFixture.addFileToProject(
            "Search.kt",
            "import kotlinx.serialization.*\n@Serializable\ndata class Search(@SerialName(\"page_no\") val page: Int = 0, val query: String = \"\")",
        )
        myFixture.configureByText(
            "Page.kt",
            "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
                "fun FlowContent.f() { input { dataBind(Search::page) }; input { dataBind(Search::query) } }",
        )
        assertEquals(listOf("Search::page"), described("page_no"))
    }

    private fun renameConflicts(newName: String): List<String> =
        try {
            myFixture.renameElementAtCaretUsingHandler(newName)
            emptyList()
        } catch (e: com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException) {
            e.messages.toList()
        }

    fun `test a rename from a template of a signal a page binds by property says to rename the property`() {
        myFixture.addFileToProject("SearchSignals.kt", "data class SearchSignals(val query: String = \"\")")
        myFixture.addFileToProject(
            "Page.kt",
            "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\nfun FlowContent.f() { input { dataBind(SearchSignals::query) } }",
        )
        myFixture.configureByText("search.html", "<p data-text=\"\$que<caret>ry\"></p>")
        val conflicts = renameConflicts("term")
        assertTrue(conflicts.toString(), conflicts.any { "SearchSignals::query" in it && "Kotlin's rename" in it })
        assertEquals("<p data-text=\"\$query\"></p>", myFixture.file.text)
    }

    fun `test a rename from a template of a signal a serializable class declares says to rename the property`() {
        myFixture.addFileToProject(
            "SearchSignals.kt",
            "import kotlinx.serialization.*\n@Serializable\ndata class SearchSignals(val query: String = \"\")",
        )
        myFixture.configureByText("search.html", "<p data-text=\"\$que<caret>ry\"></p>")
        val conflicts = renameConflicts("term")
        assertTrue(conflicts.toString(), conflicts.any { "query" in it && "Kotlin's rename" in it })
    }
}
