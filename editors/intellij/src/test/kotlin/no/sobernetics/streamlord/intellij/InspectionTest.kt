package no.sobernetics.streamlord.intellij

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.psi.PsiDocumentManager
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import no.sobernetics.streamlord.intellij.inspections.DatastarAttributeInspection
import no.sobernetics.streamlord.intellij.inspections.DatastarExpressionInspection
import no.sobernetics.streamlord.intellij.inspections.DatastarKeyCaseInspection
import no.sobernetics.streamlord.intellij.inspections.KotlinInterpolationInspection
import no.sobernetics.streamlord.intellij.inspections.StreamlordMarkupInspection
import no.sobernetics.streamlord.intellij.inspections.UnknownSignalInspection

class InspectionTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(
            KotlinInterpolationInspection(),
            DatastarExpressionInspection(),
            DatastarAttributeInspection(),
            DatastarKeyCaseInspection(),
            StreamlordMarkupInspection(),
            UnknownSignalInspection(),
        )
    }

    fun `test kotlin interpolation is an error with the helper as the first fix`() {
        myFixture.configureByText("Routes.kt", "fun f() { dataOnClick(\"\$count++\") }")
        val highlights = myFixture.doHighlighting().filter { it.description?.contains("Kotlin interpolates") == true }
        assertEquals(1, highlights.size)
        assertEquals("\$count", highlights[0].text)
        val fix = myFixture.getAllQuickFixes().first { it.text == "Use increment(\"count\")" }
        myFixture.launchAction(fix)
        myFixture.checkResult("import no.sobernetics.streamlord.html.increment\n\nfun f() { dataOnClick(increment(\"count\")) }")
    }

    fun `test a comma at the top of an Expr action is a warning`() {
        myFixture.configureByText(
            "Page.kt",
            "import no.sobernetics.streamlord.html.*\nfun f() = elements { div { dataOnClick(postExpr(\"'/a', {retry: 'never'}\")) } }",
        )
        val highlights = myFixture.doHighlighting().filter { it.description?.contains("comma operator") == true }
        assertEquals(listOf(","), highlights.map { it.text })
        assertEquals(HighlightSeverity.WARNING, highlights.single().severity)
    }

    // The project has the DSL, so a kotlinx.html attribute is offered its helper; WithoutStreamlordTest has the other side.
    fun `test a kotlinx html attribute is offered the helper where the project has the dsl`() {
        myFixture.configureByText(
            "Page.kt",
            "import kotlinx.html.*\nfun FlowContent.f() { button { attributes[\"data-on:click\"] = \"\$count++\" } }",
        )
        myFixture.doHighlighting()
        val fixes = myFixture.getAllQuickFixes().map { it.text }
        assertTrue(fixes.toString(), "Use increment(\"count\")" in fixes)
    }

    // IntelliJ draws no weaker problem inside an error's range, so the error says it as well and offers its fixes.
    fun `test a weaker problem inside an error is said with the error`() {
        myFixture.configureByText("page.html", "<div data-match-media=\"'x'\"></div><div data-on:click__></div>")
        val found = myFixture.doHighlighting().mapNotNull { it.description }
        // Each message keeps its own link.
        assertTrue(
            found.toString(),
            found.any {
                "needs a key" in it &&
                    it.endsWith(
                        "Also: data-match-media is a Datastar Pro attribute; it needs the Pro bundle. " +
                            "See https://streamlord.sobernetics.no/messages/#pro-attribute",
                    )
            },
        )
        assertTrue(found.toString(), found.any { "needs a value" in it && "Unknown modifier __ on data-on" in it })
        myFixture.configureByText("page.html", "<div data-on:keyDown></div>")
        myFixture.doHighlighting()
        assertContainsElements(myFixture.getAllQuickFixes().map { it.text }, "Change to keydown")
    }

    fun `test html files get the template side`() {
        myFixture.configureByText(
            "page.html",
            "<form data-on:submit__prevent=\"@post('/save')\"><input data-bind:search data-onn:x=\"1\"></form>",
        )
        val highlights = myFixture.doHighlighting().filter { it.description?.contains("Unknown Datastar attribute") == true }
        assertEquals(listOf("data-onn:x"), highlights.map { it.text })
    }

    fun `test a template tag in an attribute datastar runs is a warning, with a fix that moves it into an attribute of its own`() {
        myFixture.configureByText("card.peb", "<span data-text=\"'{{ name }}'\"></span>")
        val found = myFixture.doHighlighting().filter { it.description?.contains("the template writes") == true }
        assertEquals(listOf("{{ name }}"), found.map { it.text })
        assertEquals(HighlightSeverity.WARNING, found.single().severity)
        myFixture.launchAction(myFixture.getAllQuickFixes().single { it.text == "Move the value into data-name" })
        myFixture.checkResult("<span data-name=\"{{ name }}\" data-text=\"el.dataset.name\"></span>")
        assertEquals(emptyList<String>(), myFixture.doHighlighting().mapNotNull { it.description }.filter { "the template writes" in it })
    }

    // It shows a Kotlin template, a value handed to the DSL and a template tag alike; @Suppress names it by its short name, as before.
    fun `test the inspection of a value written into an expression is named for markup and kotlin alike`() {
        val ep = LocalInspectionEP.LOCAL_INSPECTION.extensionList.single { it.shortName == "KotlinInterpolationInspection" }
        assertEquals("Value written into a Datastar expression", ep.displayName)
    }

    fun `test a stray template end in a patch is a warning of the patch markup inspection, in html and in a template`() {
        for (name in listOf("footer.html", "footer.peb")) {
            myFixture.configureByText(name, "<div data-signals:open=\"false\"></div>\n</template>\n<p data-show=\"\$open\"></p>\n")
            val found = myFixture.doHighlighting().filter { it.description?.contains("/messages/#stray-template-end") == true }
            assertEquals(name, listOf("</template>"), found.map { it.text })
            assertEquals(name, HighlightSeverity.WARNING, found.single().severity)
            assertEquals(name, "StreamlordMarkupInspection", found.single().inspectionToolId)
        }
    }

    // A </template> in an element whose content is text is text, as VS Code and the check read it. In a <script> the JavaScript
    // plugin injects HTML into a string that holds a tag, and that piece is no patch of its own: the file around it is one.
    fun `test a template end in a script, a style, a textarea, a title or an xmp is text, in html and in a template`() {
        val text =
            "<div data-signals:open=\"false\"></div>\n" +
                "<script>let s = \"</template>\";</script>\n" +
                "<style>p::after { content: \"</template>\"; }</style>\n" +
                "<textarea></template></textarea>\n" +
                "<title></template></title>\n" +
                "<xmp></template></xmp>\n" +
                "<p data-show=\"\$open\"></p>\n"
        for (name in listOf("patch.html", "patch.peb")) {
            myFixture.configureByText(name, text)
            val found = myFixture.doHighlighting().filter { it.description?.contains("/messages/#stray-template-end") == true }
            assertEquals(name, emptyList<Int>(), found.map { myFixture.editor.document.getLineNumber(it.startOffset) + 1 })
            // The </template> after them is still the stray one, and the one alone.
            myFixture.configureByText(name, text + "</template>\n")
            val stray = myFixture.doHighlighting().filter { it.description?.contains("/messages/#stray-template-end") == true }
            assertEquals(name, listOf(8), stray.map { myFixture.editor.document.getLineNumber(it.startOffset) + 1 })
        }
    }

    // As VS Code and the check read it: a const val of text is a name written so on purpose, in this file or another; a number
    // or a boolean names no signal, a const val of digits neither, and a val that is no const val is the trap whatever it holds.
    fun `test a const val of text is the name in dataBind, from this file or another, and a number is the trap`() {
        myFixture.addFileToProject(
            "app/Signals.kt",
            "package app\n\nconst val FIELD = \"query\"\nconst val LIMIT = 3\nval PLAIN = \"plain\"\n",
        )
        myFixture.configureByText(
            "Dollar.kt",
            """
            package app

            import kotlinx.html.*
            import no.sobernetics.streamlord.html.dataBind

            const val OWN = "own"
            const val DIGITS = 7

            fun FlowContent.f(count: Int, open: Boolean) {
                input { dataBind("${'$'}FIELD") }
                input { dataBind("${'$'}OWN") }
                input { dataBind("${'$'}LIMIT") }
                input { dataBind("${'$'}DIGITS") }
                input { dataBind("${'$'}PLAIN") }
                input { dataBind("${'$'}count") }
                input { dataBind("${'$'}open") }
            }
            """.trimIndent(),
        )
        val trapped = myFixture.doHighlighting().filter { it.description?.contains("Kotlin interpolates") == true }.map { it.text }
        assertEquals(listOf("\$LIMIT", "\$DIGITS", "\$PLAIN", "\$count", "\$open"), trapped)
    }

    fun `test key case warns in html and hints in the dsl`() {
        myFixture.configureByText("keys.html", "<div data-signals:fooBar=\"1\"></div>")
        val html = myFixture.doHighlighting().filter { it.description?.contains("browser lowercases") == true }
        assertEquals(listOf("fooBar"), html.map { it.text })
        myFixture.configureByText("Keys.kt", "fun f() { dataSignals(\"fooBar\", \"1\") }")
        val kt = myFixture.doHighlighting().filter { it.description?.contains("Written on the wire") == true }
        assertEquals(listOf("\"fooBar\""), kt.map { it.text })
    }

    fun `test a call that resolves to something else is left alone`() {
        myFixture.configureByText(
            "Mine.kt",
            """
            package mine
            fun dataText(expression: String) = expression
            fun f() = dataText("1 +")
            """.trimIndent(),
        )
        assertEquals(0, myFixture.doHighlighting().count { it.inspectionToolId == "DatastarExpressionInspection" })
        myFixture.configureByText(
            "Theirs.kt",
            "import no.sobernetics.streamlord.html.dataText\nimport kotlinx.html.*\nfun FlowContent.f() = span { dataText(\"1 +\") }",
        )
        assertEquals(1, myFixture.doHighlighting().count { it.inspectionToolId == "DatastarExpressionInspection" })
    }

    // In core's words, the arguments the analysis holds to core; Ktor is not on this project's classpath.
    fun `test what core refuses in an SSE call is shown, and a look-alike's call is not`() {
        myFixture.configureByText(
            "Sse.kt",
            """
            import no.sobernetics.streamlord.core.domain.PatchElements
            import no.sobernetics.streamlord.core.domain.PatchSignals
            import no.sobernetics.streamlord.core.domain.ScriptResponse
            import no.sobernetics.streamlord.core.port.driving.DatastarStream
            class Other { fun removeElements(s: String) = s }
            suspend fun DatastarStream.f(o: Other) {
                executeScript("x()", attributes = mapOf("bad name" to "v"))
                executeScript("x()", attributes = mapOf("data-effect" to "y()"))
                send(PatchElements.remove(""))
                send(PatchSignals.remove("first-name"))
                val answer = ScriptResponse("x()", attributes = mapOf("type" to "a\nb"))
                o.removeElements("")
            }
            """.trimIndent(),
        )
        val shown =
            myFixture
                .doHighlighting()
                .filter { it.description?.let { d -> "throws:" in d || "holds no hyphen" in d } == true }
                .map { it.text to it.description!!.substringBefore(":") }
        assertEquals(
            listOf(
                "\"bad name\"" to "executeScript throws",
                "\"data-effect\"" to "executeScript throws",
                "\"\"" to "PatchElements.remove throws",
                "\"first-name\"" to "A signal name holds no hyphen",
                "\"a\\nb\"" to "ScriptResponse throws",
            ),
            shown,
        )
    }

    fun `test a dsl name of another library reads no signal`() {
        myFixture.addFileToProject("other/Text.kt", "package other\nfun dataText(expression: String) = expression")
        myFixture.configureByText("Theirs.kt", "import other.dataText\nfun f() { dataText(\"\\\$nope\") }")
        val unknown = { myFixture.doHighlighting().filter { it.description?.contains("defines the signal") == true }.map { it.text } }
        assertEquals(emptyList<String>(), unknown())
        myFixture.configureByText("Ours.kt", "fun f() { dataText(\"\\\$nope\") }")
        assertEquals(listOf("\\\$nope"), unknown())
    }

    fun `test a signal no file defines is a warning`() {
        myFixture.configureByText(
            "Demo.kt",
            "fun FlowContent.f() { div { attributes[\"data-signals:teller\"] = \"0\"\n" +
                "button { attributes[\"data-on:click\"] = \$\$\"\$telefon + 1\" }\n" +
                "span { attributes[\"data-text\"] = \$\$\"\$teller\" } } }",
        )
        val highlights = myFixture.doHighlighting().filter { it.description?.contains("defines the signal") == true }
        assertEquals(listOf("\$telefon"), highlights.map { it.text })
    }

    fun `test a signal another file defines is known, and a near one is the fix`() {
        myFixture.addFileToProject("page.html", "<div data-signals:count=\"0\"></div>")
        myFixture.configureByText("Routes.kt", "fun f() { dataText(\"\\\$count + \\\$coutn\") }")
        val highlights = myFixture.doHighlighting().filter { it.description?.contains("defines the signal") == true }
        assertEquals(listOf("\\\$coutn"), highlights.map { it.text })
        myFixture.launchAction(myFixture.getAllQuickFixes().first { it.text == "Change to \$count" })
        myFixture.checkResult("fun f() { dataText(\"\\\$count + \\\$count\") }")
    }

    fun `test a template file defines signals, and a deleted file no longer does`() {
        myFixture.addFileToProject("search.peb", "<input data-bind:query>")
        val page = myFixture.addFileToProject("page.html", "<div data-signals:total=\"0\"></div>")
        myFixture.configureByText("Routes.kt", "fun f() { dataText(\"\\\$query + \\\$total\") }")
        val unknown = { myFixture.doHighlighting().filter { it.description?.contains("defines the signal") == true }.map { it.text } }
        assertEquals(emptyList<String>(), unknown())
        com.intellij.openapi.command.WriteCommandAction
            .runWriteCommandAction(project) { page.virtualFile.delete(this) }
        assertEquals(listOf("\\\$total"), unknown())
    }

    fun `test a file added after the first read defines signals, and so does an unsaved edit elsewhere`() {
        val page = myFixture.addFileToProject("page.html", "<div data-signals:total=\"0\"></div>")
        myFixture.configureByText("Routes.kt", "fun f() { dataText(\"\\\$query + \\\$total + \\\$sum\") }")
        val unknown = { myFixture.doHighlighting().filter { it.description?.contains("defines the signal") == true }.map { it.text } }
        assertEquals(listOf("\\\$query", "\\\$sum"), unknown())
        myFixture.addFileToProject("search.html", "<input data-bind:query>")
        assertEquals(listOf("\\\$sum"), unknown())
        val document =
            com.intellij.psi.PsiDocumentManager
                .getInstance(project)
                .getDocument(page)!!
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            document.setText("<div data-signals:total=\"0\" data-signals:sum=\"0\"></div>")
            com.intellij.psi.PsiDocumentManager
                .getInstance(project)
                .commitDocument(document)
        }
        assertEquals(emptyList<String>(), unknown())
    }

    fun `test a template extension from the settings defines signals in its own file`() {
        myFixture.configureByText(
            "page.njk",
            "<div data-signals:count=\"0\"><span data-text=\"\$count + \$cuont\"></span></div>",
        )
        val highlights = myFixture.doHighlighting().filter { it.description?.contains("defines the signal") == true }
        assertEquals(listOf("\$cuont"), highlights.map { it.text })
    }

    fun `test a modifier datastar ignores is a warning, and one it reads into the event an error`() {
        myFixture.configureByText(
            "mods.html",
            "<button data-on:click__onse=\"\$a = 1\" data-on:input__=\"\$a = 1\" data-on:click.prevent=\"\$a = 1\"></button>",
        )
        val highlights = myFixture.doHighlighting().filter { it.inspectionToolId == "DatastarAttributeInspection" }
        assertEquals(
            listOf("onse" to HighlightSeverity.WARNING, "__" to HighlightSeverity.WARNING, "click.prevent" to HighlightSeverity.ERROR),
            highlights.sortedBy { it.startOffset }.map { it.text to it.severity },
        )
    }

    fun `test an indicator datastar refuses shows what the analysis and vs code show`() {
        // The platform hides a warning that an error on the same range covers, so the analysis
        // must not give one there.
        for (source in listOf(
            "<div data-indicator></div>",
            "<span data-indicator:busy=\"busy\"></span>",
            "<span data-indicator:busy></span>",
        )) {
            myFixture.configureByText("indicator.html", source)
            val expected =
                StreamlordAnalysis
                    .getInstance(project)
                    .htmlIssues(myFixture.file)
                    .map { Triple(it.start, it.end, it.message) }
            val shown =
                myFixture
                    .doHighlighting()
                    .filter { it.inspectionToolId == "DatastarAttributeInspection" }
                    .map { Triple(it.startOffset, it.endOffset, it.description.substringBefore(" See ")) }
            assertEquals(source, expected.sortedBy { it.third }, shown.sortedBy { it.third })
        }
    }

    fun `test each issue keeps its own severity until the profile sets one for the family`() {
        myFixture.configureByText("Mixed.kt", "fun f() { dataText(\"\${'\$'}a-b +\") }")
        val own = myFixture.doHighlighting()
        assertEquals(HighlightSeverity.ERROR, own.single { it.description?.startsWith("Datastar expression:") == true }.severity)
        assertEquals(HighlightSeverity.WARNING, own.single { it.description?.contains("nothing here declares") == true }.severity)
        val key = HighlightDisplayKey.find("DatastarExpressionInspection")!!
        val profile = InspectionProjectProfileManager.getInstance(project).currentProfile
        profile.setErrorLevel(key, HighlightDisplayLevel.WEAK_WARNING, project)
        try {
            // A fresh file: the daemon keeps the highlights of an unchanged document.
            myFixture.configureByText("Mixed2.kt", "fun f() { dataText(\"\${'\$'}a-b +\") }")
            val set = myFixture.doHighlighting()
            assertEquals(HighlightSeverity.WEAK_WARNING, set.single { it.description?.startsWith("Datastar expression:") == true }.severity)
            assertEquals(HighlightSeverity.WEAK_WARNING, set.single { it.description?.contains("nothing here declares") == true }.severity)
        } finally {
            profile.setErrorLevel(key, HighlightDisplayLevel.ERROR, project)
        }
    }

    // The fix was found for the text before the edit: applied, it is the fix of the text as it is now.
    fun `test a fix applied after an edit above it is made where the text now is`() {
        val source = "fun f() { dataOnClick(\"\$count++\") }"
        myFixture.configureByText("Edited.kt", "// routes\n$source")
        myFixture.doHighlighting()
        myFixture.launchAction(myFixture.getAllQuickFixes().first { it.text == "Use increment(\"count\")" })
        val wanted = myFixture.editor.document.text

        myFixture.configureByText("Routes.kt", source)
        myFixture.doHighlighting()
        val fix = myFixture.getAllQuickFixes().first { it.text == "Use increment(\"count\")" }
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "// routes\n") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        myFixture.launchAction(fix)
        assertEquals(wanted, myFixture.editor.document.text)
    }

    // The platform's "Fix all" takes the fixes of one class for one kind of fix, and here one class writes every fix there is.
    fun `test no fix is offered for every problem of the file at once`() {
        myFixture.configureByText(
            "Three.kt",
            "fun f() { dataOnClick(\"\$co<caret>unt++\") }\nfun g() { dataOnClick(\"\$count++\") }\nfun h() { dataOnClick(\"\$other = 1\") }",
        )
        myFixture.doHighlighting()
        val offered = myFixture.availableIntentions.map { it.text }
        assertContainsElements(offered, "Use increment(\"count\")")
        assertEquals(emptyList<String>(), offered.filter { it.startsWith("Fix all 'Value written into a Datastar expression") })
    }

    // The platform reads a description as a template: XML entities, <code>, and its marks #ref, #loc, #end and #treeend.
    fun `test a message says the text it quotes as written, whatever a description template reads in it`() {
        myFixture.configureByText(
            "quoted.html",
            "<div data-on:click=\"@post('/x', {'<code>': 1, '&amp;lt;': 2})\"></div>" +
                "<div data-signals:#loc=\"1\"></div><div data-on:input__debounce.#ref=\"1\"></div>",
        )
        val wanted = StreamlordAnalysis.getInstance(project).htmlIssues(myFixture.file).map { it.message }
        assertTrue(wanted.toString(), wanted.any { "<code>" in it } && wanted.any { "&lt;" in it } && wanted.any { "#loc" in it })
        // A zero-width character sets a mark apart; it is not seen.
        val said = myFixture.doHighlighting().mapNotNull { it.description }.map { it.replace("\u200C", "") }
        assertEquals(emptyList<String>(), wanted.filter { message -> said.none { message in it } })
        // The tooltip is made from the same reading, so no entity of the template is left in it for Swing to show.
        assertEquals(emptyList<String>(), myFixture.doHighlighting().mapNotNull { it.toolTip }.filter { "apos;" in it || "amp;amp;" in it })
    }
}
